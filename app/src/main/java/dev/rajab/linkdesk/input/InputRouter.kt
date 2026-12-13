package dev.rajab.linkdesk.input

import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import dev.rajab.linkdesk.browser.BrowserController
import dev.rajab.linkdesk.display.ContentSource
import dev.rajab.linkdesk.session.SessionManager
import dev.rajab.linkdesk.terminal.KeyInput
import kotlinx.coroutines.flow.StateFlow

/** Sends captured input to whatever the monitor currently shows. Main thread. */
class InputRouter(
    private val source: StateFlow<ContentSource>,
    private val terminal: SessionManager,
    private val browser: BrowserController,
) {
    fun onKey(event: KeyEvent) {
        when (source.value) {
            // Terminals act on key presses only.
            ContentSource.TERMINAL -> if (event.action == KeyEvent.ACTION_DOWN) terminal.sendKey(event.toKeyInput())
            ContentSource.BROWSER -> browser.sendKey(event)
        }
    }

    /** Text with no key to type it, e.g. emoji from the on-screen keyboard. */
    fun onText(text: String) {
        when (source.value) {
            ContentSource.TERMINAL -> text.codePoints().forEach { terminal.sendKey(KeyInput(KeyEvent.KEYCODE_UNKNOWN, it)) }
            // Views type the characters of a "multiple" key event, as Android does for such text.
            ContentSource.BROWSER -> browser.sendKey(
                @Suppress("DEPRECATION")
                KeyEvent(SystemClock.uptimeMillis(), text, KeyCharacterMap.VIRTUAL_KEYBOARD, 0),
            )
        }
    }

    /** A mouse's back or forward button: history navigation in the browser. */
    fun onMouseNavigation(keyCode: Int) {
        if (source.value != ContentSource.BROWSER) return
        when (keyCode) {
            KeyEvent.KEYCODE_BACK -> browser.goBack()
            KeyEvent.KEYCODE_FORWARD -> browser.goForward()
        }
    }

    fun onMouse(sample: MouseSample) {
        when (source.value) {
            ContentSource.TERMINAL -> terminal.sendMouse(sample)
            ContentSource.BROWSER -> browser.sendMouse(sample)
        }
    }

    fun releasePointer() {
        terminal.releasePointer()
        browser.releasePointer()
    }
}
