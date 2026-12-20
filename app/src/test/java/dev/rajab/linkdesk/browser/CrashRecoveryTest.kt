package dev.rajab.linkdesk.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashRecoveryTest {
    @Test
    fun `a tab on screen reopens by itself the first time`() {
        assertTrue(CrashRecovery.shouldReopen(onScreen = true, lastReopenMs = null, nowMs = 1_000))
    }

    @Test
    fun `a tab out of sight waits until it is shown`() {
        assertFalse(CrashRecovery.shouldReopen(onScreen = false, lastReopenMs = null, nowMs = 1_000))
    }

    @Test
    fun `a page that keeps crashing stops reopening until the interval has passed`() {
        val last = 10_000L
        assertFalse(CrashRecovery.shouldReopen(onScreen = true, lastReopenMs = last, nowMs = last + 5_000))
        assertTrue(CrashRecovery.shouldReopen(onScreen = true, lastReopenMs = last, nowMs = last + CrashRecovery.MIN_INTERVAL_MS))
    }
}
