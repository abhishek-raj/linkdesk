package dev.rajab.linkdesk.browser

/** How the toolbar fits extension buttons into its slots. */
object ExtensionToolbar {
    /** Extension buttons the toolbar has room for, the overflow button included when needed. */
    const val SLOTS = 3

    /**
     * How many of [count] buttons show on the toolbar with [slots] places, and whether the rest
     * go in the overflow menu, whose button then takes the last place.
     */
    fun split(count: Int, slots: Int = SLOTS): Pair<Int, Boolean> = when {
        count <= slots -> count to false
        else -> (slots - 1).coerceAtLeast(0) to true
    }
}

/** When to ask addons.mozilla.org for extension updates by itself. */
object ExtensionUpdates {
    const val INTERVAL_MS = 24 * 60 * 60 * 1000L

    /** Whether a check is due, [INTERVAL_MS] after the [last] one (0: never); a clock set back makes it due. */
    fun isDue(last: Long, now: Long, interval: Long = INTERVAL_MS): Boolean = last <= 0 || now < last || now - last >= interval
}

/** Which downloads are extensions to install rather than files to save. */
object ExtensionFiles {
    const val MIME_TYPE = "application/x-xpinstall"

    /** Whether a response of [contentType] from [url] is an extension package (.xpi). */
    fun isExtension(contentType: String?, url: String?): Boolean {
        if (contentType?.substringBefore(';')?.trim().equals(MIME_TYPE, ignoreCase = true)) return true
        val path = url?.substringBefore('#')?.substringBefore('?') ?: return false
        return path.endsWith(".xpi", ignoreCase = true) && (path.startsWith("https://") || path.startsWith("http://"))
    }
}
