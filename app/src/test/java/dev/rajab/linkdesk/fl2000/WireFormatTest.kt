package dev.rajab.linkdesk.fl2000

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class WireFormatTest {
    @Test
    fun `swaps the halves of every 8-byte group`() {
        // RGB24 p0..p2 and part of p2: B0 G0 R0 B1 G1 R1 B2 G2 goes out as G1 R1 B2 G2 B0 G0 R0 B1.
        val bytes = byteArrayOf(0xB0.toByte(), 0x60, 0x70, 0xB1.toByte(), 0x61, 0x71, 0xB2.toByte(), 0x62, 9, 10, 11, 12, 13, 14, 15, 16, 17)
        WireFormat.swap64(bytes)
        assertArrayEquals(
            byteArrayOf(0x61, 0x71, 0xB2.toByte(), 0x62, 0xB0.toByte(), 0x60, 0x70, 0xB1.toByte(), 13, 14, 15, 16, 9, 10, 11, 12, 17),
            bytes,
        )
    }

    @Test
    fun `RGB565 pixels go out as p2 p3 p0 p1`() {
        val bytes = ByteArray(8)
        for (p in 0 until 4) WireFormat.putPixel(bytes, p * 2, p * 8, 0, 0, PixelFormat.RGB565)
        WireFormat.swap64(bytes)
        val words = (0 until 4).map { (bytes[it * 2].toInt() and 0xFF) or ((bytes[it * 2 + 1].toInt() and 0xFF) shl 8) }
        assertEquals(listOf(2 shl 11, 3 shl 11, 0, 1 shl 11), words)
    }

    @Test
    fun `packs RGB24 as B G R and RGB565 as a little-endian word`() {
        val rgb24 = ByteArray(3)
        WireFormat.putPixel(rgb24, 0, 0x11, 0x22, 0x33, PixelFormat.RGB24)
        assertArrayEquals(byteArrayOf(0x33, 0x22, 0x11), rgb24)
        val rgb565 = ByteArray(2)
        WireFormat.putPixel(rgb565, 0, 0xFF, 0x00, 0xFF, PixelFormat.RGB565)
        assertArrayEquals(byteArrayOf(0x1F, 0xF8.toByte()), rgb565)
    }

    @Test
    fun `test pattern is swapped, with bars and the box where expected`() {
        val frame = TestPattern.frame(16, 6, PixelFormat.RGB24, index = 0, count = 4)
        assertEquals(16 * 6 * 3, frame.size)
        WireFormat.swap64(frame)
        fun pixel(x: Int, y: Int) = (0 until 3).map { frame[(y * 16 + x) * 3 + it].toInt() and 0xFF }
        assertEquals(listOf(0xFF, 0xFF, 0xFF), pixel(0, 0)) // white bar
        assertEquals(listOf(0x00, 0xFF, 0xFF), pixel(2, 0)) // yellow, as B G R
        assertEquals(listOf(0x00, 0x00, 0x00), pixel(15, 0)) // black bar
        assertEquals(listOf(0x00, 0x80, 0xFF), pixel(0, 2)) // orange box
    }
}
