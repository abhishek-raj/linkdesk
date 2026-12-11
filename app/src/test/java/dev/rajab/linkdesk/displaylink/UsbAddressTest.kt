package dev.rajab.linkdesk.displaylink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsbAddressTest {
    @Test
    fun `parses bus and address from the device name`() {
        assertEquals(UsbAddress(2, 7), UsbAddress.fromDeviceName("/dev/bus/usb/002/007"))
    }

    @Test
    fun `rejects names without a numeric bus and address`() {
        assertNull(UsbAddress.fromDeviceName("/dev/bus/usb/x/7"))
        assertNull(UsbAddress.fromDeviceName("7"))
    }
}
