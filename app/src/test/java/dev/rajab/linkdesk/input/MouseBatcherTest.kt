package dev.rajab.linkdesk.input

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MouseBatcherTest {
    private val batcher = MouseBatcher()

    private fun move(dx: Float, buttons: Int = 0, time: Long = 0) =
        MouseSample(dx, 0f, 0f, 0f, buttons, eventTimeMs = time)

    @Test
    fun `asks for one drain per burst`() {
        assertTrue(batcher.add(move(1f)))
        assertFalse(batcher.add(move(1f)))

        batcher.drain()

        assertTrue(batcher.add(move(1f)))
    }

    @Test
    fun `adds up moves with the same buttons and keeps the oldest time`() {
        batcher.add(move(2f, time = 10))
        batcher.add(move(3f, time = 20))

        assertEquals(listOf(move(5f, time = 10)), batcher.drain())
    }

    @Test
    fun `keeps button changes as separate samples in order`() {
        val pressed = MotionEvent.BUTTON_PRIMARY
        batcher.add(move(1f))
        batcher.add(move(0f, buttons = pressed))
        batcher.add(move(4f, buttons = pressed))
        batcher.add(move(0f))

        assertEquals(listOf(move(1f), move(4f, buttons = pressed), move(0f)), batcher.drain())
    }
}
