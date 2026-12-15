package dev.rajab.linkdesk.displaylink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayIdsTest {
    @Test
    fun splitsAdapterAndOutput() {
        assertEquals("USB_6015-10096418", DisplayIds.deviceOf("USB_6015-10096418^1"))
        assertEquals(1, DisplayIds.outputOf("USB_6015-10096418^1"))
        assertEquals(0, DisplayIds.outputOf("USB_6015-10096418"))
    }

    @Test
    fun matchesAdapterBySerialNumber() {
        assertTrue(DisplayIds.isOnAdapter("USB_6015-10096418^0", "10096418"))
        assertFalse(DisplayIds.isOnAdapter("USB_6015-10096418^0", "6418"))
        assertFalse(DisplayIds.isOnAdapter("USB_6015-10096418^0", null))
        assertFalse(DisplayIds.isOnAdapter("USB_6015-10096418^0", ""))
    }

    @Test
    fun ordersByAdapterThenOutputNumerically() {
        val ids = listOf("USB_6015-2^0", "USB_6015-1^10", "USB_6015-1^2", "USB_6015-1^0")
        assertEquals(
            listOf("USB_6015-1^0", "USB_6015-1^2", "USB_6015-1^10", "USB_6015-2^0"),
            ids.sortedWith(DisplayIds.ORDER),
        )
    }
}
