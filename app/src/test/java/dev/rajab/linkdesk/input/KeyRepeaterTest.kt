package dev.rajab.linkdesk.input

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyRepeaterTest {
    private class FakeScheduler : KeyRepeater.Scheduler {
        var now = 0L
        private val tasks = mutableListOf<Pair<Long, Runnable>>()

        override fun schedule(delayMs: Long, task: Runnable) {
            tasks += now + delayMs to task
        }

        override fun cancel(task: Runnable) {
            tasks.removeAll { it.second === task }
        }

        fun advanceTo(time: Long) {
            while (true) {
                val next = tasks.filter { it.first <= time }.minByOrNull { it.first } ?: break
                tasks.remove(next)
                now = next.first
                next.second.run()
            }
            now = time
        }
    }

    private val scheduler = FakeScheduler()
    private val repeats = mutableListOf<Pair<String, Int>>()
    private val repeater = KeyRepeater<String>(scheduler, { 400 }, { 50 }) { event, count -> repeats += event to count }
    private val keyboard = 7
    private val down = 20
    private val keyA = 29

    @Test
    fun `repeats a held key after the timeout, then at the repeat rate, until released`() {
        repeater.onKeyDown(keyboard, down, "down", repeatable = true)

        scheduler.advanceTo(399)
        assertEquals(emptyList<Pair<String, Int>>(), repeats)
        scheduler.advanceTo(500)
        assertEquals(listOf("down" to 1, "down" to 2, "down" to 3), repeats)

        repeater.onKeyUp(keyboard)
        scheduler.advanceTo(2000)
        assertEquals(3, repeats.size)
    }

    @Test
    fun `only the most recently pressed key repeats`() {
        repeater.onKeyDown(keyboard, down, "down", repeatable = true)
        scheduler.advanceTo(300)
        repeater.onKeyDown(keyboard, keyA, "a", repeatable = true)

        scheduler.advanceTo(740)
        assertEquals(listOf("a" to 1), repeats)
    }

    @Test
    fun `pressing a key that does not repeat stops the held one`() {
        repeater.onKeyDown(keyboard, down, "down", repeatable = true)
        repeater.onKeyDown(keyboard, keyCode = 59, event = "shift", repeatable = false)

        scheduler.advanceTo(2000)
        assertEquals(emptyList<Pair<String, Int>>(), repeats)
    }

    @Test
    fun `releasing a modifier stops the held key, as in Android`() {
        repeater.onKeyDown(keyboard, keyA, "shift+a", repeatable = true)
        scheduler.advanceTo(400)
        repeater.onKeyUp(keyboard) // Shift released, A still held

        scheduler.advanceTo(2000)
        assertEquals(listOf("shift+a" to 1), repeats)
    }

    @Test
    fun `ignores releases on another keyboard`() {
        repeater.onKeyDown(keyboard, down, "down", repeatable = true)
        repeater.onKeyUp(deviceId = 8)

        scheduler.advanceTo(400)
        assertEquals(listOf("down" to 1), repeats)
    }

    @Test
    fun `stops when the keyboard disconnects`() {
        repeater.onKeyDown(keyboard, down, "down", repeatable = true)
        scheduler.advanceTo(450)
        repeater.onDeviceRemoved(keyboard)

        scheduler.advanceTo(2000)
        assertEquals(listOf("down" to 1, "down" to 2), repeats)
    }
}
