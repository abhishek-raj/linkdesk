package dev.rajab.linkdesk.browser

/**
 * A tab's reports of the link under the pointer and the link focused with the keyboard (from
 * hover.js in each of its frames), kept apart so a focus report, which a frame's script can
 * cause, never replaces what the pointer is on. Each report carries its time: an older one
 * (from another frame, or from before a clearing) changes nothing.
 */
class LinkReports(private val clockChangeMs: Long = CLOCK_CHANGE_MS) {
    enum class Source { POINTER, FOCUS }

    data class Links(val pointer: String? = null, val focus: String? = null) {
        /** The link to show: the pointer's while the pointer is on the page, else the focused one. */
        fun shown(pointerInPage: Boolean): String? = if (pointerInPage) pointer else focus
    }

    var links = Links()
        private set

    private val newest = LongArray(Source.entries.size)

    /** Takes [url] reported by [source] at [time] (ms, wall clock), [now] being the time now; false if it was older. */
    fun report(source: Source, url: String?, time: Long, now: Long): Boolean {
        val at = time.coerceAtMost(now)
        val latest = newest[source.ordinal]
        // Much older can only be the clock having been set back; then the report counts.
        if (at < latest && latest - at < clockChangeMs) return false
        newest[source.ordinal] = at
        links = when (source) {
            Source.POINTER -> links.copy(pointer = url)
            Source.FOCUS -> links.copy(focus = url)
        }
        return true
    }

    /** Forgets [source]'s link (both if null) at [now]; reports from before then are ignored. */
    fun clear(source: Source?, now: Long) {
        for (each in Source.entries) {
            if (source != null && each != source) continue
            newest[each.ordinal] = now
            links = when (each) {
                Source.POINTER -> links.copy(pointer = null)
                Source.FOCUS -> links.copy(focus = null)
            }
        }
    }

    companion object {
        const val CLOCK_CHANGE_MS = 10_000L
    }
}
