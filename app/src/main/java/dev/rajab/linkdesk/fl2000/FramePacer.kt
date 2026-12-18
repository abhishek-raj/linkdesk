package dev.rajab.linkdesk.fl2000

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * When to start sending each frame while pacing (docs/fl2000-protocol.md §10.4): one frame per
 * scan-out period on an absolute deadline chain, so a late start does not delay the frames after
 * it. Each step is nudged by how much of earlier frames the adapter had not taken yet when the
 * frame was due: more than [TARGET_BACKLOG_FRAMES] moves the next deadline later, less moves it
 * earlier, so the chain follows the adapter's real scan-out about one frame ahead of it.
 *
 * [next] is called by one thread; the others may be called from any thread.
 */
class FramePacer(private val nominalHz: Double, private val frameBytes: Int) {
    /** The scan-out period in nanoseconds: from the nominal rate until a measured one arrives. */
    @Volatile
    var periodNs: Double = 1e9 / nominalHz
        private set

    /** Whether [periodNs] comes from the frame counter. */
    @Volatile
    var measured = false
        private set

    /** Deadlines reached, the backlog summed over them (in frames), and how often the chain restarted. */
    @Volatile
    var deadlines = 0L
        private set

    @Volatile
    var backlogSum = 0.0
        private set

    @Volatile
    var restarts = 0L
        private set

    /** Paces by [hz], measured from the frame counter, from now on; ignored if far from nominal. */
    fun setMeasuredRefresh(hz: Double) {
        if (!hz.isFinite() || abs(hz / nominalHz - 1) > MAX_MEASURED_DEVIATION) return
        periodNs = 1e9 / hz
        measured = true
    }

    /**
     * The deadline after [deadlineNs], given [backlogBytes] of earlier frames still queued just
     * before the frame due then was submitted at [nowNs]. If that deadline has passed already,
     * the chain starts again from [nowNs] rather than sending frames back to back to catch up.
     */
    fun next(deadlineNs: Long, backlogBytes: Long, nowNs: Long): Long {
        val backlog = backlogBytes.toDouble() / frameBytes
        val correction = (GAIN * (backlog - TARGET_BACKLOG_FRAMES)).coerceIn(-MAX_CORRECTION, MAX_CORRECTION)
        val step = (periodNs * (1 + correction)).roundToLong()
        deadlines++
        backlogSum += backlog
        val next = deadlineNs + step
        if (next > nowNs) return next
        restarts++
        return nowNs + step
    }

    fun describe(): String {
        val average = if (deadlines > 0) backlogSum / deadlines else 0.0
        return "paced at %.3f Hz (%s), backlog avg %.2f frames, %d restarts"
            .format(1e9 / periodNs, if (measured) "measured" else "nominal", average, restarts)
    }

    companion object {
        /**
         * How much of the previous frame should still be queued when the next is due: a few ms of
         * slack against scheduling delays, so the adapter never waits for data.
         */
        const val TARGET_BACKLOG_FRAMES = 0.25

        // The share of the backlog error corrected per frame, and the most a step may change.
        const val GAIN = 0.1
        const val MAX_CORRECTION = 0.05

        // A measured rate further than this from nominal is a misread, not the real rate.
        const val MAX_MEASURED_DEVIATION = 0.05
    }
}
