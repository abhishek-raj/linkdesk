package dev.rajab.linkdesk.session

import android.graphics.Typeface
import dev.rajab.linkdesk.display.PointerSize
import dev.rajab.linkdesk.display.SwitchableSink
import dev.rajab.linkdesk.settings.ConnectionSettings
import dev.rajab.linkdesk.ssh.SshConnector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** One terminal: its SSH session and where its frames go. [number] counts from 1. */
class TerminalEntry(val number: Int, val session: SessionManager, val output: SwitchableSink)

/**
 * LinkDesk's terminals. Terminal 1 is always there and is the one the phone connects and
 * disconnects; the others are opened on the monitors, each with its own SSH connection, and go
 * away when their session ends.
 *
 * Threading: main thread.
 */
class Terminals(private val connector: SshConnector, private var typeface: Typeface, private val scope: CoroutineScope) {
    val main: TerminalEntry = newEntry(1)

    private val _list = MutableStateFlow(listOf(main))
    val list: StateFlow<List<TerminalEntry>> = _list.asStateFlow()

    private val _states = MutableStateFlow(mapOf(1 to main.session.state.value))

    /** Each terminal's session state, by number. */
    val states: StateFlow<Map<Int, SessionState>> = _states.asStateFlow()

    private val watchers = mutableMapOf<Int, Job>()
    private var fullRedraw = false
    private var pointerHeightPx = PointerSize.NORMAL.heightPx

    init {
        watch(main, closeWhenEnded = false)
    }

    fun get(number: Int): TerminalEntry? = _list.value.firstOrNull { it.number == number }

    /** Opens another terminal, connecting with [settings]. */
    fun open(settings: ConnectionSettings): TerminalEntry {
        val number = (_list.value.maxOf { it.number }) + 1
        val entry = newEntry(number)
        entry.session.setFullRedraw(fullRedraw)
        entry.session.setPointerHeight(pointerHeightPx)
        _list.value = _list.value + entry
        watch(entry, closeWhenEnded = true)
        entry.session.connect(settings)
        return entry
    }

    /** Ends terminal [number]'s session; terminals other than the first then go away. */
    fun close(number: Int) {
        val entry = get(number) ?: return
        if (entry === main) entry.session.disconnect() else remove(entry)
    }

    /** Ends every session; only the first terminal stays, disconnected. */
    fun closeAll() {
        _list.value.forEach { close(it.number) }
    }

    /** Changes every terminal's font size, live; new ones get it from their settings. */
    fun setTextSize(textSizePx: Int) {
        _list.value.forEach { it.session.setTextSize(textSizePx) }
    }

    /** Changes every terminal's font, live; new ones get it too. */
    fun setTypeface(typeface: Typeface) {
        this.typeface = typeface
        _list.value.forEach { it.session.setTypeface(typeface) }
    }

    fun setFullRedraw(enabled: Boolean) {
        fullRedraw = enabled
        _list.value.forEach { it.session.setFullRedraw(enabled) }
    }

    /** Draws the mouse pointer [heightPx] tall in every terminal, live; new ones get it too. */
    fun setPointerHeight(heightPx: Int) {
        pointerHeightPx = heightPx
        _list.value.forEach { it.session.setPointerHeight(heightPx) }
    }

    fun debugSummary(): String = _list.value.joinToString("\n") { "terminal ${it.number}: ${it.session.debugSummary()}" }

    private fun newEntry(number: Int): TerminalEntry {
        val output = SwitchableSink()
        return TerminalEntry(number, SessionManager(connector, typeface, output), output)
    }

    private fun watch(entry: TerminalEntry, closeWhenEnded: Boolean) {
        watchers[entry.number] = scope.launch {
            var started = false
            entry.session.state.collect { state ->
                _states.value = _states.value + (entry.number to state)
                when (state) {
                    is SessionState.Connecting, is SessionState.Connected -> started = true
                    is SessionState.Disconnected, is SessionState.Failed -> if (closeWhenEnded && started) remove(entry)
                }
            }
        }
    }

    private fun remove(entry: TerminalEntry) {
        if (entry !in _list.value) return
        watchers.remove(entry.number)?.cancel()
        _list.value = _list.value - entry
        _states.value = _states.value - entry.number
        entry.output.target = null
        entry.session.shutdown()
    }
}
