package dev.rajab.linkdesk.desk

import dev.rajab.linkdesk.desk.DeskItem.BrowserWindow
import dev.rajab.linkdesk.desk.DeskItem.Terminal
import dev.rajab.linkdesk.desk.DeskLayout.Companion.PHONE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeskLayoutTest {
    private val terminal = Terminal(1)
    private val browser = BrowserWindow(1)

    @Test
    fun focusedItemFollowsFromThePhoneToTheFirstMonitorAndBack() {
        val layout = DeskLayout()
        layout.show(terminal)
        layout.setMonitors(listOf("a", "b"))
        assertEquals("a", layout.focused)
        assertEquals(terminal, layout.itemOn("a"))
        assertNull(layout.itemOn("b"))

        layout.setMonitors(emptyList())
        assertEquals(listOf(PHONE), layout.screens)
        assertEquals(terminal, layout.itemOn(PHONE))
    }

    @Test
    fun showingAnItemElsewhereReplacesWhatWasThereAndEmptiesItsOldScreen() {
        val layout = DeskLayout()
        layout.setMonitors(listOf("a", "b"))
        layout.show(terminal, "a")
        layout.show(browser, "b")

        layout.show(terminal, "b")

        assertNull(layout.itemOn("a"))
        assertEquals(terminal, layout.itemOn("b"))
        assertNull(layout.screenOf(browser))
    }

    @Test
    fun movingTheFocusedItemTakesTheKeyboardWithItAndWraps() {
        val layout = DeskLayout()
        layout.setMonitors(listOf("a", "b", "c"))
        layout.show(terminal, "a")

        layout.moveFocusedItem(-1)

        assertEquals("c", layout.focused)
        assertEquals(terminal, layout.itemOn("c"))
        assertNull(layout.itemOn("a"))
    }

    @Test
    fun unpluggedMonitorsHideTheirItemsButTheFocusedOneMovesToAnEmptyFirstScreen() {
        val layout = DeskLayout()
        layout.setMonitors(listOf("a", "b", "c"))
        layout.show(browser, "b")
        layout.show(terminal, "c")
        layout.focus("c")

        layout.setMonitors(listOf("a", "b"))

        assertEquals("a", layout.focused)
        assertEquals(terminal, layout.itemOn("a"))
        assertEquals(browser, layout.itemOn("b"))
    }

    @Test
    fun focusedItemStaysHiddenWhenTheFirstScreenIsTaken() {
        val layout = DeskLayout()
        layout.setMonitors(listOf("a", "b"))
        layout.show(browser, "a")
        layout.show(terminal, "b")
        layout.focus("b")

        layout.setMonitors(listOf("a"))

        assertEquals(browser, layout.itemOn("a"))
        assertNull(layout.screenOf(terminal))
    }

    @Test
    fun removingAnItemEmptiesItsScreen() {
        val layout = DeskLayout()
        layout.show(browser)

        assertEquals(PHONE, layout.remove(browser))
        assertNull(layout.focusedItem)
        assertNull(layout.remove(browser))
    }

    @Test
    fun thePhoneScreenGoesOnlyOnMonitorsNeverInThePhonesPreview() {
        val layout = DeskLayout()
        layout.show(DeskItem.PhoneScreen)
        assertNull(layout.itemOn(PHONE))

        layout.setMonitors(listOf("a"))
        layout.show(DeskItem.PhoneScreen, "a")
        assertEquals(DeskItem.PhoneScreen, layout.itemOn("a"))

        // Unplugged while it had the keyboard: it does not follow to the phone.
        layout.setMonitors(emptyList())
        assertNull(layout.itemOn(PHONE))
        assertNull(layout.screenOf(DeskItem.PhoneScreen))
    }
}
