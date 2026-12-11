package dev.rajab.linkdesk.terminal

import com.termux.terminal.KeyHandler

/**
 * A key press reduced to what a terminal needs.
 *
 * @property codePoint the character the key produces with Ctrl and left Alt ignored, or 0 if none.
 * Right Alt (AltGr) is expected to be already applied so international layouts work.
 * @property alt left Alt, which terminals treat as Meta (an ESC prefix).
 */
data class KeyInput(
    val keyCode: Int,
    val codePoint: Int,
    val ctrl: Boolean = false,
    val alt: Boolean = false,
    val shift: Boolean = false,
    val numLock: Boolean = false,
)

/** Terminal modes, set by the remote program, that change what keys send. */
data class KeyModes(val cursorKeysApplication: Boolean, val keypadApplication: Boolean)

/** Encodes key presses into the bytes an xterm-compatible terminal sends, matching Termux. */
object TerminalKeyEncoder {
    private const val ESC = 0x1b

    /** Returns the bytes to send, or null if the key produces no terminal input. */
    fun encode(key: KeyInput, modes: KeyModes): ByteArray? {
        KeyHandler.getCode(key.keyCode, modifierMask(key), modes.cursorKeysApplication, modes.keypadApplication)
            ?.let { return it.toByteArray(Charsets.UTF_8) }

        if (key.codePoint <= 0) return null
        val codePoint = if (key.ctrl) controlCode(key.codePoint) else key.codePoint
        val text = buildString {
            if (key.alt) appendCodePoint(ESC)
            appendCodePoint(codePoint)
        }
        return text.toByteArray(Charsets.UTF_8)
    }

    private fun modifierMask(key: KeyInput): Int {
        var mask = 0
        if (key.ctrl) mask = mask or KeyHandler.KEYMOD_CTRL
        if (key.alt) mask = mask or KeyHandler.KEYMOD_ALT
        if (key.shift) mask = mask or KeyHandler.KEYMOD_SHIFT
        if (key.numLock) mask = mask or KeyHandler.KEYMOD_NUM_LOCK
        return mask
    }

    /** The xterm control-character table; characters without a control form pass through. */
    private fun controlCode(codePoint: Int): Int = when (codePoint) {
        in 'a'.code..'z'.code -> codePoint - 'a'.code + 1
        in 'A'.code..'Z'.code -> codePoint - 'A'.code + 1
        ' '.code, '2'.code -> 0
        '['.code, '3'.code -> 27
        '\\'.code, '4'.code -> 28
        ']'.code, '5'.code -> 29
        '^'.code, '6'.code -> 30
        '_'.code, '7'.code, '/'.code -> 31
        '8'.code -> 127
        else -> codePoint
    }
}
