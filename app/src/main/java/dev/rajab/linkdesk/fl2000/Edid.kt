package dev.rajab.linkdesk.fl2000

import kotlin.math.roundToInt

/** Putting EDID blocks together from what the FL2000's 4-byte I²C engine can read. */
object EdidAssembly {
    const val BLOCK_SIZE = 128
    private const val BURST = 32
    // The first three header bytes, which the IT66121 cannot return for block 0.
    private val HEADER_START = byteArrayOf(0x00, 0xFF.toByte(), 0xFF.toByte())

    /** A block from 32 little-endian dwords read at offsets 0, 4, … 124 (VGA dongles, slave 0x50). */
    fun fromDwords(dwords: IntArray): ByteArray {
        require(dwords.size == BLOCK_SIZE / 4)
        return ByteArray(BLOCK_SIZE) { i -> (dwords[i / 4] ushr (8 * (i % 4))).toByte() }
    }

    /** Whether the first two dwords hold the EDID header 00 FF FF FF FF FF FF 00. */
    fun headerOk(first: Int, second: Int): Boolean = first == 0xFFFFFF00.toInt() && second == 0x00FFFFFF

    /**
     * Block [block] through the IT66121's DDC master. [burst] (segment, offset, count) returns the
     * count − 3 bytes from offset + 3: the chip loses the first three bytes of every burst, so
     * each 32-byte quarter is read as a 32-byte burst plus a 6-byte one for its first three bytes.
     * Block 0 starts with the fixed header instead. Even blocks from 2 on would need offset −3, so
     * their first three bytes stay zero.
     */
    fun iteBlock(block: Int, burst: (segment: Int, offset: Int, count: Int) -> ByteArray): ByteArray {
        val segment = block / 2
        val base = (block % 2) * BLOCK_SIZE
        val out = ByteArray(BLOCK_SIZE)
        for (q in 0 until BLOCK_SIZE step BURST) {
            burst(segment, base + q, BURST).copyInto(out, q + 3, 0, BURST - 3)
            when {
                block == 0 && q == 0 -> HEADER_START.copyInto(out, 0)
                base + q - 3 >= 0 -> burst(segment, base + q - 3, 6).copyInto(out, q, 0, 3)
            }
        }
        return out
    }

    fun checksumOk(block: ByteArray): Boolean =
        block.size >= BLOCK_SIZE && block.take(BLOCK_SIZE).sumOf { it.toInt() and 0xFF } and 0xFF == 0
}

/** One detailed timing from an EDID: its size, totals, refresh and, for separate sync, polarity. */
data class DetailedTiming(
    val width: Int,
    val height: Int,
    val hTotal: Int,
    val vTotal: Int,
    val refreshHz: Int,
    /** Null unless the descriptor says "digital separate sync", the only kind with both polarities. */
    val polarity: SyncPolarity?,
)

/** The 60 Hz modes a monitor offers, whether it is an HDMI sink, and its detailed timings, from its EDID. */
data class EdidModes(val modes: Set<String>, val hdmi: Boolean, val timings: List<DetailedTiming> = emptyList()) {
    fun offers(width: Int, height: Int): Boolean = key(width, height, 60) in modes

    /** The sync polarity a detailed timing gives for exactly [mode]'s timing (size and totals), if any. */
    fun polarityOf(mode: Fl2000Mode): SyncPolarity? = timings.firstOrNull {
        it.polarity != null && it.width == mode.width && it.height == mode.height &&
            it.hTotal == mode.hTotal && it.vTotal == mode.vTotal
    }?.polarity

    companion object {
        // CEA-861 video codes for progressive 60 Hz modes LinkDesk may use.
        private val VICS = mapOf(1 to (640 to 480), 2 to (720 to 480), 3 to (720 to 480), 4 to (1280 to 720), 16 to (1920 to 1080))
        private val HDMI_OUI = byteArrayOf(0x03, 0x0C, 0x00)

        fun key(width: Int, height: Int, hz: Int) = "${width}x$height@$hz"

        /** Parses the base block and any CEA extensions in [edid] (128 bytes per block). */
        fun parse(edid: ByteArray): EdidModes {
            val modes = mutableSetOf<String>()
            val timings = mutableListOf<DetailedTiming>()
            var hdmi = false
            if (edid.size < EdidAssembly.BLOCK_SIZE) return EdidModes(modes, false)
            // Established timings: 640x480@60, 800x600@60 and 1024x768@60.
            if (edid.u8(35) and 0x20 != 0) modes += key(640, 480, 60)
            if (edid.u8(35) and 0x01 != 0) modes += key(800, 600, 60)
            if (edid.u8(36) and 0x08 != 0) modes += key(1024, 768, 60)
            for (i in 38 until 54 step 2) standardTiming(edid.u8(i), edid.u8(i + 1))?.let(modes::add)
            for (offset in intArrayOf(54, 72, 90, 108)) detailedTiming(edid, offset)?.let(timings::add)
            for (block in 1 until edid.size / EdidAssembly.BLOCK_SIZE) {
                val start = block * EdidAssembly.BLOCK_SIZE
                if (edid.u8(start) != 0x02) continue
                val dtdStart = edid.u8(start + 2)
                var i = start + 4
                while (dtdStart >= 4 && i < start + dtdStart) {
                    val tag = edid.u8(i) shr 5
                    val length = edid.u8(i) and 0x1F
                    if (i + length >= start + EdidAssembly.BLOCK_SIZE) break
                    when (tag) {
                        2 -> for (k in 1..length) {
                            val svd = edid.u8(i + k)
                            // Codes 1-64 carry a "native" flag in bit 7.
                            val vic = if (svd in 129..192) svd and 0x7F else svd
                            VICS[vic]?.let { (w, h) -> modes += key(w, h, 60) }
                        }
                        3 -> if (length >= 3 && edid.copyOfRange(i + 1, i + 4).contentEquals(HDMI_OUI)) hdmi = true
                    }
                    i += length + 1
                }
                if (dtdStart >= 4) {
                    var offset = start + dtdStart
                    // Detailed timings run up to the checksum byte; a zero pixel clock ends them.
                    while (offset + 18 <= start + EdidAssembly.BLOCK_SIZE - 1) {
                        if (edid.u8(offset) == 0 && edid.u8(offset + 1) == 0) break
                        detailedTiming(edid, offset)?.let(timings::add)
                        offset += 18
                    }
                }
            }
            timings.forEach { modes += key(it.width, it.height, it.refreshHz) }
            return EdidModes(modes, hdmi, timings)
        }

        private fun standardTiming(b1: Int, b2: Int): String? {
            if (b1 == 0x01 && b2 == 0x01 || b1 == 0) return null
            val width = (b1 + 31) * 8
            val height = when (b2 shr 6) {
                0 -> width * 10 / 16
                1 -> width * 3 / 4
                2 -> width * 4 / 5
                else -> width * 9 / 16
            }
            return key(width, height, (b2 and 0x3F) + 60)
        }

        private fun detailedTiming(edid: ByteArray, offset: Int): DetailedTiming? {
            val clock = edid.u8(offset) or (edid.u8(offset + 1) shl 8)
            if (clock == 0) return null
            val flags = edid.u8(offset + 17)
            if (flags and 0x80 != 0) return null // interlaced
            val hActive = edid.u8(offset + 2) or ((edid.u8(offset + 4) and 0xF0) shl 4)
            val hBlank = edid.u8(offset + 3) or ((edid.u8(offset + 4) and 0x0F) shl 8)
            val vActive = edid.u8(offset + 5) or ((edid.u8(offset + 7) and 0xF0) shl 4)
            val vBlank = edid.u8(offset + 6) or ((edid.u8(offset + 7) and 0x0F) shl 8)
            val total = (hActive + hBlank).toLong() * (vActive + vBlank)
            if (total == 0L) return null
            // Bits 4:3 = 11 is digital separate sync: bit 2 is V and bit 1 is H, 1 meaning positive.
            val polarity = if (flags and 0x18 == 0x18) SyncPolarity(flags and 0x02 != 0, flags and 0x04 != 0) else null
            val refresh = (clock * 10_000.0 / total).roundToInt()
            return DetailedTiming(hActive, vActive, hActive + hBlank, vActive + vBlank, refresh, polarity)
        }

        private fun ByteArray.u8(index: Int): Int = this[index].toInt() and 0xFF
    }
}
