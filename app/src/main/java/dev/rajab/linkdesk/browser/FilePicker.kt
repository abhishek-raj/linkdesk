package dev.rajab.linkdesk.browser

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Lets pages upload files: Android's file picker opens on the phone (the browser itself is on the
 * monitor), and the chosen files are copied into the app's cache so Gecko can read them. Main
 * thread, except the copying.
 */
object FilePicker {
    private const val TAG = "FilePicker"
    private val pending = mutableMapOf<String, (List<Uri>?) -> Unit>()
    private val copier = Executors.newSingleThreadExecutor { Thread(it, "file-picker") }

    /** Asks for files; [onResult] gets file: URIs of copies, or null if cancelled or failed. */
    fun pick(context: Context, mimeTypes: Array<String>?, multiple: Boolean, onResult: (List<Uri>?) -> Unit) {
        val id = UUID.randomUUID().toString()
        pending[id] = onResult
        val types = mimeTypes?.filter { it.contains('/') }?.takeIf { it.isNotEmpty() } ?: listOf("*/*")
        val intent = Intent(context, FilePickerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(FilePickerActivity.EXTRA_ID, id)
            .putExtra(FilePickerActivity.EXTRA_TYPES, types.toTypedArray())
            .putExtra(FilePickerActivity.EXTRA_MULTIPLE, multiple)
        try {
            // The application context, so the picker opens on the phone, not the monitor's display.
            context.applicationContext.startActivity(intent)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not open the file picker", e)
            complete(id, null)
        }
    }

    /** Gives up on a request, e.g. the page withdrew its prompt. */
    fun cancel(onResult: (List<Uri>?) -> Unit) {
        pending.entries.removeAll { it.value === onResult }
    }

    internal fun onPicked(context: Context, id: String, uris: List<Uri>) {
        if (uris.isEmpty()) return complete(id, null)
        val appContext = context.applicationContext
        copier.execute {
            val copies = try {
                val folder = File(appContext.cacheDir, "uploads/${UUID.randomUUID()}").apply { mkdirs() }
                // Each in its own folder, so two files with the same name both arrive.
                uris.mapIndexed { index, uri -> copy(appContext, uri, File(folder, index.toString()).apply { mkdirs() }) }
            } catch (e: IOException) {
                Log.w(TAG, "Could not read the chosen file", e)
                null
            } catch (e: SecurityException) {
                Log.w(TAG, "Could not read the chosen file", e)
                null
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post { complete(id, copies) }
        }
    }

    internal fun complete(id: String, uris: List<Uri>?) {
        pending.remove(id)?.invoke(uris)
    }

    /** Deletes uploads from earlier runs; pages have read them by then. */
    fun clearOldUploads(context: Context) = copier.execute { File(context.cacheDir, "uploads").deleteRecursively() }

    private fun copy(context: Context, uri: Uri, folder: File): Uri {
        val name = displayName(context, uri)?.substringAfterLast('/')?.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: "file"
        val target = File(folder, name)
        context.contentResolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it) } }
            ?: throw IOException("Cannot open $uri")
        return Uri.fromFile(target)
    }

    private fun displayName(context: Context, uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
}

/** Shows Android's file picker for [FilePicker] and closes again. */
class FilePickerActivity : ComponentActivity() {
    private var id: String? = null
    private var answered = false

    private val single = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> answer(listOfNotNull(uri)) }
    private val multiple = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> answer(uris) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        id = intent.getStringExtra(EXTRA_ID) ?: return finish()
        if (savedInstanceState != null) return
        val types = intent.getStringArrayExtra(EXTRA_TYPES) ?: arrayOf("*/*")
        if (intent.getBooleanExtra(EXTRA_MULTIPLE, false)) multiple.launch(types) else single.launch(types)
    }

    override fun onDestroy() {
        // Closed without an answer, e.g. swiped away: the page's prompt must still be answered.
        val request = id
        if (!answered && isFinishing && request != null) FilePicker.complete(request, null)
        super.onDestroy()
    }

    private fun answer(uris: List<Uri>) {
        answered = true
        id?.let { FilePicker.onPicked(this, it, uris) }
        finish()
    }

    internal companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_TYPES = "types"
        const val EXTRA_MULTIPLE = "multiple"
    }
}
