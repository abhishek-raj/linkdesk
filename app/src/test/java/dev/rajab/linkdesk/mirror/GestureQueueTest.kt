package dev.rajab.linkdesk.mirror

import dev.rajab.linkdesk.mirror.GesturePlanner.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GestureQueueTest {
    private val queue = GestureQueue()
    private val a = PhonePoint(100f, 500f)

    @Test
    fun `moves made meanwhile become one, and a lift takes the place of a waiting move`() {
        queue.add(Step.StrokeStart(a), 0, 2000)
        queue.add(Step.StrokeMove(PhonePoint(100f, 510f)), 10, 2000)
        queue.add(Step.StrokeMove(PhonePoint(100f, 520f)), 20, 2000)
        assertEquals(2, queue.size)
        queue.add(Step.StrokeEnd(PhonePoint(100f, 530f)), 30, 2000)
        assertEquals(Step.StrokeStart(a) to 0L, queue.next())
        assertEquals(Step.StrokeEnd(PhonePoint(100f, 530f)) to 30L, queue.next())
        assertNull(queue.next())
    }

    @Test
    fun `gestures wait their turn, a tap after a lift is not merged away`() {
        queue.add(Step.StrokeEnd(a), 0, 2000)
        queue.add(Step.Tap(a), 5, 2000)
        assertEquals(Step.StrokeEnd(a), queue.next()?.first)
        assertEquals(Step.Tap(a), queue.next()?.first)
    }

    @Test
    fun `wheel swipes the same way add up, within half the screen`() {
        queue.add(Step.Swipe(a, PhonePoint(100f, 660f), 200), 0, 2000)
        queue.add(Step.Swipe(a, PhonePoint(100f, 660f), 200), 5, 2000)
        val merged = queue.next()?.first as Step.Swipe
        assertEquals(320f, merged.to.y - merged.from.y, 0.01f)
        assertNull(queue.next())

        // The other way, or too far: separate swipes.
        queue.add(Step.Swipe(a, PhonePoint(100f, 660f), 200), 0, 2000)
        queue.add(Step.Swipe(a, PhonePoint(100f, 340f), 200), 5, 2000)
        assertEquals(2, queue.size)
        queue.clear()
        queue.add(Step.Swipe(PhonePoint(100f, 0f), PhonePoint(100f, 900f), 200), 0, 2000)
        queue.add(Step.Swipe(PhonePoint(100f, 0f), PhonePoint(100f, 900f), 200), 5, 2000)
        assertEquals(2, queue.size)
    }

    @Test
    fun `a merged swipe near the edge starts earlier so all of it fits`() {
        val nearBottom = PhonePoint(100f, 1900f)
        queue.add(Step.Swipe(nearBottom, PhonePoint(100f, 1999f), 200), 0, 2000)
        queue.add(Step.Swipe(nearBottom, PhonePoint(100f, 1999f), 200), 5, 2000)
        val merged = queue.next()?.first as Step.Swipe
        assertEquals(1999f, merged.to.y, 0.01f)
        assertEquals(198f, merged.to.y - merged.from.y, 0.01f)
    }
}
