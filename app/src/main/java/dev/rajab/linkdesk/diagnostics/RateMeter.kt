package dev.rajab.linkdesk.diagnostics

import android.os.SystemClock

/** Counts events per second over the last few seconds, for diagnostics. Thread-safe. */
class RateMeter(private val windowMs: Long = WINDOW_MS) {
    private val times = ArrayDeque<Long>()

    @Synchronized
    fun mark(nowMs: Long = SystemClock.uptimeMillis()) {
        times.addLast(nowMs)
        dropOld(nowMs)
    }

    @Synchronized
    fun perSecond(nowMs: Long = SystemClock.uptimeMillis()): String {
        dropOld(nowMs)
        return "%.1f".format(times.size * 1000.0 / windowMs)
    }

    private fun dropOld(nowMs: Long) {
        while (times.isNotEmpty() && nowMs - times.first() > windowMs) times.removeFirst()
    }

    private companion object {
        const val WINDOW_MS = 5_000L
    }
}
