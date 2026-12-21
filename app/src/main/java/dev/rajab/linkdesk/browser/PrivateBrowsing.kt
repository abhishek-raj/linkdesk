package dev.rajab.linkdesk.browser

/**
 * What a window keeps on the phone. A normal window keeps everything; a private one, as in
 * desktop Firefox, keeps only what the user deliberately saves: bookmarks and downloaded files.
 * Gecko itself keeps a private window's cookies, cache and site data in memory and drops them
 * when the last private tab closes.
 */
object PrivateBrowsing {
    enum class Kept {
        /** Its windows and tabs, to restore them, and the state to reopen crashed tabs from. */
        SESSION,

        /** Visits, for the history, suggestions and top sites. */
        VISITS,

        /** Page titles, for the history and suggestions. */
        TITLES,

        /** Each site's zoom level. */
        ZOOM,

        /** Bookmarks the user makes (Ctrl+D, the star). */
        BOOKMARKS,

        /** Files the user downloads. */
        DOWNLOADS,
    }

    fun keeps(kept: Kept, private: Boolean): Boolean =
        !private || kept == Kept.BOOKMARKS || kept == Kept.DOWNLOADS
}
