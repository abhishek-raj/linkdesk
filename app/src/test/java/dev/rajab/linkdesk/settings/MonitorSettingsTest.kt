package dev.rajab.linkdesk.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class MonitorSettingsTest {
    @Test
    fun arrangesBySavedOrderThenNaturalOrder() {
        assertEquals(listOf("c", "a", "b", "d"), MonitorSettings.arrange(listOf("a", "b", "c", "d"), listOf("c", "x", "a")))
    }

    @Test
    fun movesOnePlaceAndNotPastTheEnds() {
        assertEquals(listOf("b", "a", "c"), MonitorSettings.move(listOf("a", "b", "c"), "b", -1))
        assertEquals(listOf("a", "b", "c"), MonitorSettings.move(listOf("a", "b", "c"), "c", 1))
        assertEquals(listOf("a", "b", "c"), MonitorSettings.move(listOf("a", "b", "c"), "z", 1))
    }

    @Test
    fun setupsAreTheSameWhateverOrderTheMonitorsArriveIn() {
        val settings = MonitorSettings().withSetup(listOf("b", "a")) { it.copy(order = listOf("b", "a")) }
        assertEquals(listOf("b", "a"), settings.setup(listOf("a", "b")).order)
        assertEquals(SetupSettings(), settings.setup(listOf("c")))
    }

    @Test
    fun aSmallerSetupKeepsTheOrderAndContentOfTheMostRecentLargerOne() {
        val settings = MonitorSettings()
            .withSetup(listOf("a", "b", "c")) { SetupSettings(listOf("c", "a", "b"), mapOf("a" to "terminal:1", "b" to "browser:0")) }
            .withSetup(listOf("a", "b", "c", "d")) { SetupSettings(listOf("d", "a", "b", "c")) }
            .withSetup(listOf("a", "b", "c")) { it }
        val fewer = settings.setup(listOf("a", "c"))
        assertEquals(listOf("c", "a"), fewer.order)
        assertEquals(mapOf("a" to "terminal:1"), fewer.items)
        assertEquals(SetupSettings(), settings.setup(listOf("a", "z")))
    }

    @Test
    fun keepsOnlyTheMostRecentSetups() {
        var settings = MonitorSettings()
        for (i in 1..MonitorSettings.MAX_SETUPS + 5) settings = settings.withSetup(listOf("m$i")) { it.copy(order = listOf("m$i")) }
        assertEquals(MonitorSettings.MAX_SETUPS, settings.setups.size)
        assertEquals(listOf("m${MonitorSettings.MAX_SETUPS + 5}"), settings.setup(listOf("m${MonitorSettings.MAX_SETUPS + 5}")).order)
    }
}
