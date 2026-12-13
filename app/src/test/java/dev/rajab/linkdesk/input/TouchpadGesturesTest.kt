package dev.rajab.linkdesk.input

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchpadGesturesTest {
    private val samples = mutableListOf<MouseSample>()
    private var natural = true
    private val touchpad = TouchpadGestures(naturalScroll = { natural }) { samples += it }

    private val primary = MotionEvent.BUTTON_PRIMARY
    private val secondary = MotionEvent.BUTTON_SECONDARY

    private fun buttons() = samples.map { it.buttonState }

    private fun tap(atMs: Long, id: Long = 1) {
        touchpad.onDown(id, 100f, 100f, atMs)
        touchpad.onUp(id, atMs + 80)
    }

    @Test
    fun `one finger moves the pointer, further when it moves fast`() {
        touchpad.onDown(1, 100f, 100f, 0)
        touchpad.onMove(1, 110f, 100f, 1000) // slow: 10 dp in a second
        touchpad.onMove(1, 160f, 100f, 1025) // fast: 50 dp in 25 ms
        touchpad.onUp(1, 1100)

        val (slow, fast) = samples
        assertEquals(10f * TouchpadGestures.SLOW_GAIN, slow.relativeX, 0.01f)
        assertEquals(50f * TouchpadGestures.FAST_GAIN, fast.relativeX, 0.01f)
        assertTrue(samples.all { !it.hasAbsolute && it.buttonState == 0 })
    }

    @Test
    fun `a tap clicks the primary button`() {
        tap(atMs = 0)

        assertEquals(listOf(primary, 0), buttons())
    }

    @Test
    fun `no click after moving or after a long press`() {
        touchpad.onDown(1, 100f, 100f, 0)
        touchpad.onMove(1, 130f, 100f, 50)
        touchpad.onUp(1, 100)
        touchpad.onDown(1, 100f, 100f, 1000)
        touchpad.onUp(1, 1000 + TouchpadGestures.TAP_MS + 1)

        assertTrue(samples.all { it.buttonState == 0 })
    }

    @Test
    fun `tapping again and holding drags, and a quick second tap double-clicks`() {
        tap(atMs = 0)
        touchpad.onDown(1, 100f, 100f, 200)
        touchpad.onMove(1, 150f, 100f, 300)
        touchpad.onUp(1, 400)

        assertEquals(listOf(primary, 0, primary, primary, 0), buttons())
        assertTrue(samples[3].relativeX > 0f)

        samples.clear()
        tap(atMs = 2000)
        tap(atMs = 2200)
        assertEquals(listOf(primary, 0, primary, 0), buttons())
    }

    @Test
    fun `a two-finger tap right-clicks`() {
        touchpad.onDown(1, 100f, 100f, 0)
        touchpad.onDown(2, 140f, 100f, 20)
        touchpad.onUp(2, 120)
        touchpad.onUp(1, 130)

        assertEquals(listOf(secondary, 0), buttons())
    }

    @Test
    fun `two fingers scroll in the chosen direction and the last finger does not move the pointer`() {
        fun drag(): Float {
            samples.clear()
            touchpad.onDown(1, 100f, 100f, 0)
            touchpad.onDown(2, 140f, 100f, 0)
            for (step in 1..4) {
                touchpad.onMove(1, 100f, 100f + step * 10, step * 20L)
                touchpad.onMove(2, 140f, 100f + step * 10, step * 20L)
            }
            touchpad.onUp(2, 100)
            touchpad.onMove(1, 200f, 200f, 120)
            touchpad.onUp(1, 140)
            assertTrue(samples.all { it.relativeX == 0f && it.relativeY == 0f && it.buttonState == 0 })
            return samples.sumOf { it.verticalScroll.toDouble() }.toFloat()
        }

        // Fingers moving down pull the content down, as the wheel does when scrolling up.
        assertTrue(drag() > 0f)
        natural = false
        assertTrue(drag() < 0f)
    }

    @Test
    fun `on-screen buttons stay held while the pointer moves`() {
        touchpad.setButton(primary, pressed = true, timeMs = 0)
        touchpad.onDown(1, 100f, 100f, 10)
        touchpad.onMove(1, 140f, 100f, 60)
        touchpad.onUp(1, 400)
        touchpad.setButton(primary, pressed = false, timeMs = 500)

        assertEquals(listOf(primary, primary, 0), buttons())
    }
}
