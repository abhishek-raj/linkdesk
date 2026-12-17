package dev.rajab.linkdesk.fl2000

/** Plain-text facts from the raw descriptors UsbDeviceConnection.getRawDescriptors() returns. */
object UsbDescriptors {
    /** bcdUSB from the device descriptor; 0 if missing. */
    fun bcdUsb(raw: ByteArray): Int = if (raw.size >= 4 && raw[1].toInt() == 1) raw.u16(2) else 0

    /** bcdDevice from the device descriptor; 0 if missing. 0x0200 is the FL2000DX. */
    fun bcdDevice(raw: ByteArray): Int = if (raw.size >= 14 && raw[1].toInt() == 1) raw.u16(12) else 0

    fun describe(raw: ByteArray): List<String> {
        val lines = mutableListOf<String>()
        var i = 0
        while (i + 2 <= raw.size) {
            val length = raw.u8(i)
            val type = raw.u8(i + 1)
            if (length < 2 || i + length > raw.size) {
                lines += "truncated descriptor at byte $i"
                break
            }
            lines += when {
                type == 1 && length >= 18 -> "device: bcdUSB=%04X class=%02X/%02X/%02X ep0-max=%d id=%04X:%04X bcdDevice=%04X configs=%d"
                    .format(raw.u16(i + 2), raw.u8(i + 4), raw.u8(i + 5), raw.u8(i + 6), raw.u8(i + 7),
                        raw.u16(i + 8), raw.u16(i + 10), raw.u16(i + 12), raw.u8(i + 17))
                type == 2 && length >= 9 -> "config %d: interfaces=%d attributes=%02X max-power=%d"
                    .format(raw.u8(i + 5), raw.u8(i + 4), raw.u8(i + 7), raw.u8(i + 8))
                type == 4 && length >= 9 -> "  interface %d alt %d: endpoints=%d class=%02X/%02X/%02X"
                    .format(raw.u8(i + 2), raw.u8(i + 3), raw.u8(i + 4), raw.u8(i + 5), raw.u8(i + 6), raw.u8(i + 7))
                type == 5 && length >= 7 -> "    endpoint %02X %s max-packet=%d interval=%d"
                    .format(raw.u8(i + 2), TRANSFER_TYPES[raw.u8(i + 3) and 3], raw.u16(i + 4) and 0x7FF, raw.u8(i + 6))
                type == 0x30 && length >= 6 -> "      superspeed companion: max-burst=%d attributes=%02X bytes-per-interval=%d"
                    .format(raw.u8(i + 2), raw.u8(i + 3), raw.u16(i + 4))
                type == 0x0B && length >= 8 -> "  interface association: first=%d count=%d class=%02X/%02X/%02X"
                    .format(raw.u8(i + 2), raw.u8(i + 3), raw.u8(i + 4), raw.u8(i + 5), raw.u8(i + 6))
                else -> "  descriptor %02X: %s".format(type, raw.copyOfRange(i, i + length).toHex())
            }
            i += length
        }
        return lines
    }

    private val TRANSFER_TYPES = arrayOf("control", "isochronous", "bulk", "interrupt")

    private fun ByteArray.u8(index: Int): Int = this[index].toInt() and 0xFF
    private fun ByteArray.u16(index: Int): Int = u8(index) or (u8(index + 1) shl 8)
}

internal fun ByteArray.toHex(): String = joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
