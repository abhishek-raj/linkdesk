package dev.rajab.linkdesk.browser

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Reads and writes a file the user picks with Android's file picker, which opens on the phone
 * (the browser itself is on a private virtual display, shown on a monitor): for importing and
 * exporting bookmarks. Answers come on the main thread; null if cancelled or failed.
 */
object DocumentFiles {
    private const val TAG = "DocumentFiles"
    private const val MAX_READ_BYTES = 20 * 1024 * 1024
    private val pending = mutableMapOf<String, (Uri?) -> Unit>()
    private val io = Executors.newSingleThreadExecutor { Thread(it, "document-files") }
    private val main = Handler(Looper.getMainLooper())

    /** Asks for a file of one of [mimeTypes] and reads it as UTF-8 text. */
    fun readText(context: Context, mimeTypes: Array<String>, onResult: (String?) -> Unit) {
        val appContext = context.applicationContext
        ask(appContext, DocumentFileActivity.MODE_OPEN, mimeTypes, null) { uri ->
            if (uri == null) return@ask onResult(null)
            io.execute {
                val text = try {
                    appContext.contentResolver.openInputStream(uri)?.use { input ->
                        val bytes = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(64 * 1024)
                        while (bytes.size() < MAX_READ_BYTES) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            bytes.write(buffer, 0, count)
                        }
                        bytes.toString(Charsets.UTF_8.name())
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Could not read $uri", e)
                    null
                }
                main.post { onResult(text) }
            }
        }
    }

    /** Asks where to save [name] and writes [text] there as UTF-8; answers whether it was written. */
    fun writeText(context: Context, name: String, mimeType: String, text: String, onResult: (Boolean) -> Unit) {
        val appContext = context.applicationContext
        ask(appContext, DocumentFileActivity.MODE_CREATE, arrayOf(mimeType), name) { uri ->
            if (uri == null) return@ask onResult(false)
            io.execute {
                val written = try {
                    appContext.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) } != null
                } catch (e: Exception) {
                    Log.w(TAG, "Could not write $uri", e)
                    false
                }
                main.post { onResult(written) }
            }
        }
    }

    private fun ask(context: Context, mode: String, types: Array<String>, name: String?, onResult: (Uri?) -> Unit) {
        val id = UUID.randomUUID().toString()
        pending[id] = onResult
        val intent = Intent(context, DocumentFileActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(DocumentFileActivity.EXTRA_ID, id)
            .putExtra(DocumentFileActivity.EXTRA_MODE, mode)
            .putExtra(DocumentFileActivity.EXTRA_TYPES, types)
            .putExtra(DocumentFileActivity.EXTRA_NAME, name)
        try {
            context.startActivity(intent)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not open the file picker", e)
            complete(id, null)
        }
    }

    internal fun complete(id: String, uri: Uri?) {
        pending.remove(id)?.invoke(uri)
    }
}

/** Shows Android's file picker for [DocumentFiles] and closes again. */
class DocumentFileActivity : ComponentActivity() {
    private var id: String? = null
    private var answered = false

    private val open = registerForActivityResult(ActivityResultContracts.OpenDocument()) { answer(it) }
    private val create = registerForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { answer(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        id = intent.getStringExtra(EXTRA_ID) ?: return finish()
        if (savedInstanceState != null) return
        val types = intent.getStringArrayExtra(EXTRA_TYPES) ?: arrayOf("*/*")
        if (intent.getStringExtra(EXTRA_MODE) == MODE_CREATE) {
            create.launch(intent.getStringExtra(EXTRA_NAME) ?: "file")
        } else {
            open.launch(types)
        }
    }

    override fun onDestroy() {
        // Closed without an answer, e.g. swiped away: the request must still be answered.
        val request = id
        if (!answered && isFinishing && request != null) DocumentFiles.complete(request, null)
        super.onDestroy()
    }

    private fun answer(uri: Uri?) {
        answered = true
        id?.let { DocumentFiles.complete(it, uri) }
        finish()
    }

    internal companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_MODE = "mode"
        const val EXTRA_TYPES = "types"
        const val EXTRA_NAME = "name"
        const val MODE_OPEN = "open"
        const val MODE_CREATE = "create"
    }
}
