package dev.rajab.linkdesk.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RowDamageTest {
    @Test
    fun `groups changed rows into contiguous bands`() {
        val previous = longArrayOf(1, 2, 3, 4, 5, 6)
        val current = longArrayOf(1, 9, 9, 4, 5, 9)

        assertEquals(listOf(1..2, 5..5), RowDamage.changedBands(previous, current))
    }

    @Test
    fun `reports nothing for an unchanged grid`() {
        assertEquals(emptyList<IntRange>(), RowDamage.changedBands(longArrayOf(1, 2), longArrayOf(1, 2)))
    }

    @Test
    fun `needs a full redraw without a comparable previous render`() {
        assertNull(RowDamage.changedBands(null, longArrayOf(1)))
        assertNull(RowDamage.changedBands(longArrayOf(1), longArrayOf(1, 2)))
    }
}
