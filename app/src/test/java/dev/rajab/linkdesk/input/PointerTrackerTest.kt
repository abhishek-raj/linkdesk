package dev.rajab.linkdesk.input

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class PointerTrackerTest {
    private fun sample(
        dx: Float = 0f,
        dy: Float = 0f,
        absoluteX: Float = 0f,
        absoluteY: Float = 0f,
        buttons: Int = 0,
        scroll: Float = 0f,
    ) = MouseSample(dx, dy, absoluteX, absoluteY, buttons, scroll)

    @Test
    fun `starts centred and moves by relative deltas`() {
        val tracker = PointerTracker(width = 200, height = 100)

        val actions = tracker.process(sample(dx = 10f, dy = -5f))

        assertEquals(listOf(PointerAction.Moved(110f, 45f)), actions)
    }

    @Test
    fun `keeps moving past where the phone's cursor would stop and clamps to the frame`() {
        val tracker = PointerTracker(width = 200, height = 100)

        // Android's cursor is pinned at the same absolute spot; relative motion still counts.
        tracker.process(sample(dx = 500f, absoluteX = 1079f))
        val actions = tracker.process(sample(dx = 10f, absoluteX = 1079f))

        assertEquals(emptyList<PointerAction>(), actions)
        assertEquals(199f, tracker.x)
    }

    @Test
    fun `falls back to absolute movement when no relative axes are reported`() {
        val tracker = PointerTracker(width = 200, height = 100)
        tracker.process(sample(absoluteX = 10f, absoluteY = 10f))

        val actions = tracker.process(sample(absoluteX = 14f, absoluteY = 7f))

        assertEquals(listOf(PointerAction.Moved(104f, 47f)), actions)
    }

    @Test
    fun `touchpad samples without a position do not disturb the mouse's absolute fallback`() {
        val tracker = PointerTracker(width = 200, height = 100)
        tracker.process(sample(absoluteX = 10f, absoluteY = 10f))

        // A touchpad click: no movement and no position, which must not read as a jump to 0,0.
        val click = tracker.process(MouseSample(0f, 0f, 0f, 0f, MotionEvent.BUTTON_PRIMARY, hasAbsolute = false))
        val mouse = tracker.process(sample(absoluteX = 14f, absoluteY = 7f))

        assertEquals(listOf(PointerAction.Pressed(MouseButton.PRIMARY)), click)
        assertEquals(listOf(PointerAction.Moved(104f, 47f), PointerAction.Released(MouseButton.PRIMARY)), mouse)
    }

    @Test
    fun `reports button changes after movement`() {
        val tracker = PointerTracker(width = 200, height = 100)

        val press = tracker.process(sample(dx = 1f, buttons = MotionEvent.BUTTON_PRIMARY or MotionEvent.BUTTON_SECONDARY))
        val release = tracker.process(sample(buttons = MotionEvent.BUTTON_SECONDARY))

        assertEquals(
            listOf(
                PointerAction.Moved(101f, 50f),
                PointerAction.Pressed(MouseButton.PRIMARY),
                PointerAction.Pressed(MouseButton.SECONDARY),
            ),
            press,
        )
        assertEquals(listOf(PointerAction.Released(MouseButton.PRIMARY)), release)
        assertEquals(listOf(PointerAction.Released(MouseButton.SECONDARY)), tracker.releaseAll())
        assertEquals(emptyList<PointerAction>(), tracker.releaseAll())
    }

    @Test
    fun `accumulates fractional wheel movement into whole steps`() {
        val tracker = PointerTracker(width = 200, height = 100)

        // Binary-exact fractions keep the expected step counts unambiguous.
        val first = tracker.process(sample(scroll = 0.5f))
        val second = tracker.process(sample(scroll = 0.75f))
        val down = tracker.process(sample(scroll = -2.5f))

        assertEquals(emptyList<PointerAction>(), first)
        assertEquals(listOf(PointerAction.Scrolled(1)), second)
        assertEquals(listOf(PointerAction.Scrolled(-2)), down)
    }
}
