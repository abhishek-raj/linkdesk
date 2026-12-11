package dev.rajab.linkdesk.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DisplayModeTest {
    @Test
    fun `round-trips through its stored form`() {
        val mode = DisplayMode(2560, 1440, 60)

        assertEquals("2560x1440@60", mode.serialize())
        assertEquals(mode, DisplayMode.parse(mode.serialize()))
    }

    @Test
    fun `rejects malformed stored values`() {
        assertNull(DisplayMode.parse("2560x1440"))
        assertNull(DisplayMode.parse("auto"))
    }
}
