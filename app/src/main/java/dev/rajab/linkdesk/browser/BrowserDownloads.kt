package dev.rajab.linkdesk.browser

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.WebRequest
import org.mozilla.geckoview.WebResponse
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

data class Download(
    val id: Long,
    val name: String,
    val bytes: Long = 0,
    /** Total size, or -1 if the server did not say. */
    val total: Long = -1,
    val state: State = State.RUNNING,
    /** Where the finished file is, for opening it. */
    val uri: Uri? = null,
    /** From a private window: listed only in private windows, and forgotten with the last of them (the file stays). */
    val private: Boolean = false,
) {
    enum class State { RUNNING, DONE, FAILED }

    /** 0 to 100, or null if the size is unknown. */
    val percent: Int? get() = if (total > 0) (bytes * 100 / total).toInt().coerceIn(0, 100) else null
}

/**
 * Saves downloads to Downloads/LinkDesk through MediaStore, which needs no storage permission.
 * Each file is written on its own background thread as soon as it starts (Gecko holds a
 * download's connection paused until it is read, so a queued one could time out), marked pending
 * until complete so other apps never see half a file. State updates arrive on the main thread.
 */
class BrowserDownloads(private val context: Context) {
    private val _downloads = MutableStateFlow<List<Download>>(emptyList())

    /** This session's downloads, newest first; private windows' ones too (see [Download.private] and [visibleTo]). */
    val downloads: StateFlow<List<Download>> = _downloads.asStateFlow()

    private val nextId = AtomicLong(1)
    private val writer = Executors.newCachedThreadPool { Thread(it, "browser-download") }
    private val main = Handler(Looper.getMainLooper())

    /** A response Gecko could not show (an attachment or a file type pages cannot display), from a [private] window if so. */
    fun save(response: WebResponse, private: Boolean = false) {
        val body = response.body
        val contentType = response.headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value
        val name = DownloadNames.fileName(
            url = response.uri,
            contentDisposition = response.headers.entries.firstOrNull { it.key.equals("Content-Disposition", true) }?.value,
            contentType = contentType,
            extensionFor = MimeTypeMap.getSingleton()::getExtensionFromMimeType,
        )
        val total = response.headers.entries.firstOrNull { it.key.equals("Content-Length", true) }?.value?.toLongOrNull() ?: -1
        val download = Download(nextId.getAndIncrement(), name, total = total, private = private)
        _downloads.update { listOf(download) + it.take(MAX_KEPT - 1) }
        // An error page is not the file; blob: and data: downloads have no HTTP status (0).
        val failedStatus = response.statusCode != 0 && response.statusCode !in 200..299
        if (body == null || failedStatus) {
            runCatching { body?.close() }
            finish(download.id, Download.State.FAILED, null)
            return
        }
        val mime = contentType?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() } ?: "application/octet-stream"
        writer.execute { write(download, mime, body) }
    }

    /**
     * Downloads [url] as if from [referrer]'s page, e.g. "Save image" from the right-click menu;
     * for a [private] window's page, with its private cookies and cache, kept in memory, not
     * the normal ones.
     */
    fun saveUrl(runtime: GeckoRuntime, url: String, referrer: String?, private: Boolean) {
        val request = WebRequest.Builder(url).apply { if (!referrer.isNullOrBlank()) referrer(referrer) }.build()
        val flags = if (private) GeckoWebExecutor.FETCH_FLAGS_PRIVATE else GeckoWebExecutor.FETCH_FLAGS_NONE
        val session = privateSession
        GeckoWebExecutor(runtime).fetch(request, flags).accept(
            { response ->
                if (response == null) return@accept
                main.post {
                    // The private session it came from has ended meanwhile: dropped, as Firefox
                    // cancels private downloads, so nothing of it reaches the next session.
                    if (private && session != privateSession) {
                        runCatching { response.body?.close() }
                        return@post
                    }
                    // An error page (404 and the like) is not the file that was asked for.
                    if (response.statusCode !in 200..299) {
                        runCatching { response.body?.close() }
                        failedEarly(url, private)
                    } else {
                        save(response, private)
                    }
                }
            },
            // A private window's addresses stay out of the log, which diagnostics include.
            { error -> Log.w(TAG, if (private) "Could not download a link from a private window" else "Could not download $url", error) },
        )
    }

    private fun failedEarly(url: String, private: Boolean) {
        val name = DownloadNames.fileName(url, null, null) { null }
        _downloads.update { listOf(Download(nextId.getAndIncrement(), name, state = Download.State.FAILED, private = private)) + it.take(MAX_KEPT - 1) }
    }

    /** The last private window closed: its downloads leave the list. The files stay in Downloads. */
    /** The last private window closed: its downloads leave the list, and saves still on their way are dropped. */
    fun forgetPrivate() {
        privateSession++
        _downloads.update { list -> list.filterNot { it.private } }
    }

    // Counts ended private sessions; main thread only.
    private var privateSession = 0

    private fun write(download: Download, mime: String, body: java.io.InputStream) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, download.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } catch (e: Exception) {
            Log.w(TAG, "Could not create the download", e)
            null
        }
        if (uri == null) {
            body.close()
            main.post { finish(download.id, Download.State.FAILED, null) }
            return
        }
        try {
            body.use { input ->
                resolver.openOutputStream(uri)?.use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var written = 0L
                    var reported = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        written += count
                        if (written - reported >= REPORT_EVERY_BYTES) {
                            reported = written
                            val progress = written
                            main.post { _downloads.update { list -> list.map { if (it.id == download.id) it.copy(bytes = progress) else it } } }
                        }
                    }
                    val size = written
                    main.post { _downloads.update { list -> list.map { if (it.id == download.id) it.copy(bytes = size) else it } } }
                } ?: throw IOException("No output stream")
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            main.post { finish(download.id, Download.State.DONE, uri) }
        } catch (e: Exception) {
            // Any failure, including MediaStore's own, must not end the app or leave a pending file.
            Log.w(TAG, "Download failed", e)
            runCatching { body.close() }
            runCatching { resolver.delete(uri, null, null) }
            main.post { finish(download.id, Download.State.FAILED, null) }
        }
    }

    private fun finish(id: Long, state: Download.State, uri: Uri?) =
        _downloads.update { list -> list.map { if (it.id == id) it.copy(state = state, uri = uri) else it } }

    companion object {
        const val FOLDER = "LinkDesk"

        /** Of [downloads], those a window shows: a normal window (or the phone) none of the private ones. */
        fun visibleTo(downloads: List<Download>, private: Boolean): List<Download> =
            if (private) downloads else downloads.filterNot { it.private }
        private const val TAG = "BrowserDownloads"
        private const val MAX_KEPT = 20
        private const val BUFFER_SIZE = 64 * 1024
        private const val REPORT_EVERY_BYTES = 256 * 1024L
    }
}
