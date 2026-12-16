package dev.rajab.linkdesk.desk

import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.input.MouseSample

/** Where the pointer is: a screen, and a spot on it in that screen's pixels. */
data class PointerPosition(val screen: String, val x: Float, val y: Float)

/**
 * One pointer for all screens, which are side by side, left to right, in order. Moving past a
 * screen's left or right edge carries on at the same relative height on the neighbouring
 * screen; dragging (a button held) stays on its screen, as each screen shows a separate item.
 */
class DeskPointer {
    var position: PointerPosition? = null
        private set

    private var hasLastAbsolute = false
    private var lastAbsoluteX = 0f
    private var lastAbsoluteY = 0f

    /**
     * The movement in [sample], read as [dev.rajab.linkdesk.input.PointerTracker] reads it:
     * relative movement, or the change in Android's own cursor position when there is none.
     */
    fun delta(sample: MouseSample): Pair<Float, Float> {
        val useRelative = !sample.hasAbsolute || sample.relativeX != 0f || sample.relativeY != 0f
        val delta = when {
            useRelative -> sample.relativeX to sample.relativeY
            hasLastAbsolute -> (sample.absoluteX - lastAbsoluteX) to (sample.absoluteY - lastAbsoluteY)
            else -> 0f to 0f
        }
        if (sample.hasAbsolute) {
            hasLastAbsolute = true
            lastAbsoluteX = sample.absoluteX
            lastAbsoluteY = sample.absoluteY
        }
        return delta
    }

    /**
     * Moves by ([dx], [dy]) over [screens] (their ids and sizes, in order), starting in the middle
     * of [home] if the pointer is on none of them. Returns where it is now.
     */
    fun move(dx: Float, dy: Float, screens: List<Pair<String, FrameSize>>, home: String, dragging: Boolean): PointerPosition? {
        if (screens.isEmpty()) return null
        val known = position?.takeIf { current -> screens.any { it.first == current.screen } }
            ?: centreOf(screens.firstOrNull { it.first == home } ?: screens.first())
        val index = screens.indexOfFirst { it.first == known.screen }
        val size = screens[index].second
        // The screen may have become smaller since.
        val start = known.copy(x = known.x.coerceIn(0f, size.width - 1f), y = known.y.coerceIn(0f, size.height - 1f))
        val x = start.x + dx
        val y = (start.y + dy).coerceIn(0f, size.height - 1f)
        val next = when {
            !dragging && x < 0f && index > 0 -> enter(screens[index - 1], screens[index - 1].second.width + x, y, size)
            !dragging && x > size.width - 1f && index < screens.lastIndex -> enter(screens[index + 1], x - size.width, y, size)
            else -> PointerPosition(start.screen, x.coerceIn(0f, size.width - 1f), y)
        }
        position = next
        return next
    }

    /** Forgets where the pointer is: the next move starts in the middle of its home screen. */
    fun reset() {
        position = null
    }

    private fun enter(screen: Pair<String, FrameSize>, x: Float, y: Float, from: FrameSize): PointerPosition {
        val size = screen.second
        val scaledY = y / from.height * size.height
        return PointerPosition(screen.first, x.coerceIn(0f, size.width - 1f), scaledY.coerceIn(0f, size.height - 1f))
    }

    private fun centreOf(screen: Pair<String, FrameSize>) =
        PointerPosition(screen.first, screen.second.width / 2f, screen.second.height / 2f)
}
