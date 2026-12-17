package dev.rajab.linkdesk.fl2000

/** A region of a frame to convert: columns [left, right) of rows [top, bottom). */
data class Span(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val pixels: Long get() = (right - left).toLong() * (bottom - top)
}

/**
 * Converting Android pixels to FL2000 wire format in pieces. The chip reads 8-byte groups with
 * their halves swapped, so only whole groups can be rewritten: a [unit][unitPixels] of whole
 * pixels that fills whole groups is the smallest piece.
 */
object FrameConversion {
    /** The fewest whole pixels that fill whole 8-byte groups: 4 in RGB565, 8 in RGB24. */
    fun unitPixels(format: PixelFormat): Int = when (format) {
        PixelFormat.RGB565 -> 4
        PixelFormat.RGB24 -> 8
    }

    /** Wire ints (4 bytes each) that [pixels] pixels take; [pixels] is a multiple of the unit. */
    fun wireInts(pixels: Int, format: PixelFormat): Int = pixels * format.bytesPerPixel / 4

    /**
     * The region to convert for a change in [left, right) × [top, bottom) of a [width] × [height]
     * frame, or null if the change is outside it. Columns widen to unit boundaries when every row
     * starts on one; otherwise groups straddle row ends, so the span is whole rows with one more
     * on each side, of which [linearRun] gives the part to convert.
     */
    fun widen(left: Int, top: Int, right: Int, bottom: Int, width: Int, height: Int, format: PixelFormat): Span? {
        val l = left.coerceAtLeast(0)
        val t = top.coerceAtLeast(0)
        val r = right.coerceAtMost(width)
        val b = bottom.coerceAtMost(height)
        if (l >= r || t >= b) return null
        val unit = unitPixels(format)
        if (width % unit == 0) return Span(l / unit * unit, t, minOf(width, (r + unit - 1) / unit * unit), b)
        return Span(0, (t - 1).coerceAtLeast(0), width, (b + 1).coerceAtMost(height))
    }

    /**
     * For a span of whole rows: the pixels, counted from the frame's start, to convert, from the
     * first unit boundary in its first row to the last in its last row. It covers every row but
     * the first and last, and those too at the frame's top and bottom.
     */
    fun linearRun(span: Span, width: Int, format: PixelFormat): IntRange {
        val unit = unitPixels(format)
        val start = (span.top * width + unit - 1) / unit * unit
        val end = span.bottom * width / unit * unit
        return start until end
    }

    /**
     * Converts [count] (a multiple of the unit) ARGB pixels from [src] at [srcOffset] into wire
     * ints in [dst] from [dstOffset], already swapped: little-endian ints that are, in memory,
     * the frame's bytes. RGB24 is B, G, R per pixel; RGB565 a little-endian word.
     */
    fun convert(src: IntArray, srcOffset: Int, count: Int, format: PixelFormat, dst: IntArray, dstOffset: Int) {
        var s = srcOffset
        var d = dstOffset
        val end = srcOffset + count
        when (format) {
            PixelFormat.RGB565 -> while (s < end) {
                val i0 = rgb565(src[s]) or (rgb565(src[s + 1]) shl 16)
                val i1 = rgb565(src[s + 2]) or (rgb565(src[s + 3]) shl 16)
                dst[d] = i1
                dst[d + 1] = i0
                s += 4
                d += 2
            }
            PixelFormat.RGB24 -> while (s < end) {
                val p0 = src[s]
                val p1 = src[s + 1]
                val p2 = src[s + 2]
                val p3 = src[s + 3]
                val p4 = src[s + 4]
                val p5 = src[s + 5]
                val p6 = src[s + 6]
                val p7 = src[s + 7]
                // Ints w0..w5 hold B0 G0 R0 B1 | G1 R1 B2 G2 | R2 B3 G3 R3 | B4 G4 R4 B5 |
                // G5 R5 B6 G6 | R6 B7 G7 R7 and go out as w1 w0 w3 w2 w5 w4.
                dst[d] = ((p1 ushr 8) and 0xFFFF) or (p2 shl 16)
                dst[d + 1] = (p0 and 0xFFFFFF) or (p1 shl 24)
                dst[d + 2] = (p4 and 0xFFFFFF) or (p5 shl 24)
                dst[d + 3] = ((p2 ushr 16) and 0xFF) or ((p3 and 0xFFFFFF) shl 8)
                dst[d + 4] = ((p6 ushr 16) and 0xFF) or ((p7 and 0xFFFFFF) shl 8)
                dst[d + 5] = ((p5 ushr 8) and 0xFFFF) or (p6 shl 16)
                s += 8
                d += 6
            }
        }
    }

    private fun rgb565(argb: Int): Int =
        ((argb ushr 8) and 0xF800) or ((argb ushr 5) and 0x07E0) or ((argb ushr 3) and 0x001F)
}
