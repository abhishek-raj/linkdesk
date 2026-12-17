package dev.rajab.linkdesk.fl2000

/** Wire packing for FL2000 frames. */
object WireFormat {
    /**
     * Swaps the two 4-byte halves of every 8-byte group, as the chip reads them exchanged. A
     * trailing partial group is left alone; frames are padded to a multiple of 8 bytes.
     */
    fun swap64(bytes: ByteArray, length: Int = bytes.size) {
        var i = 0
        while (i + 8 <= length) {
            for (k in 0 until 4) {
                val t = bytes[i + k]
                bytes[i + k] = bytes[i + 4 + k]
                bytes[i + 4 + k] = t
            }
            i += 8
        }
    }

    /** Writes one pixel of 8-bit [r], [g], [b] at [offset], unswapped. */
    fun putPixel(out: ByteArray, offset: Int, r: Int, g: Int, b: Int, format: PixelFormat) {
        when (format) {
            PixelFormat.RGB24 -> {
                out[offset] = b.toByte()
                out[offset + 1] = g.toByte()
                out[offset + 2] = r.toByte()
            }
            PixelFormat.RGB565 -> {
                val v = ((r shr 3) shl 11) or ((g shr 2) shl 5) or (b shr 3)
                out[offset] = v.toByte()
                out[offset + 1] = (v shr 8).toByte()
            }
        }
    }
}

/**
 * A bring-up test picture: colour bars, a grey ramp, fine vertical lines (which come out scrambled
 * if the 64-bit swap is wrong) and a box whose position depends on the frame index.
 */
object TestPattern {
    private val BARS = intArrayOf(
        0xFFFFFF, 0xFFFF00, 0x00FFFF, 0x00FF00, 0xFF00FF, 0xFF0000, 0x0000FF, 0x000000,
    )
    private const val BOX = 0xFF8000

    /** Frame [index] of [count], packed and swapped, ready to send. */
    fun frame(width: Int, height: Int, format: PixelFormat, index: Int, count: Int): ByteArray {
        val bpp = format.bytesPerPixel
        val stride = width * bpp
        val out = ByteArray(stride * height)
        val bars = row(width, format) { x -> BARS[x * BARS.size / width] }
        val ramp = row(width, format) { x -> 0x010101 * (x * 255 / (width - 1).coerceAtLeast(1)) }
        val lines = row(width, format) { x ->
            // One-pixel lines on the left half, two-pixel lines on the right.
            val on = if (x < width / 2) x % 2 == 0 else (x / 2) % 2 == 0
            if (on) 0xFFFFFF else 0x000000
        }
        for (y in 0 until height) {
            val template = when {
                y < height * 2 / 3 -> bars
                y < height * 5 / 6 -> ramp
                else -> lines
            }
            System.arraycopy(template, 0, out, y * stride, stride)
        }
        val size = height / 5
        val x0 = (width - size) * index / (count - 1).coerceAtLeast(1)
        val y0 = height / 3 - size / 2
        for (y in y0 until y0 + size) {
            for (x in x0 until x0 + size) {
                WireFormat.putPixel(out, (y * width + x) * bpp, BOX shr 16, (BOX shr 8) and 0xFF, BOX and 0xFF, format)
            }
        }
        WireFormat.swap64(out)
        return out
    }

    private inline fun row(width: Int, format: PixelFormat, colour: (Int) -> Int): ByteArray {
        val bpp = format.bytesPerPixel
        val out = ByteArray(width * bpp)
        for (x in 0 until width) {
            val c = colour(x)
            WireFormat.putPixel(out, x * bpp, c shr 16, (c shr 8) and 0xFF, c and 0xFF, format)
        }
        return out
    }
}
