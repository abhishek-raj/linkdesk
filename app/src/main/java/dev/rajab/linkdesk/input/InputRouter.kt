package dev.rajab.linkdesk.input

import android.view.KeyEvent
import dev.rajab.linkdesk.browser.BrowserController
import dev.rajab.linkdesk.display.ContentSource
import dev.rajab.linkdesk.session.SessionManager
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
