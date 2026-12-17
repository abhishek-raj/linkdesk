package dev.rajab.linkdesk.desk

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import dev.rajab.linkdesk.browser.BrowserController
import dev.rajab.linkdesk.browser.TabbedWindow
import dev.rajab.linkdesk.diagnostics.StageTimer
import dev.rajab.linkdesk.display.ContentSource
import dev.rajab.linkdesk.display.FrameSink
import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.display.MonitorBackend
import dev.rajab.linkdesk.displaylink.MonitorInfo
import dev.rajab.linkdesk.input.MouseSample
import dev.rajab.linkdesk.mirror.PhoneMirror
import dev.rajab.linkdesk.session.SessionManager
import dev.rajab.linkdesk.session.SessionState
import dev.rajab.linkdesk.session.TerminalEntry
import dev.rajab.linkdesk.session.Terminals
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A screen as the phone shows it: a monitor ([number] from 1) or the phone's preview (0). */
data class DeskScreen(val id: String, val number: Int, val size: FrameSize, val item: DeskItem?)

data class DeskState(val screens: List<DeskScreen>, val focused: String) {
    val focusedScreen: DeskScreen? get() = screens.firstOrNull { it.id == focused }
}

/**
 * Puts LinkDesk's terminal and browser windows, and the phone's own screen, on the screens: each
 * monitor, or the phone's preview while there is none, shows at most one of them, at that
 * screen's size (the phone's screen only on a monitor). The focused
 * screen gets the keyboard, and is what the phone's preview and screenshots show. The mouse goes
 * to the screen under the pointer, which moves across screens side by side; clicking a screen
 * focuses it. Items on no screen keep running, unseen.
 *
 * Threading: main thread, except [frame sinks][sinkFor] and [redraw], which any thread may use.
 */
class Desk(
    /** Every monitor, whatever adapter drives it. */
    private val monitorOutput: MonitorBackend,
    /** Gets the focused screen's frames: the phone's preview and screenshots. */
    private val focusedOutput: FrameSink,
    private val terminals: Terminals,
    private val browser: BrowserController,
    private val phoneMirror: PhoneMirror,
    /** Opens a terminal for Ctrl+Alt+T: the first one if it is not connected, else a new one. */
    private val openTerminal: () -> TerminalEntry,
) : BrowserController.Placement {
    private val layout = DeskLayout()

    private val _state = MutableStateFlow(DeskState(emptyList(), DeskLayout.PHONE))
    val state: StateFlow<DeskState> = _state.asStateFlow()

    private val _focusedSource = MutableStateFlow<ContentSource?>(ContentSource.TERMINAL)

    /** What the focused screen shows, or null if nothing. */
    val focusedSource: StateFlow<ContentSource?> = _focusedSource.asStateFlow()

    private var monitors: List<MonitorInfo> = emptyList()
    private var phoneSize = FrameSize(1920, 1080)
    private var previewVisible = false

    // Read on frame threads.
    @Volatile
    private var focusedScreen: String = DeskLayout.PHONE

    private val screenSinks = mutableMapOf<String, ScreenSink>()

    // What each item was last given, to resize and redraw only on changes.
    private val placed = mutableMapOf<DeskItem, Pair<String?, FrameSize?>>()

    // The mouse pointer: where it is, the item under it, and the buttons held.
    private val pointer = DeskPointer()
    private var pointerItem: DeskItem? = null
    private var heldButtons = 0

    // Why a monitor shows its card instead of the phone's screen, until it shows something again.
    private val cardNotes = mutableMapOf<String, String>()

    init {
        browser.placement = this
        layout.show(TERMINAL)
        // Mirroring ended (refused, stopped, failed): the monitor shows its card, saying why.
        phoneMirror.onEnded = { screen, note ->
            if (layout.screenOf(DeskItem.PhoneScreen) == screen) layout.remove(DeskItem.PhoneScreen)
            cardNotes[screen] = note
            apply()
        }
        apply()
    }

    /** The monitors that are on changed. */
    // When each monitor came on, by id, to restore monitors that come on together as one setup.
    private val cameOnAt = mutableMapOf<String, Long>()

    /**
     * The monitors that are on changed. Monitors that came on in the last few seconds get what
     * they last showed from [saved] (saved item text by monitor id), if it is still there and on
     * no other monitor except one that also just came on; the others keep what they show.
     * Monitors of one setup often come on one after the other.
     */
    fun setMonitors(monitors: List<MonitorInfo>, saved: Map<String, String> = emptyMap()) {
        val before = layout.screens.toSet()
        this.monitors = monitors
        layout.setMonitors(monitors.map { it.id })
        val now = SystemClock.uptimeMillis()
        cameOnAt.keys.retainAll(monitors.map { it.id }.toSet())
        monitors.forEach { if (it.id !in before) cameOnAt[it.id] = now }
        val arrived = cameOnAt.filterValues { now - it < SETUP_SETTLE_MS }.keys
        val terminalNumbers = terminals.list.value.map { it.number }
        for (id in arrived) {
            val restore = saved[id]?.let { SavedDeskItems.decode(it, terminalNumbers) } ?: continue
            val item = when (restore) {
                SavedDeskItems.Restore.Nothing -> null
                is SavedDeskItems.Restore.Item -> restore.item
                is SavedDeskItems.Restore.BrowserWindow -> {
                    browser.start()
                    val window = SavedDeskItems.savedWindow(browser.windowsState.value.windows, restore.index) { it.isPrivate } ?: continue
                    DeskItem.BrowserWindow(window.id)
                }
            }
            if (item == null) {
                layout.itemOn(id)?.let(layout::remove)
            } else if (layout.screenOf(item).let { it == null || it in arrived }) {
                layout.show(item, id)
            }
        }
        apply()
    }

    /** Called after every change with what each monitor shows, by monitor id. */
    var onMonitorsShowing: ((Map<String, DeskItem?>) -> Unit)? = null

    /** The size content is rendered at while there is no monitor. */
    fun setPhoneSize(size: FrameSize) {
        phoneSize = size
        apply()
    }

    /** Whether the phone shows the preview, which shows the focused screen. */
    fun setPreviewVisible(visible: Boolean) {
        previewVisible = visible
        apply()
    }

    /** The browser's windows changed: closed windows leave their screens, to a hidden window if there is one. */
    fun onBrowserWindowsChanged(windows: List<TabbedWindow>) {
        val ids = windows.map { it.id }.toSet()
        for (screen in layout.screens) {
            val item = layout.itemOn(screen) as? DeskItem.BrowserWindow ?: continue
            if (item.id in ids) continue
            layout.remove(item)
            windows.firstOrNull { screenOf(it) == null }?.let { layout.show(DeskItem.BrowserWindow(it.id), screen) }
        }
        placed.keys.retainAll { it !is DeskItem.BrowserWindow || it.id in ids }
        apply()
    }

    // Terminals connected at the last look; a newly connected one starts its own pointer afresh.
    private var connectedTerminals = emptySet<Int>()

    /** The terminals' session states changed. */
    fun onTerminalStates(states: Map<Int, SessionState>) {
        val connected = states.filterValues { it is SessionState.Connected }.keys
        val newlyConnected = connected - connectedTerminals
        connectedTerminals = connected
        val item = pointerItem as? DeskItem.Terminal ?: return
        val position = pointer.position ?: return
        if (item.number in newlyConnected) warpPointer(item, position.x, position.y)
    }

    /**
     * The terminals changed: the screen of a terminal that went away shows the first terminal if
     * no screen does, or else nothing.
     */
    fun onTerminalsChanged(list: List<TerminalEntry>) {
        val numbers = list.map { it.number }.toSet()
        for (screen in layout.screens) {
            val item = layout.itemOn(screen) as? DeskItem.Terminal ?: continue
            if (item.number in numbers) continue
            layout.remove(item)
            if (layout.screenOf(TERMINAL) == null) layout.show(TERMINAL, screen)
        }
        placed.keys.retainAll { it !is DeskItem.Terminal || it.number in numbers }
        apply()
    }

    /** Opens a terminal (see [openTerminal]) on the focused screen. */
    fun openTerminalOnFocused() {
        layout.show(DeskItem.Terminal(openTerminal().number))
        apply()
    }

    /** Shows [source] on the focused screen; the browser starts if needed, the phone's screen asks first. */
    fun showOnFocused(source: ContentSource) {
        when (source) {
            ContentSource.TERMINAL -> {
                if (layout.focusedItem is DeskItem.Terminal) return
                // A terminal no screen shows, the first one if possible.
                val hidden = terminals.list.value.map { DeskItem.Terminal(it.number) }.firstOrNull { layout.screenOf(it) == null }
                layout.show(hidden ?: TERMINAL)
            }
            ContentSource.BROWSER -> {
                if (layout.focusedItem is DeskItem.BrowserWindow) return
                layout.show(DeskItem.BrowserWindow(browser.windowToShow().id))
            }
            // Only on a monitor, never in the phone's preview.
            ContentSource.PHONE -> layout.show(DeskItem.PhoneScreen)
        }
        apply()
    }

    /** Takes the phone's screen off its monitor, which then shows its card, saying so. */
    fun stopPhoneScreen() = phoneMirror.stop()

    /** Shows [item] on [screen], or nothing there if [item] is null. */
    fun show(screen: String, item: DeskItem?) {
        if (item == null) {
            layout.itemOn(screen)?.let(layout::remove)
        } else {
            layout.show(item, screen)
        }
        apply()
    }

    /** Lets go of mouse buttons held on the focused screen and under the pointer. */
    fun releasePointer() {
        releasePointer(layout.focused)
        pointerItem?.let(::release)
        heldButtons = 0
    }

    /**
     * Moves the pointer, which goes on to the next screen at a side edge (see [DeskPointer]), and
     * sends the mouse to the item under it. Pressing a button on a screen gives it the keyboard.
     */
    fun onMouse(sample: MouseSample) {
        val screens = layout.screens.filter { layout.itemOn(it) != null }.map { it to sizeOf(it) }
        val (dx, dy) = pointer.delta(sample)
        // Where the item's own pointer is: the screen may have shrunk since, which kept it inside.
        val before = pointer.position?.let { position ->
            val size = sizeOf(position.screen)
            position.copy(x = position.x.coerceIn(0f, size.width - 1f), y = position.y.coerceIn(0f, size.height - 1f))
        }
        val now = pointer.move(dx, dy, screens, home = layout.focused, dragging = heldButtons != 0) ?: return
        val item = layout.itemOn(now.screen) ?: return
        val pressed = (sample.buttonState and heldButtons.inv()) != 0
        // Items keep their own pointers, which only ever get relative movement from here.
        val entered = item != pointerItem || before == null || before.screen != now.screen
        if (entered) {
            pointerItem?.takeIf { it != item }?.let(::hidePointer)
            pointerItem = item
            warpPointer(item, now.x, now.y)
        }
        if (pressed && now.screen != layout.focused) {
            layout.focus(now.screen)
            apply()
        }
        heldButtons = sample.buttonState
        val moved = if (entered) sample.copy(relativeX = 0f, relativeY = 0f) else sample.copy(relativeX = now.x - before!!.x, relativeY = now.y - before.y)
        sendMouse(item, moved.copy(hasAbsolute = false))
    }

    fun focus(screen: String) {
        layout.focus(screen)
        apply()
    }

    /** The focused screen's browser window, if it shows one. */
    val focusedWindow: TabbedWindow? get() = (layout.focusedItem as? DeskItem.BrowserWindow)?.let(::windowFor)

    val focusedItem: DeskItem? get() = layout.focusedItem

    /** The focused screen's terminal session, if it shows a terminal. */
    val focusedTerminal: SessionManager?
        get() = (layout.focusedItem as? DeskItem.Terminal)?.let { terminals.get(it.number)?.session }

    /**
     * Handles the desk's own shortcuts: Ctrl+Alt+Shift+←/→ moves the keyboard to the previous or
     * next screen, Ctrl+Alt+Shift+PgUp/PgDn moves the focused item there, Ctrl+Alt+T opens a
     * terminal there and Ctrl+Alt+P shows the phone's screen there. Returns whether [event] was
     * one of them (its release too).
     */
    fun onShortcut(event: KeyEvent): Boolean {
        val action = shortcut(event) ?: return false
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            action()
            apply()
        }
        return true
    }

    /** Whether [event] is one of the desk's shortcuts (see [onShortcut]). */
    fun isShortcut(event: KeyEvent): Boolean = shortcut(event) != null

    private fun shortcut(event: KeyEvent): (() -> Unit)? {
        if (!event.isCtrlPressed || !event.isAltPressed) return null
        val shift = event.isShiftPressed
        return when {
            shift && event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT -> { -> layout.moveFocus(-1) }
            shift && event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> { -> layout.moveFocus(1) }
            shift && event.keyCode == KeyEvent.KEYCODE_PAGE_UP -> { -> layout.moveFocusedItem(-1) }
            shift && event.keyCode == KeyEvent.KEYCODE_PAGE_DOWN -> { -> layout.moveFocusedItem(1) }
            !shift && event.keyCode == KeyEvent.KEYCODE_T -> { -> layout.show(DeskItem.Terminal(openTerminal().number)) }
            !shift && event.keyCode == KeyEvent.KEYCODE_P -> { -> layout.show(DeskItem.PhoneScreen) }
            else -> null
        }
    }

    /** Sends [screen]'s current picture again, whole. Any thread. */
    fun redraw(screen: String) {
        val item = _state.value.screens.firstOrNull { it.id == screen }?.item ?: return
        redraw(item)
    }

    /** Sends the focused screen's current picture again. Any thread. */
    fun redrawFocused() = redraw(focusedScreen)

    override fun showWindow(window: TabbedWindow, near: TabbedWindow?) {
        val screen = near?.let(::screenOf) ?: layout.focused
        layout.show(DeskItem.BrowserWindow(window.id), screen)
        apply()
    }

    override fun screenOf(window: TabbedWindow): String? = layout.screenOf(DeskItem.BrowserWindow(window.id))

    fun timingSummary(): String = screenSinks.values.joinToString(" | ") { it.summary() }

    private fun windowFor(item: DeskItem.BrowserWindow): TabbedWindow? =
        browser.windowsState.value.windows.firstOrNull { it.id == item.id }

    private fun sizeOf(screen: String): FrameSize =
        monitors.firstOrNull { it.id == screen }?.mode?.let { FrameSize(it.width, it.height) } ?: phoneSize

    private fun sinkFor(screen: String): ScreenSink = screenSinks.getOrPut(screen) {
        ScreenSink(screen, if (screen == DeskLayout.PHONE) null else monitorOutput.sinkFor(screen))
    }

    // Applying tells the browser which window is focused, and it may tell the desk about its
    // windows in turn; that runs once the current pass is done.
    private var applying = false
    private var applyAgain = false

    // Applies the layout: every item gets its screen's sink and size, or none.
    private fun apply() {
        if (applying) {
            applyAgain = true
            return
        }
        applying = true
        try {
            do {
                applyAgain = false
                applyOnce()
            } while (applyAgain)
        } finally {
            applying = false
        }
    }

    // The item that had the keyboard after the last pass.
    private var lastFocusedItem: DeskItem? = TERMINAL

    private fun applyOnce() {
        val previousFocus = focusedScreen
        focusedScreen = layout.focused
        screenSinks.keys.retainAll(layout.screens.toSet())
        val windows = browser.windowsState.value.windows
        val items = terminals.list.value.map { DeskItem.Terminal(it.number) } + windows.map { DeskItem.BrowserWindow(it.id) } +
            DeskItem.PhoneScreen
        var anyWindowSeen = false
        for (item in items) {
            val screen = layout.screenOf(item)
            val size = screen?.let(::sizeOf)
            val seen = screen != null && (screen != DeskLayout.PHONE || previewVisible)
            val sink = screen?.let(::sinkFor)
            when (item) {
                is DeskItem.Terminal -> {
                    val entry = terminals.get(item.number) ?: continue
                    entry.output.target = sink
                    if (size != null) entry.session.setDisplaySize(size)
                }
                is DeskItem.BrowserWindow -> {
                    val window = windowFor(item) ?: continue
                    window.setOutput(sink)
                    if (size != null) window.resize(size)
                    window.setShown(seen)
                    anyWindowSeen = anyWindowSeen || seen
                }
                DeskItem.PhoneScreen -> phoneMirror.place(screen, size, sink, monitors.firstOrNull { it.id == screen }?.mode?.refreshHz)
            }
            val now = screen to size
            if (placed[item] != now) {
                placed[item] = now
                if (screen != null) redraw(item)
                // Only the item under the pointer shows it.
                if (screen != pointer.position?.screen) hidePointer(item)
            }
        }
        browser.setVisible(anyWindowSeen)
        browser.setFocusedWindow(focusedWindow)
        monitors.forEach { monitorOutput.setContent(it.id, layout.itemOn(it.id) != null) }
        // A note stays on a monitor's card until it shows something again, or goes away.
        cardNotes.keys.retainAll { screen -> monitors.any { it.id == screen } && layout.itemOn(screen) == null }
        monitors.forEach { monitorOutput.setCardNote(it.id, cardNotes[it.id]) }
        // Keys and buttons held when the keyboard moves on would otherwise stay held in the item
        // that had it.
        val focusedItem = layout.focusedItem
        if (focusedItem != lastFocusedItem) {
            lastFocusedItem?.let(::release)
            lastFocusedItem = focusedItem
        }
        if (previousFocus != focusedScreen) redrawFocused()
        // What the pointer is over may have changed under it.
        val position = pointer.position
        val underPointer = position?.let { layout.itemOn(it.screen) }
        if (position != null && underPointer != pointerItem) {
            pointerItem?.let {
                hidePointer(it)
                release(it)
            }
            pointerItem = underPointer
            heldButtons = 0
            underPointer?.let { warpPointer(it, position.x, position.y) }
        }
        _focusedSource.value = when (layout.focusedItem) {
            is DeskItem.Terminal -> ContentSource.TERMINAL
            is DeskItem.BrowserWindow -> ContentSource.BROWSER
            DeskItem.PhoneScreen -> ContentSource.PHONE
            null -> null
        }
        _state.value = DeskState(
            layout.screens.map { screen ->
                DeskScreen(screen, monitors.firstOrNull { it.id == screen }?.number ?: 0, sizeOf(screen), layout.itemOn(screen))
            },
            layout.focused,
        )
        if (monitors.isNotEmpty()) onMonitorsShowing?.invoke(monitors.associate { it.id to layout.itemOn(it.id) })
    }

    private fun releasePointer(screen: String) {
        layout.itemOn(screen)?.let(::release)
    }

    private fun sendMouse(item: DeskItem, sample: MouseSample) {
        when (item) {
            is DeskItem.Terminal -> terminals.get(item.number)?.session?.sendMouse(sample)
            is DeskItem.BrowserWindow -> windowFor(item)?.input?.onMouse(sample)
            DeskItem.PhoneScreen -> phoneMirror.onMouse(sample)
        }
    }

    private fun warpPointer(item: DeskItem, x: Float, y: Float) {
        when (item) {
            is DeskItem.Terminal -> terminals.get(item.number)?.session?.warpPointer(x, y)
            is DeskItem.BrowserWindow -> windowFor(item)?.input?.warpTo(x, y)
            DeskItem.PhoneScreen -> phoneMirror.warpTo(x, y)
        }
    }

    private fun hidePointer(item: DeskItem) {
        when (item) {
            is DeskItem.Terminal -> terminals.get(item.number)?.session?.hidePointer()
            is DeskItem.BrowserWindow -> windowFor(item)?.input?.hidePointer()
            DeskItem.PhoneScreen -> phoneMirror.hidePointer()
        }
    }

    private fun release(item: DeskItem) {
        when (item) {
            is DeskItem.Terminal -> terminals.get(item.number)?.session?.releasePointer()
            is DeskItem.BrowserWindow -> windowFor(item)?.input?.release()
            DeskItem.PhoneScreen -> phoneMirror.release()
        }
    }

    private fun redraw(item: DeskItem) {
        when (item) {
            is DeskItem.Terminal -> terminals.get(item.number)?.session?.requestRedraw()
            // The window list is read on the main thread; screen redraws are thread-safe.
            is DeskItem.BrowserWindow -> windowFor(item)?.screen?.requestRedraw()
            DeskItem.PhoneScreen -> phoneMirror.screen.requestRedraw()
        }
    }

    /** A screen's frames: to its monitor, and to the phone while it is focused. */
    private inner class ScreenSink(private val screen: String, private val monitor: FrameSink?) : FrameSink {
        private val monitorTimer = StageTimer()
        private val phoneTimer = StageTimer()

        override fun onFrame(frame: Bitmap, changed: List<Rect>?) {
            if (monitor != null) monitorTimer.time { monitor.onFrame(frame, changed) }
            if (screen == focusedScreen) phoneTimer.time { focusedOutput.onFrame(frame, changed) }
        }

        fun summary(): String = "$screen: monitor ${monitorTimer.summary()}, phone ${phoneTimer.summary()}"
    }

    private companion object {
        val TERMINAL = DeskItem.Terminal(1)
        const val SETUP_SETTLE_MS = 3_000L
    }
}
