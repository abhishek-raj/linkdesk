package dev.rajab.linkdesk.terminal

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.IOException

/** Which font terminals use. */
enum class TerminalFontChoice {
    /** JetBrains Mono with Nerd Fonts icons, bundled with the app. */
    BUNDLED,

    /** A font file the user picked, kept as a copy in the app's storage. */
    FILE,

    /** Android's own monospace font, without icons. */
    SYSTEM,
}

/** A loaded terminal font; [fellBack] is true when the chosen one could not be used. */
data class LoadedFont(val typeface: Typeface, val fellBack: Boolean)

/**
 * The terminal's fonts. The bundled one is JetBrains Mono patched with Nerd Fonts icons (v3.5.1,
 * the Mono variant, whose icons are one cell wide), as Termux setups for Neovim use, so
 * file-type and Git icons show; it is in assets/fonts with its licence (SIL OFL 1.1).
 */
class TerminalFonts(context: Context) {
    private val appContext = context.applicationContext
    private val userFont = File(appContext.filesDir, "fonts/terminal-font")

    @Volatile
    private var bundled: Typeface? = null

    // Imports one at a time: each replaces the previous font file.
    private val importLock = Any()

    /** Whether the user has picked a font file. */
    val hasUserFont: Boolean get() = userFont.isFile

    /** The font for [choice], falling back to the bundled one. May read files; not on the main thread. */
    fun load(choice: TerminalFontChoice): LoadedFont = when (choice) {
        TerminalFontChoice.BUNDLED -> LoadedFont(bundled(), fellBack = false)
        TerminalFontChoice.SYSTEM -> LoadedFont(Typeface.MONOSPACE, fellBack = false)
        TerminalFontChoice.FILE -> runCatching { fromFile(userFont) }
            .onFailure { Log.w(TAG, "Could not load the chosen font", it) }
            .map { LoadedFont(it, fellBack = false) }
            .getOrElse { LoadedFont(bundled(), fellBack = true) }
    }

    /**
     * Copies the font at [uri] into the app's storage, replacing a previous one, if it is a font
     * Android can read. Returns false if it is not. Not on the main thread.
     */
    fun import(uri: Uri): Boolean = synchronized(importLock) {
        // A file of its own, so nothing else ever writes into the one that becomes the font.
        val folder = checkNotNull(userFont.parentFile).apply { mkdirs() }
        val incoming = File.createTempFile("incoming", null, folder)
        return try {
            val input = appContext.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open $uri")
            input.use { source ->
                incoming.outputStream().use { target ->
                    // Font files are a few megabytes; anything far larger is not one.
                    if (source.copyTo(target) > MAX_FONT_BYTES) throw IOException("File too large for a font")
                }
            }
            fromFile(incoming)
            if (!incoming.renameTo(userFont)) throw IOException("Could not keep the font")
            true
        } catch (e: Exception) {
            Log.w(TAG, "Not a usable font: $uri", e)
            incoming.delete()
            false
        }
    }

    private fun bundled(): Typeface = bundled ?: synchronized(this) {
        bundled ?: runCatching { Typeface.createFromAsset(appContext.assets, BUNDLED_ASSET) }
            .onFailure { Log.w(TAG, "Could not load $BUNDLED_ASSET", it) }
            .getOrDefault(Typeface.MONOSPACE)
            .also { bundled = it }
    }

    // Font.Builder checks the file and throws if Android cannot read it as a font.
    private fun fromFile(file: File): Typeface {
        Font.Builder(file).build()
        return Typeface.Builder(file).build()
    }

    private companion object {
        const val TAG = "TerminalFonts"
        const val BUNDLED_ASSET = "fonts/JetBrainsMonoNerdFontMono-Regular.ttf"
        const val MAX_FONT_BYTES = 64L * 1024 * 1024
    }
}
