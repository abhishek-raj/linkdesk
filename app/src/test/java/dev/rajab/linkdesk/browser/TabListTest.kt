package dev.rajab.linkdesk.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TabListTest {
    private val tabs = TabList<String>()

    @Test
    fun `new tabs go at the end and are selected`() {
        tabs.add("a")
        tabs.add("b")

        assertEquals(listOf("a", "b"), tabs.tabs)
        assertEquals("b", tabs.selected)
    }

    @Test
    fun `tabs opened from a link follow their opener in the order they were opened`() {
        tabs.add("a")
        tabs.add("z")
        tabs.select(0)

        tabs.add("a1", opener = "a", select = false)
        tabs.add("a2", opener = "a", select = false)

        assertEquals(listOf("a", "a1", "a2", "z"), tabs.tabs)
        assertEquals("a", tabs.selected)
    }

    @Test
    fun `adding before the selected tab keeps it selected`() {
        tabs.add("a")
        tabs.add("b")

        tabs.add("first", select = false, index = 0)

        assertEquals("b", tabs.selected)
    }

    @Test
    fun `closing the selected tab selects the next one, or the previous one at the end`() {
        listOf("a", "b", "c").forEach { tabs.add(it) }
        tabs.select(1)

        tabs.remove("b")
        assertEquals("c", tabs.selected)
        tabs.remove("c")
        assertEquals("a", tabs.selected)
        tabs.remove("a")
        assertNull(tabs.selected)
        assertEquals(-1, tabs.selectedIndex)
    }

    @Test
    fun `closing another tab keeps the selection`() {
        listOf("a", "b", "c").forEach { tabs.add(it) }

        tabs.remove("a")

        assertEquals("c", tabs.selected)
    }

    @Test
    fun `next and previous wrap around, and numbers pick a tab or the last one`() {
        listOf("a", "b", "c").forEach { tabs.add(it) }

        tabs.selectRelative(1)
        assertEquals("a", tabs.selected)
        tabs.selectRelative(-1)
        assertEquals("c", tabs.selected)
        tabs.selectNumber(2)
        assertEquals("b", tabs.selected)
        tabs.selectNumber(5)
        assertEquals("b", tabs.selected)
        tabs.selectNumber(9)
        assertEquals("c", tabs.selected)
    }
}
