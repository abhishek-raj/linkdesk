package dev.rajab.linkdesk.displaylink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayLinkStatusTest {
    @Test
    fun `maps native codes in dlsdk_status order`() {
        assertEquals(DisplayLinkStatus.SUCCESS, DisplayLinkStatus.of(0))
        assertEquals(DisplayLinkStatus.NO_MONITOR, DisplayLinkStatus.of(4))
        assertEquals(DisplayLinkStatus.BUSY, DisplayLinkStatus.of(10))
        assertEquals(DisplayLinkStatus.UNKNOWN, DisplayLinkStatus.of(99))
        assertEquals(DisplayLinkStatus.UNKNOWN, DisplayLinkStatus.of(-1))
    }

    @Test
    fun `only missing hardware counts as a lost display`() {
        assertTrue(DisplayLinkStatus.NO_MONITOR.displayLost)
        assertFalse(DisplayLinkStatus.TIMEOUT.displayLost)
        assertFalse(DisplayLinkStatus.INVALID_ARGS.displayLost)
    }
}
