package dev.rajab.linkdesk.fl2000

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Fl2000ProtocolTest {
    @Test
    fun `AVI InfoFrame bytes and checksum`() {
        for (vic in listOf(0, 1, 4, 16)) {
            val avi = It66121.aviInfoFrame(vic)
            assertEquals(14, avi.size)
            val sum = avi.sumOf { it.toInt() and 0xFF } + 0x82 + 0x02 + 0x0D
            assertEquals("vic $vic", 0, sum and 0xFF)
            assertEquals(vic, avi[3].toInt())
        }
        assertEquals(0xA8, It66121.aviInfoFrame(4)[1].toInt() and 0xFF)
        assertEquals(0x58, It66121.aviInfoFrame(1)[1].toInt() and 0xFF)
        assertEquals(0x08, It66121.aviInfoFrame(0)[2].toInt())
        assertEquals(0x00, It66121.aviInfoFrame(16)[2].toInt())
    }

    @Test
    fun `recognises the IT66121 id`() {
        assertTrue(It66121.isIt66121(0x26124954))
        assertFalse(It66121.isIt66121(0x26134954))
        assertFalse(It66121.isIt66121(0))
    }

    @Test
    fun `frame counter rate allows for wrapping`() {
        assertEquals(10, StatusCounter.frameDelta(65530, 4))
        val counter = StatusCounter()
        counter.add(VgaStatus((65530 shl 10) or (1 shl 8)), 0)
        counter.add(VgaStatus(4 shl 10), 100_000_000)
        assertEquals(100.0, counter.hardwareFps, 1e-9)
        assertEquals(1, counter.underflowReads)
        assertEquals(0, counter.overflowReads)
    }

    @Test
    fun `scan-out stats measure the refresh across a counter wrap and count flags`() {
        val stats = ScanoutStats()
        // 60 frames a second for 12 s, starting just before the 16-bit counter wraps.
        for (second in 0..12) {
            val counter = (65500 + 60 * second) and 0xFFFF
            val flags = if (second == 3) 1 shl 8 else 0
            stats.add(VgaStatus((counter shl 10) or flags), second * 1_000_000_000L)
            if (second == 9) assertNull(stats.refreshHz)
        }
        assertEquals(60.0, stats.refreshHz!!, 1e-9)
        assertEquals(13, stats.samples)
        assertEquals(1, stats.underflowSamples)
        assertEquals(0, stats.overflowSamples)
        assertNotNull(stats.afterClear(VgaStatus(1 shl 9)))
        assertNull(stats.afterClear(VgaStatus(1 shl 9)))
        assertNotNull(stats.afterClear(VgaStatus(0)))
        assertEquals(2, stats.stillSetAfterClear)
        assertEquals(3, stats.clears)
    }

    @Test
    fun `describes raw USB descriptors`() {
        val raw = byteArrayOf(
            18, 1, 0x20, 0x03, 0, 0, 0, 9, 0x5C, 0x1D, 0x00, 0x20, 0x00, 0x02, 1, 2, 3, 1,
            9, 4, 0, 1, 1, 0x10, 1, 0, 0,
            7, 5, 0x01, 0x02, 0x00, 0x04, 0,
            6, 0x30, 15, 0, 0, 0,
        )
        assertEquals(0x0320, UsbDescriptors.bcdUsb(raw))
        assertEquals(0x0200, UsbDescriptors.bcdDevice(raw))
        val lines = UsbDescriptors.describe(raw)
        assertEquals(4, lines.size)
        assertTrue(lines[0], lines[0].contains("id=1D5C:2000"))
        assertTrue(lines[1], lines[1].contains("interface 0 alt 1"))
        assertTrue(lines[2], lines[2].contains("endpoint 01 bulk max-packet=1024"))
        assertTrue(lines[3], lines[3].contains("max-burst=15"))
    }
}
