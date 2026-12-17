package dev.rajab.linkdesk.fl2000

import dev.rajab.linkdesk.display.DisplayMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class Fl2000ModeTest {
    @Test
    fun `timing registers match the reference table`() {
        val expected = mapOf(
            Fl2000Mode.VGA_640x480 to intArrayOf(0x02800320, 0x00600089, 0x01E0020D, 0x01C2001C),
            Fl2000Mode.SVGA_800x600 to intArrayOf(0x03200420, 0x008000D9, 0x02580274, 0x01C4001C),
            Fl2000Mode.XGA_1024x768 to intArrayOf(0x04000540, 0x00880129, 0x03000326, 0x02460024),
            Fl2000Mode.HD_1280x720 to intArrayOf(0x05000672, 0x00280105, 0x02D002EE, 0x01F5001F),
            Fl2000Mode.SXGA_1280x1024 to intArrayOf(0x05000698, 0x00700169, 0x0400042A, 0x02A3002A),
            Fl2000Mode.WXGA_1366x768 to intArrayOf(0x05560700, 0x008F0165, 0x0300031E, 0x01C3001C),
            Fl2000Mode.HDP_1600x900 to intArrayOf(0x06400708, 0x005000B1, 0x038403E8, 0x06430064),
            Fl2000Mode.FHD_1920x1080 to intArrayOf(0x07800898, 0x002C00C1, 0x04380465, 0x02A5002A),
        )
        for ((mode, registers) in expected) {
            assertEquals("$mode", registers.toList(), listOf(mode.hTiming1, mode.hTiming2, mode.vTiming1, mode.vTiming2))
        }
    }

    @Test
    fun `hdmi dongles get CEA porches for 640x480 and 720p only`() {
        val vga = Fl2000Mode.VGA_640x480.forHdmi()
        assertEquals(0x00600091, vga.hTiming2)
        assertEquals(0x02420024, vga.vTiming2)
        assertEquals(Fl2000Mode.VGA_640x480.hTotal, vga.hTotal)
        assertEquals(Fl2000Mode.VGA_640x480.vTotal, vga.vTotal)
        val hd = Fl2000Mode.HD_1280x720.forHdmi()
        assertEquals(0x01A5001A, hd.vTiming2)
        assertEquals(Fl2000Mode.HD_1280x720.vTotal, hd.vTotal)
        assertEquals(Fl2000Mode.FHD_1920x1080, Fl2000Mode.FHD_1920x1080.forHdmi())
    }

    @Test
    fun `table PLL values decode to their clocks with a consistent band`() {
        val clocksMhz = listOf(25.200, 40.000, 65.000, 74.286, 107.778, 85.833, 107.778, 148.333)
        for ((mode, mhz) in Fl2000Mode.TABLE.zip(clocksMhz)) {
            assertEquals("$mode", mhz, mode.pixelClockHz / 1e6, 0.001)
            assertEquals("$mode", Pll.bandFor(Pll.vcoMhz(mode.pll)), Pll.band(mode.pll))
        }
    }

    @Test
    fun `synthesis finds the table value for an exact clock and gets close otherwise`() {
        assertEquals(0x003F6119, Pll.synthesize(25.2e6))
        // 148.5 MHz cannot be hit; the nearest is the table's 148.333.
        assertEquals(0x00596106, Pll.synthesize(148.5e6))
        for (target in listOf(74.25e6, 108e6, 85.5e6)) {
            val reg = Pll.synthesize(target)
            assertTrue("$target", abs(Pll.frequencyHz(reg) - target) / target < 0.001)
            assertEquals(Pll.bandFor(Pll.vcoMhz(reg)), Pll.band(reg))
        }
    }

    @Test
    fun `RGB24 only where it fits comfortably on USB 3`() {
        assertEquals(PixelFormat.RGB24, Fl2000Mode.formatFor(Fl2000Mode.HD_1280x720, superSpeed = true))
        assertEquals(PixelFormat.RGB565, Fl2000Mode.formatFor(Fl2000Mode.FHD_1920x1080, superSpeed = true))
        assertEquals(PixelFormat.RGB565, Fl2000Mode.formatFor(Fl2000Mode.VGA_640x480, superSpeed = false))
    }

    @Test
    fun `test plan follows the link speed and the monitor`() {
        val all: (Fl2000Mode) -> Boolean = { true }
        assertEquals(listOf(Fl2000Mode.VGA_640x480), Fl2000Mode.testPlan(superSpeed = false, all))
        assertEquals(listOf(Fl2000Mode.HD_1280x720, Fl2000Mode.FHD_1920x1080), Fl2000Mode.testPlan(true, all))
        assertEquals(listOf(Fl2000Mode.FHD_1920x1080), Fl2000Mode.testPlan(true) { it != Fl2000Mode.HD_1280x720 })
        assertEquals(listOf(Fl2000Mode.HD_1280x720), Fl2000Mode.testPlan(true) { it != Fl2000Mode.FHD_1920x1080 })
        assertEquals(listOf(Fl2000Mode.VGA_640x480), Fl2000Mode.testPlan(true) { false })
    }

    @Test
    fun `offers the monitor's table modes, only 640x480 on USB 2, and at least 640x480`() {
        val edid = EdidModes(setOf("1280x720@60", "1920x1080@60", "2560x1440@60"), hdmi = true)
        assertEquals(listOf(Fl2000Mode.HD_1280x720, Fl2000Mode.FHD_1920x1080), Fl2000Mode.offered(edid, superSpeed = true))
        assertEquals(listOf(Fl2000Mode.VGA_640x480), Fl2000Mode.offered(edid, superSpeed = false))
        assertEquals(Fl2000Mode.TABLE, Fl2000Mode.offered(null, superSpeed = true))
        assertEquals(listOf(Fl2000Mode.VGA_640x480), Fl2000Mode.offered(EdidModes(setOf("2560x1440@60"), false), true))
    }

    @Test
    fun `chooses the requested mode, else the largest, else 1024x768 for an unknown monitor`() {
        val offered = listOf(Fl2000Mode.VGA_640x480, Fl2000Mode.XGA_1024x768, Fl2000Mode.SXGA_1280x1024, Fl2000Mode.HD_1280x720)
        assertEquals(Fl2000Mode.SXGA_1280x1024, Fl2000Mode.choose(offered, null))
        assertEquals(Fl2000Mode.HD_1280x720, Fl2000Mode.choose(offered, DisplayMode(1280, 720, 60)))
        assertEquals(Fl2000Mode.SXGA_1280x1024, Fl2000Mode.choose(offered, DisplayMode(1920, 1080, 60)))
        assertEquals(Fl2000Mode.SXGA_1280x1024, Fl2000Mode.choose(offered, DisplayMode(1280, 720, 75)))
        assertEquals(Fl2000Mode.XGA_1024x768, Fl2000Mode.choose(offered, null, known = false))
        assertEquals(Fl2000Mode.FHD_1920x1080, Fl2000Mode.choose(Fl2000Mode.TABLE, null))
        assertEquals(Fl2000Mode.VGA_640x480, Fl2000Mode.choose(listOf(Fl2000Mode.VGA_640x480), null, known = false))
    }

    @Test
    fun `every table mode fills whole swap groups in both formats`() {
        for (mode in Fl2000Mode.TABLE) {
            for (format in PixelFormat.entries) {
                assertEquals("$mode $format", 0, mode.width * mode.height % FrameConversion.unitPixels(format))
            }
        }
    }

    @Test
    fun `frame sizes are whole 1024-byte packets`() {
        for (mode in listOf(Fl2000Mode.VGA_640x480, Fl2000Mode.HD_1280x720, Fl2000Mode.FHD_1920x1080)) {
            for (format in PixelFormat.entries) assertEquals("$mode $format", 0, mode.frameBytes(format) % 1024)
        }
    }
}
