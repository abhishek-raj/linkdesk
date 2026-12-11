package dev.rajab.linkdesk.displaylink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DisplayModesTest {
    private val fullHd = DisplayMode(1920, 1080, 60)
    private val qhd = DisplayMode(2560, 1440, 60)
    private val qhd30 = DisplayMode(2560, 1440, 30)
    private val uhd = DisplayMode(3840, 2160, 60)

    @Test
    fun `parses the preferred mode followed by supported modes`() {
        val modes = DisplayModes.parse(intArrayOf(3840, 2160, 60, 1920, 1080, 60, 2560, 1440, 30))

        assertEquals(DisplayModes(uhd, listOf(fullHd, qhd30)), modes)
        assertNull(DisplayModes.parse(intArrayOf(1920, 1080)))
    }

    @Test
    fun `keeps the preferred mode when it fits the budget`() {
        assertEquals(fullHd, DisplayModes(fullHd, listOf(fullHd, qhd)).choose())
    }

    @Test
    fun `steps down from 4K to the largest smooth mode within budget`() {
        val modes = DisplayModes(uhd, listOf(uhd, qhd30, fullHd, DisplayMode(2560, 1440, 50)))

        assertEquals(DisplayMode(2560, 1440, 50), modes.choose())
    }

    @Test
    fun `falls back to the preferred mode when nothing fits`() {
        assertEquals(uhd, DisplayModes(uhd, listOf(uhd)).choose())
    }
}
