package dev.rajab.linkdesk.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalLayoutTest {
    @Test
    fun `fits whole cells and leaves the remainder unused`() {
        val layout = TerminalLayout(widthPx = 1920, heightPx = 1080, cellWidthPx = 16.9f, cellHeightPx = 33)

        assertEquals(113, layout.columns)
        assertEquals(32, layout.rows)
    }

    @Test
    fun `maps pixels to 1-based cells and clamps to the grid`() {
        val layout = TerminalLayout(widthPx = 100, heightPx = 100, cellWidthPx = 10f, cellHeightPx = 20)

        assertEquals(Cell(1, 1), layout.cellAt(0f, 0f))
        assertEquals(Cell(3, 2), layout.cellAt(25f, 39f))
        assertEquals(Cell(10, 5), layout.cellAt(99f, 99f))
        assertEquals(Cell(10, 5), layout.cellAt(500f, 500f))
    }
}
