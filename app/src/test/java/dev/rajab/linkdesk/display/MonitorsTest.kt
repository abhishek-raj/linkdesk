package dev.rajab.linkdesk.display

import dev.rajab.linkdesk.displaylink.DisplayModes
import dev.rajab.linkdesk.displaylink.MonitorIdentity
import dev.rajab.linkdesk.displaylink.MonitorInfo
import dev.rajab.linkdesk.displaylink.OffMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class MonitorsTest {
    private class FakeBackend : MonitorBackend {
        override val monitors = MutableStateFlow<List<MonitorInfo>>(emptyList())
        override val offMonitors = MutableStateFlow<List<OffMonitor>>(emptyList())
        override var onFrameWanted: ((String) -> Unit)? = null
        val calls = mutableListOf<String>()
        var given: Map<String, Int> = emptyMap()

        val sinks = mutableMapOf<String, FrameSink>()

        override fun sinkFor(id: String): FrameSink = sinks.getOrPut(id) { FrameSink { _, _ -> } }
        override fun setContent(id: String, content: Boolean) {
            calls += "content $id $content"
        }
        override fun setCardNote(id: String, note: String?) {
            calls += "note $id $note"
        }
        override fun setRequestedModes(modes: Map<String, DisplayMode>) {
            calls += "modes ${modes.keys}"
        }
        override fun setOffMonitors(keys: Set<String>) {
            calls += "off $keys"
        }
        override fun setOrder(order: List<String>) {
            calls += "order $order"
        }
        override fun identify() {
            calls += "identify"
        }
        override fun setNumbers(numbers: Map<String, Int>) {
            given = numbers
        }
    }

    private fun monitor(id: String, key: String = "key-$id", number: Int = 1): MonitorInfo {
        val mode = DisplayMode(1920, 1080, 60)
        return MonitorInfo(id, MonitorIdentity(key, ""), number, mode, DisplayModes(mode, listOf(mode)))
    }

    private val displayLink = FakeBackend()
    private val fresco = FakeBackend()
    private val monitors = Monitors(listOf(displayLink, fresco), CoroutineScope(Dispatchers.Unconfined))

    @Test
    fun `lists every backend's monitors in backend order and numbers them across all`() {
        displayLink.monitors.value = listOf(monitor("USB_1^0", number = 1), monitor("USB_1^1", number = 2))
        fresco.monitors.value = listOf(monitor("FL2K_a", number = 1))
        assertEquals(listOf("USB_1^0" to 1, "USB_1^1" to 2, "FL2K_a" to 3), monitors.monitors.value.map { it.id to it.number })
        assertEquals(mapOf("USB_1^0" to 1, "USB_1^1" to 2), displayLink.given)
        assertEquals(mapOf("FL2K_a" to 3), fresco.given)
    }

    @Test
    fun `arranges by the order of keys, others after, and tells every backend`() {
        displayLink.monitors.value = listOf(monitor("USB_1^0"), monitor("USB_1^1"))
        fresco.monitors.value = listOf(monitor("FL2K_a"), monitor("FL2K_b"))
        monitors.setOrder(listOf("key-FL2K_b", "key-USB_1^1"))
        assertEquals(listOf("FL2K_b", "USB_1^1", "USB_1^0", "FL2K_a"), monitors.monitors.value.map { it.id })
        assertEquals(listOf(1, 2, 3, 4), monitors.monitors.value.map { it.number })
        assertEquals(mapOf("FL2K_b" to 1, "FL2K_a" to 4), fresco.given)
        assertEquals(mapOf("USB_1^1" to 2, "USB_1^0" to 3), displayLink.given)
        assertEquals(listOf("order [key-FL2K_b, key-USB_1^1]"), displayLink.calls)
        assertEquals(listOf("order [key-FL2K_b, key-USB_1^1]"), fresco.calls)
    }

    @Test
    fun `routes per-monitor calls to the owner and settings to all`() {
        displayLink.monitors.value = listOf(monitor("USB_1^0"))
        fresco.monitors.value = listOf(monitor("FL2K_a"))
        monitors.setContent("FL2K_a", true)
        monitors.setContent("gone", true)
        monitors.setCardNote("USB_1^0", "stopped")
        monitors.setCardNote("gone", "stopped")
        monitors.setRequestedModes(mapOf("key-FL2K_a" to DisplayMode(640, 480, 60)))
        monitors.identify()
        assertSame(displayLink.sinkFor("USB_1^0"), monitors.sinkFor("USB_1^0"))
        assertSame(fresco.sinkFor("FL2K_a"), monitors.sinkFor("FL2K_a"))
        assertEquals(listOf("note USB_1^0 stopped", "modes [key-FL2K_a]", "identify"), displayLink.calls)
        assertEquals(listOf("content FL2K_a true", "modes [key-FL2K_a]", "identify"), fresco.calls)
    }

    @Test
    fun `passes frame requests on and merges off monitors`() {
        val wanted = mutableListOf<String>()
        monitors.onFrameWanted = { wanted += it }
        fresco.onFrameWanted?.invoke("FL2K_a")
        displayLink.offMonitors.value = listOf(OffMonitor("USB_1^0", MonitorIdentity("k1", "")))
        fresco.offMonitors.value = listOf(OffMonitor("FL2K_a", MonitorIdentity("k2", "")))
        assertEquals(listOf("FL2K_a"), wanted)
        assertEquals(listOf("USB_1^0", "FL2K_a"), monitors.offMonitors.value.map { it.id })
    }
}
