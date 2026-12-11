package dev.rajab.linkdesk.diagnostics

/** Collects durations of one pipeline stage for the diagnostics report. Thread-safe. */
class StageTimer {
    private var count = 0L
    private var totalNanos = 0L
    private var maxNanos = 0L

    @Synchronized
    fun record(nanos: Long) {
        count++
        totalNanos += nanos
        if (nanos > maxNanos) maxNanos = nanos
    }

    /** Runs [block] and records how long it took. */
    inline fun <T> time(block: () -> T): T {
        val start = System.nanoTime()
        try {
            return block()
        } finally {
            record(System.nanoTime() - start)
        }
    }

    @Synchronized
    fun summary(): String =
        if (count == 0L) "n=0" else "n=$count avg=${ms(totalNanos / count)} max=${ms(maxNanos)}"

    private fun ms(nanos: Long) = "%.1fms".format(nanos / 1_000_000.0)
}
