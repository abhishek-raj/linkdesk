package dev.rajab.linkdesk.display

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Environment
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * Saves the next frame, exactly as sent to the monitor, as a PNG in Downloads/LinkDesk. For
 * troubleshooting what the monitor shows. Costs nothing until a capture is requested.
 */
class ScreenshotSink(private val context: Context) : FrameSink {
    private val pending = AtomicReference<((String?) -> Unit)?>(null)
    private val saver = Executors.newSingleThreadExecutor()

    /** Saves the next frame; [onSaved] gets its path in shared storage, or null if saving failed. */
    fun captureNext(onSaved: (String?) -> Unit) = pending.set(onSaved)

    /**
     * Withdraws the capture that [onSaved] requested, unless its frame was already taken.
     * Returns whether it was withdrawn; if not, [onSaved] will still be called.
     */
    fun cancel(onSaved: (String?) -> Unit): Boolean = pending.compareAndSet(onSaved, null)

    override fun onFrame(frame: Bitmap, changed: List<Rect>?) {
        val onSaved = pending.getAndSet(null) ?: return
        // The frame is reused once this returns; save a copy on another thread.
        val copy = frame.copy(Bitmap.Config.ARGB_8888, false)
        saver.execute {
            val path = runCatching { save(copy) }.getOrNull()
            copy.recycle()
            onSaved(path)
        }
    }

    private fun save(bitmap: Bitmap): String {
        val name = "LinkDesk-screen-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.png"
        val folder = "${Environment.DIRECTORY_DOWNLOADS}/LinkDesk"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "image/png")
            put(MediaStore.Downloads.RELATIVE_PATH, folder)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return "$folder/$name"
    }
}
