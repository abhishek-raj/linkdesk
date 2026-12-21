package dev.rajab.linkdesk.mirror

import dev.rajab.linkdesk.input.MouseButton
import dev.rajab.linkdesk.mirror.GesturePlanner.GlobalAction
import dev.rajab.linkdesk.mirror.GesturePlanner.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GesturePlannerTest {
    private val planner = GesturePlanner(longPressMs = 500, slopPx = 16f)
    private val a = PhonePoint(100f, 200f)

    @Test
    fun `a click is a tap where the button went down`() {
        assertTrue(planner.press(MouseButton.PRIMARY, a, 0).isEmpty())
        assertTrue(planner.move(PhonePoint(105f, 203f)).isEmpty())
        assertEquals(listOf(Step.Tap(a)), planner.release(MouseButton.PRIMARY, PhonePoint(105f, 203f)))
        assertNull(planner.longPressAt)
    }

    @Test
    fun `pressing and moving drags a finger from the press point until the release`() {
        planner.press(MouseButton.PRIMARY, a, 0)
        val far = PhonePoint(100f, 300f)
        assertEquals(listOf(Step.StrokeStart(a), Step.StrokeMove(far)), planner.move(far))
        assertEquals(listOf(Step.StrokeMove(PhonePoint(100f, 400f))), planner.move(PhonePoint(100f, 400f)))
        assertEquals(listOf(Step.StrokeEnd(PhonePoint(100f, 420f))), planner.release(MouseButton.PRIMARY, PhonePoint(100f, 420f)))
        assertTrue(planner.move(PhonePoint(0f, 0f)).isEmpty())
    }

    @Test
    fun `holding still puts the finger down for a long press, which a move turns into a drag`() {
        planner.press(MouseButton.PRIMARY, a, 1_000)
        assertEquals(1_500L, planner.longPressAt)
        assertTrue(planner.longPressDue(1_400).isEmpty())
        assertEquals(listOf(Step.StrokeStart(a)), planner.longPressDue(1_500))
        assertEquals(listOf(Step.StrokeMove(PhonePoint(101f, 201f))), planner.move(PhonePoint(101f, 201f)))
        assertEquals(listOf(Step.StrokeEnd(a)), planner.release(MouseButton.PRIMARY, a))
    }

    @Test
    fun `the right button is Back and the middle one Home`() {
        assertEquals(listOf(Step.Global(GlobalAction.BACK)), planner.press(MouseButton.SECONDARY, a, 0))
        assertEquals(listOf(Step.Global(GlobalAction.HOME)), planner.press(MouseButton.TERTIARY, a, 0))
        assertTrue(planner.release(MouseButton.SECONDARY, a).isEmpty())
    }

    @Test
    fun `wheel notches swipe the other way, kept on the screen`() {
        val height = 2000
        val notch = height * GesturePlanner.NOTCH_FRACTION
        // Up: the finger moves down, to bring what is above into view.
        val up = planner.wheel(1, PhonePoint(500f, 1000f), height).single() as Step.Swipe
        assertEquals(PhonePoint(500f, 1000f), up.from)
        assertEquals(1000f + notch, up.to.y, 0.01f)
        val down = planner.wheel(-2, PhonePoint(500f, 1000f), height).single() as Step.Swipe
        assertEquals(1000f - 2 * notch, down.to.y, 0.01f)
        // Near the bottom edge the swipe starts higher so all of it fits.
        val edge = planner.wheel(1, PhonePoint(500f, 1990f), height).single() as Step.Swipe
        assertEquals(1999f, edge.to.y, 0.01f)
        assertEquals(notch, edge.to.y - edge.from.y, 0.01f)
        // Many notches at once are capped at half the screen.
        val many = planner.wheel(-50, PhonePoint(500f, 1999f), height).single() as Step.Swipe
        assertEquals(height * GesturePlanner.MAX_SWIPE_FRACTION, many.from.y - many.to.y, 0.01f)
    }

    @Test
    fun `no wheel swipes while a button is held, and a cancel lifts a finger that is down`() {
        planner.press(MouseButton.PRIMARY, a, 0)
        assertTrue(planner.wheel(1, a, 2000).isEmpty())
        assertTrue(planner.cancel(a).isEmpty())
        planner.press(MouseButton.PRIMARY, a, 0)
        planner.longPressDue(600)
        assertEquals(listOf(Step.StrokeEnd(PhonePoint(1f, 1f))), planner.cancel(PhonePoint(1f, 1f)))
        assertTrue(planner.release(MouseButton.PRIMARY, a).isEmpty())
    }
}
