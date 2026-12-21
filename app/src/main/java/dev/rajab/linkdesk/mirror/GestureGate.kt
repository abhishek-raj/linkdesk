package dev.rajab.linkdesk.mirror

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether one of LinkDesk's own screens (the touchpad above all) is in front on the phone. Then
 * the mirrored phone screen shows LinkDesk itself, and a tap injected there would land on the
 * touchpad, which would click the mirror again, for ever. Activities report [resumed] and
 * [paused]. Main thread.
 */
class ResumedActivities {
    private var count = 0
    private val _inFront = MutableStateFlow(false)
    val inFront: StateFlow<Boolean> = _inFront.asStateFlow()

    fun resumed() {
        count++
        _inFront.value = true
    }

    fun paused() {
        count = (count - 1).coerceAtLeast(0)
        _inFront.value = count > 0
    }
}

/** What may still reach the phone while LinkDesk is in front on it ([ResumedActivities]). Pure logic. */
internal object GestureGate {
    /**
     * Of [steps], those that may be sent: all of them normally; while [blocked], only Back and
     * Home, which act on the phone without touching LinkDesk's screen.
     */
    fun allowed(steps: List<GesturePlanner.Step>, blocked: Boolean): List<GesturePlanner.Step> =
        if (blocked) steps.filterIsInstance<GesturePlanner.Step.Global>() else steps

    /** On becoming blocked with a finger down at [fingerAt] (null: none): it lifts where it is, ending its stroke. */
    fun onBlocked(fingerAt: PhonePoint?): List<GesturePlanner.Step> = listOfNotNull(fingerAt?.let(GesturePlanner.Step::StrokeEnd))
}
