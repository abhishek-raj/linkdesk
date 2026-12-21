package dev.rajab.linkdesk.mirror

import dev.rajab.linkdesk.input.MouseButton
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Turns mouse use on the mirrored phone screen into touch gestures, in phone pixels:
 * - a left click is a tap;
 * - pressing and moving is a finger that goes down where the button was pressed and follows the
 *   pointer until the button is let go (drags and swipes);
 * - pressing and holding still for [longPressMs] puts the finger down there, so the phone sees a
 *   long press, which a move then turns into a drag (e.g. moving an icon);
 * - a wheel notch is a short swipe the other way, as a finger scrolls;
 * - the right button is Back and the middle one Home.
 *
 * Pure logic: times are in milliseconds on any clock; [longPressAt] says when to call
 * [longPressDue]. Not thread-safe.
 */
class GesturePlanner(
    private val longPressMs: Long = 500,
    /** How far a held button may move and still click, in phone pixels. */
    private val slopPx: Float = 16f,
) {
    enum class GlobalAction { BACK, HOME }

    sealed interface Step {
        data class Tap(val at: PhonePoint) : Step

        /** A finger goes down at [at] and stays down. */
        data class StrokeStart(val at: PhonePoint) : Step

        /** The finger that is down moves to [to]. */
        data class StrokeMove(val to: PhonePoint) : Step

        /** The finger moves to [to] and lifts. */
        data class StrokeEnd(val to: PhonePoint) : Step

        data class Swipe(val from: PhonePoint, val to: PhonePoint, val durationMs: Long) : Step

        data class Global(val action: GlobalAction) : Step
    }

    private sealed interface State {
        data object Idle : State

        /** The left button is down at [at] since [timeMs]; nothing was sent yet. */
        data class Pending(val at: PhonePoint, val timeMs: Long) : State

        data object Stroking : State
    }

    private var state: State = State.Idle

    /** When [longPressDue] should be called, while the left button is held still; null otherwise. */
    val longPressAt: Long? get() = (state as? State.Pending)?.let { it.timeMs + longPressMs }

    val isStroking: Boolean get() = state == State.Stroking

    fun press(button: MouseButton, at: PhonePoint, timeMs: Long): List<Step> = when (button) {
        MouseButton.PRIMARY -> {
            if (state == State.Idle) state = State.Pending(at, timeMs)
            emptyList()
        }
        MouseButton.SECONDARY -> listOf(Step.Global(GlobalAction.BACK))
        MouseButton.TERTIARY -> listOf(Step.Global(GlobalAction.HOME))
    }

    fun move(to: PhonePoint): List<Step> = when (val current = state) {
        is State.Pending -> if (hypot(to.x - current.at.x, to.y - current.at.y) > slopPx) {
            state = State.Stroking
            listOf(Step.StrokeStart(current.at), Step.StrokeMove(to))
        } else {
            emptyList()
        }
        State.Stroking -> listOf(Step.StrokeMove(to))
        State.Idle -> emptyList()
    }

    /** The left button has been held still long enough: the finger goes down where it was pressed. */
    fun longPressDue(timeMs: Long): List<Step> {
        val current = state as? State.Pending ?: return emptyList()
        if (timeMs < current.timeMs + longPressMs) return emptyList()
        state = State.Stroking
        return listOf(Step.StrokeStart(current.at))
    }

    fun release(button: MouseButton, at: PhonePoint): List<Step> {
        if (button != MouseButton.PRIMARY) return emptyList()
        return when (val current = state) {
            is State.Pending -> {
                state = State.Idle
                listOf(Step.Tap(current.at))
            }
            State.Stroking -> {
                state = State.Idle
                listOf(Step.StrokeEnd(at))
            }
            State.Idle -> emptyList()
        }
    }

    /**
     * [steps] wheel notches (positive: away from the user, to see what is above) at [at], on a
     * phone screen [screenHeight] pixels tall: a swipe of [NOTCH_FRACTION] of the height per notch,
     * downwards for positive notches, kept on the screen. None while a button is held.
     */
    fun wheel(steps: Int, at: PhonePoint, screenHeight: Int): List<Step> {
        if (steps == 0 || state != State.Idle) return emptyList()
        val maxDistance = screenHeight * MAX_SWIPE_FRACTION
        val distance = (abs(steps) * screenHeight * NOTCH_FRACTION).coerceAtMost(maxDistance)
        val dy = if (steps > 0) distance else -distance
        val bottom = screenHeight - 1f
        // Start where the pointer is, moved just enough for the whole swipe to fit.
        val startY = if (dy > 0) at.y.coerceAtMost(bottom - dy) else at.y.coerceAtLeast(-dy)
        val from = PhonePoint(at.x, startY.coerceIn(0f, bottom))
        val to = PhonePoint(at.x, (from.y + dy).coerceIn(0f, bottom))
        return listOf(Step.Swipe(from, to, SWIPE_MS))
    }

    /** Lets go of everything, e.g. when the pointer or the keyboard moves elsewhere: a finger down lifts at [at]. */
    fun cancel(at: PhonePoint): List<Step> {
        val stroking = state == State.Stroking
        state = State.Idle
        return if (stroking) listOf(Step.StrokeEnd(at)) else emptyList()
    }

    companion object {
        const val NOTCH_FRACTION = 0.08f
        const val MAX_SWIPE_FRACTION = 0.5f
        const val SWIPE_MS = 200L
    }
}
