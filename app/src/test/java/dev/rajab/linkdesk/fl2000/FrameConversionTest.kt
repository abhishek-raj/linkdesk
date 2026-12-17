package dev.rajab.linkdesk.fl2000

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

class FrameConversionTest {
    @Test
    fun `converts like packing each pixel and swapping the groups`() {
        val random = Random(1)
        for (format in PixelFormat.entries) {
            val count = FrameConversion.unitPixels(format) * 5
            val pixels = IntArray(count) { random.nextInt() }
            val expected = ByteArray(count * format.bytesPerPixel)
            pixels.forEachIndexed { index, p ->
                WireFormat.putPixel(expected, index * format.bytesPerPixel, (p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF, format)
            }
            WireFormat.swap64(expected)
            val ints = IntArray(FrameConversion.wireInts(count, format) + 1)
            FrameConversion.convert(pixels, 0, count, format, ints, 1)
            val actual = ByteBuffer.allocate(expected.size).order(ByteOrder.LITTLE_ENDIAN)
            actual.asIntBuffer().put(ints, 1, ints.size - 1)
            assertEquals(format.name, expected.toList(), actual.array().toList())
        }
    }

    @Test
    fun `widens columns to whole groups when rows start on one`() {
        assertEquals(Span(8, 3, 24, 9), FrameConversion.widen(9, 3, 17, 9, 1280, 720, PixelFormat.RGB24))
        assertEquals(Span(8, 3, 20, 9), FrameConversion.widen(9, 3, 17, 9, 1280, 720, PixelFormat.RGB565))
        assertEquals(Span(1272, 0, 1280, 720), FrameConversion.widen(1275, -5, 2000, 900, 1280, 720, PixelFormat.RGB24))
        assertNull(FrameConversion.widen(1280, 0, 1300, 10, 1280, 720, PixelFormat.RGB24))
    }

    @Test
    fun `takes whole rows with a margin when groups straddle row ends`() {
        val span = FrameConversion.widen(10, 5, 20, 7, 1366, 768, PixelFormat.RGB24)!!
        assertEquals(Span(0, 4, 1366, 8), span)
        val run = FrameConversion.linearRun(span, 1366, PixelFormat.RGB24)
        // Whole groups only, covering the changed rows.
        assertEquals(0, run.first % 8)
        assertEquals(0, (run.last + 1) % 8)
        assertTrue(run.first <= 5 * 1366 && run.last + 1 >= 7 * 1366)
    }

    @Test
    fun `a whole frame converts from its first pixel to its last`() {
        for (format in PixelFormat.entries) {
            val span = FrameConversion.widen(0, 0, 1366, 768, 1366, 768, format)!!
            assertEquals(0 until 1366 * 768, FrameConversion.linearRun(span, 1366, format))
        }
    }
}
