package dev.rajab.linkdesk.input

import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import dev.rajab.linkdesk.desk.Desk
import dev.rajab.linkdesk.desk.DeskItem
import dev.rajab.linkdesk.terminal.KeyInput

/** Sends captured input to what the focused screen shows, after the desk's own shortcuts. Main thread. */
class InputRouter(private val desk: Desk) {
    fun onKey(event: KeyEvent) {
        if (desk.onShortcut(event)) return
        when (desk.focusedItem) {
            // Terminals act on key presses only.
            is DeskItem.Terminal -> if (event.action == KeyEvent.ACTION_DOWN) desk.focusedTerminal?.sendKey(event.toKeyInput())
            is DeskItem.BrowserWindow -> desk.focusedWindow?.input?.onKey(event)
            // Android lets no app type into others; see [keysStayOnPhone].
            DeskItem.PhoneScreen, null -> Unit
        }
    }

    /**
     * Whether a captured keyboard's [event] should go on to the phone itself rather than to
     * LinkDesk: while the focused monitor shows the phone's screen, keys type into the phone's
     * own focused app, as without LinkDesk; the desk's shortcuts still reach LinkDesk.
     */
    fun keysStayOnPhone(event: KeyEvent): Boolean = desk.focusedItem == DeskItem.PhoneScreen && !desk.isShortcut(event)

    /** Text with no key to type it, e.g. emoji from the on-screen keyboard. */
    fun onText(text: String) {
        when (desk.focusedItem) {
            is DeskItem.Terminal -> desk.focusedTerminal?.let { terminal ->
                text.codePoints().forEach { terminal.sendKey(KeyInput(KeyEvent.KEYCODE_UNKNOWN, it)) }
            }
            // Views type the characters of a "multiple" key event, as Android does for such text.
            is DeskItem.BrowserWindow -> desk.focusedWindow?.input?.onKey(
                @Suppress("DEPRECATION")
                KeyEvent(SystemClock.uptimeMillis(), text, KeyCharacterMap.VIRTUAL_KEYBOARD, 0),
            )
            DeskItem.PhoneScreen, null -> Unit
        }
    }

    /** A mouse's back or forward button: history navigation in the browser. */
    fun onMouseNavigation(keyCode: Int) {
        val tab = desk.focusedWindow?.selectedTab ?: return
        when (keyCode) {
            KeyEvent.KEYCODE_BACK -> tab.goBack()
            KeyEvent.KEYCODE_FORWARD -> tab.goForward()
        }
    }

    /** The mouse goes to whatever is under the pointer, which may be on another screen. */
    fun onMouse(sample: MouseSample) = desk.onMouse(sample)

    fun releasePointer() = desk.releasePointer()
}
