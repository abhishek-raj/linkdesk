package dev.rajab.linkdesk.input

import android.view.MotionEvent

/** A mouse event from Android, reduced to what pointer tracking needs. */
data class MouseSample(
    /** Movement since the previous sample, after Android's pointer acceleration. */
    val relativeX: Float,
    val relativeY: Float,
    /** Android's own on-screen cursor position, used only when relative movement is unavailable. */
    val absoluteX: Float,
    val absoluteY: Float,
    val buttonState: Int,
    /** Wheel movement in notches; positive is away from the user (scroll up). */
    val verticalScroll: Float = 0f,
    /** When Android received the event, in [android.os.SystemClock.uptimeMillis] time. */
    val eventTimeMs: Long = 0,
    /** False for samples with only relative movement, such as the on-screen touchpad's. */
    val hasAbsolute: Boolean = true,
)

enum class MouseButton(val androidMask: Int) {
    PRIMARY(MotionEvent.BUTTON_PRIMARY),
    SECONDARY(MotionEvent.BUTTON_SECONDARY),
    TERTIARY(MotionEvent.BUTTON_TERTIARY),
}

sealed interface PointerAction {
    data class Moved(val x: Float, val y: Float) : PointerAction
    data class Pressed(val button: MouseButton) : PointerAction
    data class Released(val button: MouseButton) : PointerAction

    /** Whole wheel notches; positive scrolls up. */
    data class Scrolled(val steps: Int) : PointerAction
}

/**
 * Keeps an independent cursor inside a frame of [width] x [height] pixels.
 *
 * The cursor is driven by relative movement, so it is not limited by where Android's own
 * cursor stops at the phone's screen edges.
 */
class PointerTracker(
    val width: Int,
    val height: Int,
    private val sensitivity: Float = 1f,
) {
    init {
        require(width > 0 && height > 0) { "Frame size must be positive: ${width}x$height" }
        require(sensitivity > 0f) { "Sensitivity must be positive: $sensitivity" }
    }

    var x: Float = width / 2f
        private set
    var y: Float = height / 2f
        private set

    private var buttonState = 0
    private var hasLastAbsolute = false
    private var lastAbsoluteX = 0f
    private var lastAbsoluteY = 0f
    private var scrollRemainder = 0f

    fun process(sample: MouseSample): List<PointerAction> {
        val actions = mutableListOf<PointerAction>()
        moveBy(sample)?.let(actions::add)

        val newState = sample.buttonState and KNOWN_BUTTONS
        val changed = buttonState xor newState
        for (button in MouseButton.entries) {
            if (changed and button.androidMask == 0) continue
            actions += if (newState and button.androidMask != 0) {
                PointerAction.Pressed(button)
            } else {
                PointerAction.Released(button)
            }
        }
        buttonState = newState

        scrollRemainder += sample.verticalScroll
        val steps = scrollRemainder.toInt()
        if (steps != 0) {
            scrollRemainder -= steps
            actions += PointerAction.Scrolled(steps)
        }
        return actions
    }

    /** Puts the cursor at ([x], [y]), kept inside the frame; null if it is there already. */
    fun moveTo(x: Float, y: Float): PointerAction.Moved? {
        val newX = x.coerceIn(0f, width - 1f)
        val newY = y.coerceIn(0f, height - 1f)
        if (newX == this.x && newY == this.y) return null
        this.x = newX
        this.y = newY
        return PointerAction.Moved(newX, newY)
    }

    /** Releases every held button, e.g. when capture stops mid-drag. */
    fun releaseAll(): List<PointerAction> {
        val released = MouseButton.entries
            .filter { buttonState and it.androidMask != 0 }
            .map { PointerAction.Released(it) }
        buttonState = 0
        return released
    }

    private fun moveBy(sample: MouseSample): PointerAction.Moved? {
        val useRelative = !sample.hasAbsolute || sample.relativeX != 0f || sample.relativeY != 0f
        val dx: Float
        val dy: Float
        when {
            useRelative -> {
                dx = sample.relativeX
                dy = sample.relativeY
            }
            hasLastAbsolute -> {
                dx = sample.absoluteX - lastAbsoluteX
                dy = sample.absoluteY - lastAbsoluteY
            }
            else -> {
                dx = 0f
                dy = 0f
            }
        }
        if (sample.hasAbsolute) {
            hasLastAbsolute = true
            lastAbsoluteX = sample.absoluteX
            lastAbsoluteY = sample.absoluteY
        }

        val newX = (x + dx * sensitivity).coerceIn(0f, width - 1f)
        val newY = (y + dy * sensitivity).coerceIn(0f, height - 1f)
        if (newX == x && newY == y) return null
        x = newX
        y = newY
        return PointerAction.Moved(x, y)
    }

    private companion object {
        val KNOWN_BUTTONS = MouseButton.entries.fold(0) { mask, button -> mask or button.androidMask }
    }
}
