package dev.rajab.linkdesk.mirror

import dev.rajab.linkdesk.mirror.GesturePlanner.GlobalAction
import dev.rajab.linkdesk.mirror.GesturePlanner.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureGateTest {
    private val a = PhonePoint(10f, 20f)
    private val steps = listOf(Step.Tap(a), Step.StrokeStart(a), Step.StrokeMove(a), Step.Global(GlobalAction.BACK), Step.Swipe(a, a, 200))

    @Test
    fun `everything goes through while LinkDesk is not in front`() {
        assertEquals(steps, GestureGate.allowed(steps, blocked = false))
    }

    @Test
    fun `while LinkDesk is in front no touch reaches the phone, only Back and Home`() {
        assertEquals(listOf(Step.Global(GlobalAction.BACK)), GestureGate.allowed(steps, blocked = true))
    }

    @Test
    fun `a finger that is down lifts where it is when LinkDesk comes in front`() {
        assertEquals(listOf(Step.StrokeEnd(a)), GestureGate.onBlocked(a))
        assertTrue(GestureGate.onBlocked(null).isEmpty())
    }

    @Test
    fun `LinkDesk is in front while any of its screens is, through switches between them`() {
        val activities = ResumedActivities()
        assertFalse(activities.inFront.value)
        activities.resumed()
        // Opening the touchpad from the main screen: the new one resumes before the old one pauses.
        activities.resumed()
        activities.paused()
        assertTrue(activities.inFront.value)
        activities.paused()
        assertFalse(activities.inFront.value)
        activities.paused()
        assertFalse(activities.inFront.value)
    }
}
