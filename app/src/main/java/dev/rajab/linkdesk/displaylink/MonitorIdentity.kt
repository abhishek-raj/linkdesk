package dev.rajab.linkdesk.displaylink

/**
 * What a monitor says about itself in its EDID: maker, model and serial number. [key] names the
 * monitor itself, so settings follow it from one port to another; monitors that report no serial
 * number cannot be told apart from others of the same model, so their key also names the port.
 */
data class MonitorIdentity(val key: String, val name: String) {
    companion object {
        // Serial numbers many monitors report instead of a real one.
        private val PLACEHOLDER_SERIALS = setOf(0L, 0x01010101L, 0xFFFFFFFFL)

        /** The identity of the monitor on [displayId], from its [edid] (null if unreadable). */
        fun of(displayId: String, edid: ByteArray?): MonitorIdentity {
            val info = edid?.let(Edid::parse) ?: return MonitorIdentity("port:$displayId", "")
            val model = "${info.maker}-%04X".format(info.productCode)
            val serial = info.serialText?.takeIf { it.isNotBlank() }
                ?: info.serialNumber.takeIf { it !in PLACEHOLDER_SERIALS }?.toString()
            val key = if (serial != null) "monitor:$model:$serial" else "monitor:$model@$displayId"
            return MonitorIdentity(key, info.name ?: model)
        }
    }
}

/** The few EDID fields LinkDesk uses (VESA E-EDID 1.3/1.4 base block). */
data class Edid(
    /** Three-letter PNP maker id, e.g. "DEL". */
    val maker: String,
    val productCode: Int,
    /** The numeric serial number; 0 if not given. */
    val serialNumber: Long,
    /** The monitor's name descriptor, e.g. "DELL U2720Q". */
    val name: String?,
    /** The serial number descriptor, if any. */
    val serialText: String?,
) {
    companion object {
        private val HEADER = byteArrayOf(0, -1, -1, -1, -1, -1, -1, 0)

        fun parse(bytes: ByteArray): Edid? {
            if (bytes.size < 128 || !bytes.copyOfRange(0, 8).contentEquals(HEADER)) return null
            val makerBits = (bytes.u8(8) shl 8) or bytes.u8(9)
            val maker = String(CharArray(3) { index -> 'A' + (((makerBits shr (10 - 5 * index)) and 0x1F) - 1) })
            val productCode = bytes.u8(10) or (bytes.u8(11) shl 8)
            val serialNumber = (bytes.u8(12).toLong()) or (bytes.u8(13).toLong() shl 8) or
                (bytes.u8(14).toLong() shl 16) or (bytes.u8(15).toLong() shl 24)
            var name: String? = null
            var serialText: String? = null
            // Four 18-byte descriptors; display descriptors start with three zero bytes.
            for (offset in intArrayOf(54, 72, 90, 108)) {
                if (bytes.u8(offset) != 0 || bytes.u8(offset + 1) != 0 || bytes.u8(offset + 2) != 0) continue
                val text = descriptorText(bytes, offset + 5)
                when (bytes.u8(offset + 3)) {
                    0xFC -> name = text
                    0xFF -> serialText = text
                }
            }
            return Edid(maker, productCode, serialNumber, name?.ifBlank { null }, serialText?.ifBlank { null })
        }

        // Up to 13 characters, ended by a line feed and padded with spaces.
        private fun descriptorText(bytes: ByteArray, start: Int): String =
            (start until start + 13)
                .map { bytes.u8(it) }
                .takeWhile { it != 0x0A }
                .map { if (it in 0x20..0x7E) it.toChar() else ' ' }
                .joinToString("")
                .trim()

        private fun ByteArray.u8(index: Int): Int = this[index].toInt() and 0xFF
    }
}
