package dev.rajab.linkdesk.browser

/** When a tab whose page process crashed, or was ended by Android, reopens by itself. */
internal object CrashRecovery {
    /** At most once in this long per tab, so a page that keeps crashing stops with ⚠ and waits for Reload. */
    const val MIN_INTERVAL_MS = 30_000L

    /**
     * Whether a tab reopens now: only while it is [onScreen] (others reopen when shown), and not
     * if it already did less than [MIN_INTERVAL_MS] ago ([lastReopenMs], on the same clock as [nowMs]).
     */
    fun shouldReopen(onScreen: Boolean, lastReopenMs: Long?, nowMs: Long): Boolean =
        onScreen && (lastReopenMs == null || nowMs - lastReopenMs >= MIN_INTERVAL_MS)
}
