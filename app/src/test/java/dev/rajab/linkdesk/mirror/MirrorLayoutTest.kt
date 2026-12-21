package dev.rajab.linkdesk.mirror

import dev.rajab.linkdesk.display.FrameSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MirrorLayoutTest {
    private val portrait = MirrorLayout(phone = FrameSize(1080, 2400), monitor = FrameSize(1920, 1080))

    @Test
    fun `a portrait phone fits the monitor's height, centred between bars`() {
        assertEquals(FrameSize(486, 1080), portrait.capture)
        assertEquals((1920 - 486) / 2, portrait.left)
        assertEquals(0, portrait.top)
    }

    @Test
    fun `a landscape phone fits the width, with bars above and below`() {
        val layout = MirrorLayout(phone = FrameSize(2400, 1080), monitor = FrameSize(1920, 1080))
        assertEquals(FrameSize(1920, 864), layout.capture)
        assertEquals(0, layout.left)
        assertEquals(108, layout.top)
    }

    @Test
    fun `a phone smaller than the monitor is not enlarged`() {
        val layout = MirrorLayout(phone = FrameSize(720, 1280), monitor = FrameSize(3840, 2160))
        assertEquals(FrameSize(720, 1280), layout.capture)
        assertEquals((3840 - 720) / 2, layout.left)
        assertEquals((2160 - 1280) / 2, layout.top)
    }

    @Test
    fun `monitor points map to phone pixels and back`() {
        val centre = portrait.toPhone(portrait.left + 243f, 540f)
        assertEquals(540f, centre.x, 0.01f)
        assertEquals(1200f, centre.y, 0.01f)
        val corner = portrait.toPhone(portrait.left.toFloat(), 0f)
        assertEquals(PhonePoint(0f, 0f), corner)
        for (point in listOf(PhonePoint(0f, 0f), PhonePoint(540f, 1200f), PhonePoint(1000f, 2300f))) {
            val (x, y) = portrait.toMonitor(point)
            val back = portrait.toPhone(x, y)
            assertEquals(point.x, back.x, 0.01f)
            assertEquals(point.y, back.y, 0.01f)
        }
    }

    @Test
    fun `points on the bars are outside, and map to the picture's nearest edge`() {
        assertFalse(portrait.contains(10f, 500f))
        assertTrue(portrait.contains(portrait.left + 1f, 500f))
        assertEquals(0f, portrait.toPhone(10f, 500f).x, 0f)
        assertEquals(1079f, portrait.toPhone(1910f, 500f).x, 0f)
        assertEquals(2399f, portrait.toPhone(portrait.left + 100f, 5000f).y, 0f)
    }
}
