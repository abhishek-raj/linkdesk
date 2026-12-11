package dev.rajab.linkdesk.displaylink

/** Where a USB device sits on the bus, as DisplayLink Direct identifies attached devices. */
data class UsbAddress(val busNumber: Int, val deviceAddress: Int) {
    companion object {
        /** Parses `UsbDevice.getDeviceName()`, which has the form `/dev/bus/usb/<bus>/<address>`. */
        fun fromDeviceName(deviceName: String): UsbAddress? {
            val parts = deviceName.split('/').filter { it.isNotEmpty() }
            if (parts.size < 2) return null
            val bus = parts[parts.size - 2].toIntOrNull() ?: return null
            val address = parts[parts.size - 1].toIntOrNull() ?: return null
            return UsbAddress(bus, address)
        }
    }
}
