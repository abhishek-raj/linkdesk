package dev.rajab.linkdesk.browser

import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Keeps the browser's windows and tabs in the app's private storage, so they come back after a
 * restart. Writes happen in order on a background thread; a write replaces the file whole, so a
 * crash mid-write leaves the previous save.
 */
internal class BrowserStateStore(directory: File) {
    private val file = AtomicFile(File(directory, "browser-session.json"))
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "browser-state") }

    fun load(): SavedBrowser? = try {
        SavedBrowser.fromJson(file.readFully().decodeToString())
    } catch (_: IOException) {
        null
    }

    fun save(saved: SavedBrowser) {
        val json = saved.toJson().encodeToByteArray()
        writer.execute {
            val out = try {
                file.startWrite()
            } catch (e: IOException) {
                Log.w(TAG, "Could not save the browser's tabs", e)
                return@execute
            }
            try {
                out.write(json)
                file.finishWrite(out)
            } catch (e: IOException) {
                file.failWrite(out)
                Log.w(TAG, "Could not save the browser's tabs", e)
            }
        }
    }

    private companion object {
        const val TAG = "BrowserStateStore"
    }
}
