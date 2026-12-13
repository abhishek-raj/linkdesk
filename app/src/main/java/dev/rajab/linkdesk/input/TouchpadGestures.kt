package dev.rajab.linkdesk.input

import android.view.MotionEvent
import kotlin.math.hypot

/**
 * Turns touches on the on-screen touchpad into mouse input, like a laptop touchpad:
 * - one finger moves the pointer, faster the quicker it moves;
 * - a tap clicks; tapping again and holding drags (and a second quick tap double-clicks);
 * - a two-finger tap right-clicks and a two-finger drag scrolls;
 * - [setButton] presses and releases the on-screen Left and Right buttons.
 *
 * Positions are in dp; movement is emitted in monitor pixels. Not thread-safe: main thread.
 */
class TouchpadGestures(
    private val naturalScroll: () -> Boolean,
    private val emit: (MouseSample) -> Unit,
) {
    private class Finger(val downX: Float, val downY: Float, var x: Float, var y: Float, var timeMs: Long)

    private enum class Mode { MOVE, SCROLL, IGNORE }

    private val fingers = LinkedHashMap<Long, Finger>()
    private var mode = Mode.MOVE
    private var gestureStartMs = 0L
    private var mostFingers = 0
    private var travelled = false
    private var lastTapUpMs: Long? = null
    private var tapDragging = false
    private var buttonsHeld = 0

    fun onDown(id: Long, x: Float, y: Float, timeMs: Long) {
        if (fingers.isEmpty()) {
            gestureStartMs = timeMs
            mostFingers = 0
            travelled = false
            mode = Mode.MOVE
            val lastTap = lastTapUpMs
            if (lastTap != null && timeMs - lastTap <= DOUBLE_TAP_MS) {
                tapDragging = true
                emit(sample(timeMs))
            }
            lastTapUpMs = null
        } else {
            if (tapDragging) {
                tapDragging = false
                emit(sample(timeMs))
            }
            mode = if (fingers.size == 1) Mode.SCROLL else Mode.IGNORE
        }
        fingers[id] = Finger(x, y, x, y, timeMs)
        mostFingers = maxOf(mostFingers, fingers.size)
    }

    fun onMove(id: Long, x: Float, y: Float, timeMs: Long) {
        val finger = fingers[id] ?: return
        val dx = x - finger.x
        val dy = y - finger.y
        val elapsedMs = (timeMs - finger.timeMs).coerceAtLeast(1)
        finger.x = x
        finger.y = y
        finger.timeMs = timeMs
        if (hypot(x - finger.downX, y - finger.downY) > TOUCH_SLOP_DP) travelled = true
        when (mode) {
            Mode.MOVE -> {
                val gain = gain(hypot(dx, dy) / elapsedMs)
                emit(sample(timeMs, dx * gain, dy * gain))
            }
            // Each finger contributes its share, so two fingers moving together scroll once.
            Mode.SCROLL -> if (travelled) {
                val notches = dy / fingers.size / SCROLL_DP_PER_NOTCH
                emit(sample(timeMs, scroll = if (naturalScroll()) notches else -notches))
            }
            Mode.IGNORE -> Unit
        }
    }

    fun onUp(id: Long, timeMs: Long) {
        fingers.remove(id) ?: return
        if (fingers.isNotEmpty()) {
            // The finger left behind after scrolling should not jump the pointer.
            if (mode == Mode.SCROLL) mode = Mode.IGNORE
            return
        }
        val durationMs = timeMs - gestureStartMs
        when {
            tapDragging -> {
                tapDragging = false
                emit(sample(timeMs))
            }
            travelled -> Unit
            mostFingers == 1 && durationMs <= TAP_MS -> {
                click(MotionEvent.BUTTON_PRIMARY, timeMs)
                lastTapUpMs = timeMs
            }
            mostFingers == 2 && durationMs <= TWO_FINGER_TAP_MS -> click(MotionEvent.BUTTON_SECONDARY, timeMs)
        }
    }

    /** Touches were taken away, e.g. by a system gesture: forget them and release a tap-drag. */
    fun onCancel(timeMs: Long) {
        fingers.clear()
        lastTapUpMs = null
        if (tapDragging) {
            tapDragging = false
            emit(sample(timeMs))
        }
    }

    /** Releases everything held, including the on-screen buttons, e.g. when the screen closes. */
    fun releaseAll(timeMs: Long) {
        onCancel(timeMs)
        if (buttonsHeld == 0) return
        buttonsHeld = 0
        emit(sample(timeMs))
    }

    /** An on-screen mouse button, [MotionEvent.BUTTON_PRIMARY] or [MotionEvent.BUTTON_SECONDARY]. */
    fun setButton(button: Int, pressed: Boolean, timeMs: Long) {
        val held = if (pressed) buttonsHeld or button else buttonsHeld and button.inv()
        if (held == buttonsHeld) return
        buttonsHeld = held
        emit(sample(timeMs))
    }

    private fun click(button: Int, timeMs: Long) {
        emit(sample(timeMs, extraButtons = button))
        emit(sample(timeMs))
    }

    private fun sample(timeMs: Long, dx: Float = 0f, dy: Float = 0f, scroll: Float = 0f, extraButtons: Int = 0) =
        MouseSample(
            relativeX = dx,
            relativeY = dy,
            absoluteX = 0f,
            absoluteY = 0f,
            buttonState = buttonState() or extraButtons,
            verticalScroll = scroll,
            eventTimeMs = timeMs,
            hasAbsolute = false,
        )

    private fun buttonState() = buttonsHeld or (if (tapDragging) MotionEvent.BUTTON_PRIMARY else 0)

    internal companion object {
        const val TOUCH_SLOP_DP = 8f
        const val TAP_MS = 200L
        const val TWO_FINGER_TAP_MS = 300L
        const val DOUBLE_TAP_MS = 250L
        const val SCROLL_DP_PER_NOTCH = 20f

        // Pointer acceleration: monitor pixels per dp of finger movement, from slow to fast.
        const val SLOW_GAIN = 1.2f
        const val FAST_GAIN = 5f
        const val SLOW_DP_PER_MS = 0.05f
        const val FAST_DP_PER_MS = 1f

        fun gain(dpPerMs: Float): Float {
            val t = ((dpPerMs - SLOW_DP_PER_MS) / (FAST_DP_PER_MS - SLOW_DP_PER_MS)).coerceIn(0f, 1f)
            return SLOW_GAIN + (FAST_GAIN - SLOW_GAIN) * t
        }
    }
}
