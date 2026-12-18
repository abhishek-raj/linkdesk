package dev.rajab.linkdesk.fl2000

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EdidTest {
    @Test
    fun `assembles a block from little-endian dwords`() {
        val dwords = IntArray(32) { 0x03020100 + it * 0x04040404 }
        val block = EdidAssembly.fromDwords(dwords)
        assertArrayEquals(ByteArray(128) { it.toByte() }, block)
        assertTrue(EdidAssembly.headerOk(0xFFFFFF00.toInt(), 0x00FFFFFF))
        assertFalse(EdidAssembly.headerOk(0, 0))
    }

    @Test
    fun `reassembles IT66121 bursts that lose their first three bytes`() {
        val source = ByteArray(512) { (it * 7 + 1).toByte() }
        source[0] = 0x00
        source[1] = 0xFF.toByte()
        source[2] = 0xFF.toByte()
        val burst = { segment: Int, offset: Int, count: Int ->
            val start = segment * 256 + offset
            source.copyOfRange(start + 3, start + count)
        }
        assertArrayEquals(source.copyOfRange(0, 128), EdidAssembly.iteBlock(0, burst))
        assertArrayEquals(source.copyOfRange(128, 256), EdidAssembly.iteBlock(1, burst))
        // Block 2 would need offset -3 for its first three bytes, which stay zero.
        val block2 = EdidAssembly.iteBlock(2, burst)
        assertArrayEquals(ByteArray(3), block2.copyOfRange(0, 3))
        assertArrayEquals(source.copyOfRange(259, 384), block2.copyOfRange(3, 128))
    }

    @Test
    fun `finds modes in established, detailed and CEA timings`() {
        val edid = ByteArray(256)
        edid[35] = 0x20 // 640x480@60
        for (i in 38 until 54) edid[i] = 0x01
        // 1920x1080@60, 148.5 MHz, 280 / 45 blanking.
        intArrayOf(0x02, 0x3A, 0x80, 0x18, 0x71, 0x38, 0x2D, 0x40).forEachIndexed { i, b -> edid[54 + i] = b.toByte() }
        edid[126] = 1
        // CEA block: video data block with VIC 4 (native) and 16, then the HDMI vendor block.
        intArrayOf(0x02, 0x03, 13, 0x00, 0x42, 0x84, 0x10, 0x65, 0x03, 0x0C, 0x00, 0x10, 0x00)
            .forEachIndexed { i, b -> edid[128 + i] = b.toByte() }
        val modes = EdidModes.parse(edid)
        assertTrue(modes.offers(640, 480))
        assertTrue(modes.offers(1280, 720))
        assertTrue(modes.offers(1920, 1080))
        assertFalse(modes.offers(1024, 768))
        assertTrue(modes.hdmi)

        val baseOnly = EdidModes.parse(edid.copyOfRange(0, 128))
        assertFalse(baseOnly.offers(1280, 720))
        assertTrue(baseOnly.offers(1920, 1080))
        assertFalse(baseOnly.hdmi)
    }

    @Test
    fun `reads standard timings`() {
        val edid = ByteArray(128)
        for (i in 38 until 54) edid[i] = 0x01
        edid[38] = ((1280 / 8) - 31).toByte()
        edid[39] = 0xC0.toByte() // 16:9, 60 Hz
        assertEquals(setOf("1280x720@60"), EdidModes.parse(edid).modes)
    }

    @Test
    fun `reads sync polarity from detailed timings with separate sync`() {
        val edid = ByteArray(128)
        for (i in 38 until 54) edid[i] = 0x01
        // 1920x1080@60, 2200 x 1125 in total: +H +V, then the same as -H -V, then analog sync.
        for ((offset, flags) in listOf(54 to 0x1E, 72 to 0x18, 90 to 0x00)) {
            intArrayOf(0x02, 0x3A, 0x80, 0x18, 0x71, 0x38, 0x2D, 0x40).forEachIndexed { i, b -> edid[offset + i] = b.toByte() }
            edid[offset + 17] = flags.toByte()
        }
        val timings = EdidModes.parse(edid).timings
        assertEquals(listOf(SyncPolarity.POSITIVE, SyncPolarity.NEGATIVE, null), timings.map { it.polarity })
        assertEquals(DetailedTiming(1920, 1080, 2200, 1125, 60, SyncPolarity.POSITIVE), timings[0])
    }

    @Test
    fun `checks the block checksum`() {
        val block = ByteArray(128)
        block[0] = 0x10
        block[127] = 0xF0.toByte()
        assertTrue(EdidAssembly.checksumOk(block))
        block[5] = 1
        assertFalse(EdidAssembly.checksumOk(block))
    }
}
