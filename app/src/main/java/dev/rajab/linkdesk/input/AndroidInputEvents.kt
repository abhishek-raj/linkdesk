package dev.rajab.linkdesk.input

import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import dev.rajab.linkdesk.terminal.KeyInput

/** The keyboard shortcut that toggles capture from the external keyboard itself. */
internal object CaptureHotkey {
    const val LABEL = "Ctrl+Alt+Esc"

    fun matches(event: KeyEvent): Boolean =
        event.keyCode == KeyEvent.KEYCODE_ESCAPE && event.isCtrlPressed && event.isAltPressed
}

/**
 * Keys a mouse sends, e.g. Back and Forward for its side buttons. A mouse held with pointer
 * capture reports itself as a relative mouse, which is a separate source.
 */
internal val KeyEvent.isFromMouse: Boolean
    get() = isFromSource(InputDevice.SOURCE_MOUSE) || isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE)

internal fun KeyEvent.toKeyInput(): KeyInput {
    val leftAlt = metaState and KeyEvent.META_ALT_LEFT_ON != 0
    // Right Alt (AltGr) stays applied so layouts that type characters with it keep working.
    val ignoredMeta = KeyEvent.META_CTRL_MASK or (if (leftAlt) KeyEvent.META_ALT_MASK else 0)
    val unicode = getUnicodeChar(metaState and ignoredMeta.inv())
    // Dead keys are not composed yet; ignore them rather than send a stray accent.
    val codePoint = if (unicode and KeyCharacterMap.COMBINING_ACCENT != 0) 0 else unicode
    return KeyInput(
        keyCode = keyCode,
        codePoint = codePoint,
        ctrl = isCtrlPressed,
        alt = leftAlt,
        shift = isShiftPressed,
        numLock = isNumLockOn,
    )
}

/** Sums batched movement so no motion is lost between delivered events. */
internal fun MotionEvent.toMouseSample(): MouseSample {
    var dx = getAxisValue(MotionEvent.AXIS_RELATIVE_X)
    var dy = getAxisValue(MotionEvent.AXIS_RELATIVE_Y)
    for (i in 0 until historySize) {
        dx += getHistoricalAxisValue(MotionEvent.AXIS_RELATIVE_X, i)
        dy += getHistoricalAxisValue(MotionEvent.AXIS_RELATIVE_Y, i)
    }
    val scroll = if (actionMasked == MotionEvent.ACTION_SCROLL) getAxisValue(MotionEvent.AXIS_VSCROLL) else 0f
    return MouseSample(dx, dy, x, y, buttonState, scroll, eventTime)
}
