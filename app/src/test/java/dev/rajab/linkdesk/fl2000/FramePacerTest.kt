package dev.rajab.linkdesk.fl2000

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max

class FramePacerTest {
    private val frameBytes = 1_000_000

    @Test
    fun `steps one period at the target backlog and corrects either way within bounds`() {
        val pacer = FramePacer(50.0, frameBytes)
        val atTarget = (FramePacer.TARGET_BACKLOG_FRAMES * frameBytes).toLong()
        assertEquals(1_020_000_000L, pacer.next(1_000_000_000L, atTarget, 1_000_000_000L))
        assertTrue(pacer.next(0, atTarget + frameBytes / 10, 0) > 20_000_000L)
        assertTrue(pacer.next(0, 0, 0) < 20_000_000L)
        assertEquals(21_000_000L, pacer.next(0, 100L * frameBytes, 0))
        assertEquals(19_000_000L, pacer.next(0, -100L * frameBytes, 0))
    }

    @Test
    fun `starts the chain again instead of catching up after a stall`() {
        val pacer = FramePacer(50.0, frameBytes)
        val atTarget = (FramePacer.TARGET_BACKLOG_FRAMES * frameBytes).toLong()
        assertEquals(120_000_000L, pacer.next(0, atTarget, 100_000_000L))
        assertEquals(1L, pacer.restarts)
        assertEquals(20_000_000L, pacer.next(0, atTarget, 5_000_000L))
        assertEquals(1L, pacer.restarts)
    }

    @Test
    fun `uses a measured refresh rate only when it is plausible`() {
        val pacer = FramePacer(60.0, frameBytes)
        pacer.setMeasuredRefresh(30.0)
        pacer.setMeasuredRefresh(Double.NaN)
        assertEquals(1e9 / 60, pacer.periodNs, 1e-6)
        pacer.setMeasuredRefresh(59.94)
        assertEquals(1e9 / 59.94, pacer.periodNs, 1e-6)
        assertTrue(pacer.measured)
    }

    @Test
    fun `keeps the backlog near its target when the real rate differs from the nominal one`() {
        for (realHz in listOf(59.7, 60.0, 60.3)) {
            val pacer = FramePacer(60.0, frameBytes)
            val realPeriodNs = 1e9 / realHz
            var deadline = 0L
            var backlog = 0.0
            var lowest = Double.MAX_VALUE
            repeat(1_200) { frame ->
                val next = pacer.next(deadline, (backlog * frameBytes).toLong(), deadline)
                // The adapter takes data at its own rate; it cannot take what was not sent.
                backlog = max(0.0, backlog + 1 - (next - deadline) / realPeriodNs)
                deadline = next
                if (frame >= 200) lowest = minOf(lowest, backlog)
            }
            assertEquals("$realHz", FramePacer.TARGET_BACKLOG_FRAMES, backlog, 0.1)
            assertTrue("$realHz", lowest > 0.0)
        }
    }
}
