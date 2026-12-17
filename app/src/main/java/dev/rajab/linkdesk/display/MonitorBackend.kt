package dev.rajab.linkdesk.display

import dev.rajab.linkdesk.displaylink.MonitorInfo
import dev.rajab.linkdesk.displaylink.OffMonitor
import kotlinx.coroutines.flow.StateFlow

/**
 * Something that drives monitors, such as DisplayLink or Fresco Logic adapters, as the desk and
 * the phone's UI see it. Monitors are named by an id unique across backends; settings name them
 * by their [dev.rajab.linkdesk.displaylink.MonitorIdentity] key.
 */
interface MonitorBackend {
    /** Every monitor that is on, in order. */
    val monitors: StateFlow<List<MonitorInfo>>

    /** Monitors that are connected but switched off. */
    val offMonitors: StateFlow<List<OffMonitor>>

    /** Invoked, on any thread, with a monitor's id when it needs its content's current frame again. */
    var onFrameWanted: ((String) -> Unit)?

    /** Where content for the monitor with [id] goes; frames are dropped while it shows its number. */
    fun sinkFor(id: String): FrameSink

    /** Whether the monitor with [id] shows content from [sinkFor] (true) or its number (false). */
    fun setContent(id: String, content: Boolean)

    /**
     * What the monitor with [id] says on its card under its number instead of the usual caption,
     * e.g. why the phone's screen is no longer shown there; null for the usual one.
     */
    fun setCardNote(id: String, note: String?)

    /** Uses [modes] (by monitor key; others automatic) from now on, switching monitors that are on. */
    fun setRequestedModes(modes: Map<String, DisplayMode>)

    /** Switches off the monitors whose keys are in [keys] and on the others. */
    fun setOffMonitors(keys: Set<String>)

    /** Arranges the monitors by [order], a list of monitor keys; others come after. */
    fun setOrder(order: List<String>)

    /** Shows every monitor's number for a few seconds, to tell them apart. */
    fun identify()

    /** The numbers monitors' cards show, by monitor id; monitors not in it number themselves. */
    fun setNumbers(numbers: Map<String, Int>)
}
