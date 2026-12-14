package dev.rajab.linkdesk.input

import android.view.KeyEvent
import android.view.MotionEvent

/**
 * A physical mouse captured by the touchpad screen (Android's pointer capture), for phones where
 * the accessibility service cannot take the mouse (before Android 14) or is not used. Captured
 * events carry relative movement and go only to LinkDesk. Main thread.
 */
class CapturedMouse(private val router: InputRouter) {
    private var buttons = 0

    fun onEvent(event: MotionEvent) {
        // A mouse's side buttons: history navigation, as with the accessibility service.
        val pressed = event.buttonState and buttons.inv()
        buttons = event.buttonState
        if (pressed and MotionEvent.BUTTON_BACK != 0) router.onMouseNavigation(KeyEvent.KEYCODE_BACK)
        if (pressed and MotionEvent.BUTTON_FORWARD != 0) router.onMouseNavigation(KeyEvent.KEYCODE_FORWARD)
        router.onMouse(event.toCapturedSample())
    }

    /** Capture ended, e.g. the notification shade opened: nothing may stay pressed. */
    fun onCaptureLost(timeMs: Long) {
        if (buttons == 0) return
        buttons = 0
        router.onMouse(MouseSample(0f, 0f, 0f, 0f, 0, eventTimeMs = timeMs, hasAbsolute = false))
    }
}

/** With pointer capture, a mouse reports movement since its last event in x and y. */
internal fun MotionEvent.toCapturedSample(): MouseSample {
    var dx = x
    var dy = y
    for (i in 0 until historySize) {
        dx += getHistoricalX(i)
        dy += getHistoricalY(i)
    }
    val scroll = if (actionMasked == MotionEvent.ACTION_SCROLL) getAxisValue(MotionEvent.AXIS_VSCROLL) else 0f
    return MouseSample(dx, dy, 0f, 0f, buttonState, scroll, eventTime, hasAbsolute = false)
}
