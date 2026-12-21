package dev.rajab.linkdesk.desk

import dev.rajab.linkdesk.desk.SavedDeskItems.Restore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SavedDeskItemsTest {
    @Test
    fun browserWindowsAreSavedByTheirPlaceAmongTheWindows() {
        assertEquals("browser:1", SavedDeskItems.encode(DeskItem.BrowserWindow(7), listOf(3, 7)))
        assertNull(SavedDeskItems.encode(DeskItem.BrowserWindow(9), listOf(3, 7)))
        assertEquals(Restore.BrowserWindow(1), SavedDeskItems.decode("browser:1", listOf(1)))
    }

    @Test
    fun terminalsComeBackOnlyIfTheyStillExist() {
        assertEquals("terminal:2", SavedDeskItems.encode(DeskItem.Terminal(2), emptyList()))
        assertEquals(Restore.Item(DeskItem.Terminal(2)), SavedDeskItems.decode("terminal:2", listOf(1, 2)))
        assertNull(SavedDeskItems.decode("terminal:2", listOf(1)))
    }

    @Test
    fun privateWindowsAreSavedAsNothingAndNotCounted() {
        // Window 5 is private: it is not among the saved windows, and its monitor shows nothing next time.
        assertEquals("none", SavedDeskItems.encode(DeskItem.BrowserWindow(5), listOf(3, 7), setOf(5)))
        assertEquals("browser:1", SavedDeskItems.encode(DeskItem.BrowserWindow(7), listOf(3, 7), setOf(5)))
    }

    @Test
    fun aSavedWindowIsFoundAmongTheNormalWindowsOnly() {
        // Windows 3 and 7 are normal, 5 is private and sits between them.
        val windows = listOf(3 to false, 5 to true, 7 to false)
        val saved = SavedDeskItems.encode(DeskItem.BrowserWindow(7), listOf(3, 7), setOf(5))
        assertEquals("browser:1", saved)
        val restore = SavedDeskItems.decode(saved!!, emptyList()) as Restore.BrowserWindow
        assertEquals(7 to false, SavedDeskItems.savedWindow(windows, restore.index) { it.second })
        assertNull(SavedDeskItems.savedWindow(windows, 2) { it.second })
    }

    @Test
    fun thePhoneScreenIsSavedAndComesBack() {
        assertEquals("phone", SavedDeskItems.encode(DeskItem.PhoneScreen, emptyList()))
        assertEquals(Restore.Item(DeskItem.PhoneScreen), SavedDeskItems.decode("phone", emptyList()))
    }

    @Test
    fun nothingAndUnknownText() {
        assertEquals("none", SavedDeskItems.encode(null, emptyList()))
        assertEquals(Restore.Nothing, SavedDeskItems.decode("none", listOf(1)))
        assertNull(SavedDeskItems.decode("video:1", listOf(1)))
        assertNull(SavedDeskItems.decode("terminal", listOf(1)))
    }
}
