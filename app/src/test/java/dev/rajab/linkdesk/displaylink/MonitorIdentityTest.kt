package dev.rajab.linkdesk.displaylink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MonitorIdentityTest {
    private fun edid(serialNumber: Long = 0x01020304, name: String? = "DELL U2720Q", serialText: String? = null): ByteArray {
        val bytes = ByteArray(128)
        byteArrayOf(0, -1, -1, -1, -1, -1, -1, 0).copyInto(bytes)
        // "DEL": D=4, E=5, L=12 in five-bit letters.
        val maker = (4 shl 10) or (5 shl 5) or 12
        bytes[8] = (maker shr 8).toByte()
        bytes[9] = maker.toByte()
        bytes[10] = 0x34
        bytes[11] = 0x12
        for (i in 0..3) bytes[12 + i] = (serialNumber shr (8 * i)).toByte()
        fun descriptor(offset: Int, tag: Int, text: String) {
            bytes[offset + 3] = tag.toByte()
            val padded = (text + "\n").padEnd(13, ' ')
            padded.forEachIndexed { index, c -> bytes[offset + 5 + index] = c.code.toByte() }
        }
        name?.let { descriptor(72, 0xFC, it) }
        serialText?.let { descriptor(90, 0xFF, it) }
        bytes[54] = 1 // A timing descriptor, not a display descriptor.
        return bytes
    }

    @Test
    fun readsMakerModelSerialAndName() {
        val parsed = Edid.parse(edid(serialText = "ABC123"))!!
        assertEquals("DEL", parsed.maker)
        assertEquals(0x1234, parsed.productCode)
        assertEquals(0x01020304L, parsed.serialNumber)
        assertEquals("DELL U2720Q", parsed.name)
        assertEquals("ABC123", parsed.serialText)
    }

    @Test
    fun keyFollowsTheMonitorAcrossPorts() {
        val onPort1 = MonitorIdentity.of("USB_6015-1^0", edid(serialText = "ABC123"))
        val onPort2 = MonitorIdentity.of("USB_6015-1^1", edid(serialText = "ABC123"))
        assertEquals(onPort1.key, onPort2.key)
        assertEquals("monitor:DEL-1234:ABC123", onPort1.key)
        assertEquals("DELL U2720Q", onPort1.name)
    }

    @Test
    fun monitorsWithoutSerialNumbersAreTiedToTheirPort() {
        val identity = MonitorIdentity.of("USB_6015-1^1", edid(serialNumber = 0, name = null))
        assertEquals("monitor:DEL-1234@USB_6015-1^1", identity.key)
        assertEquals("DEL-1234", identity.name)
    }

    @Test
    fun unreadableEdidFallsBackToThePort() {
        assertNull(Edid.parse(ByteArray(64)))
        assertEquals("port:USB_6015-1^0", MonitorIdentity.of("USB_6015-1^0", null).key)
    }
}
