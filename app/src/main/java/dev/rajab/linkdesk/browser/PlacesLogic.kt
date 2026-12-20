package dev.rajab.linkdesk.browser

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.ceil

/** Which visits go into the history: pages the user saw, not redirects, errors or internal pages. */
object VisitFilter {
    // GeckoSession.HistoryDelegate's flags.
    const val TOP_LEVEL = 1
    const val REDIRECT_SOURCE = 8
    const val REDIRECT_SOURCE_PERMANENT = 16
    const val UNRECOVERABLE_ERROR = 32

    fun shouldRecord(url: String, flags: Int): Boolean =
        flags and TOP_LEVEL != 0 &&
            flags and (REDIRECT_SOURCE or REDIRECT_SOURCE_PERMANENT or UNRECOVERABLE_ERROR) == 0 &&
            isWeb(url)

    fun isWeb(url: String): Boolean = url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)
}

/**
 * How often and how recently a page was visited, in one number to sort by, as Firefox's
 * "frecency": each of the latest [SAMPLE] visits counts by its age, scaled up to all visits, and a
 * bookmark counts as a recent visit.
 */
object Frecency {
    const val SAMPLE = 10
    private const val DAY_MS = 24 * 60 * 60 * 1000L

    /** Points for a visit [ageMs] old. */
    fun weight(ageMs: Long): Int = when {
        ageMs < 4 * DAY_MS -> 100
        ageMs < 14 * DAY_MS -> 70
        ageMs < 31 * DAY_MS -> 50
        ageMs < 90 * DAY_MS -> 30
        else -> 10
    }

    /** The score for [recentVisits] (times, any order; the latest [SAMPLE] count) of [totalVisits] in all. */
    fun score(recentVisits: List<Long>, totalVisits: Int, now: Long, bookmarked: Boolean = false): Int {
        val sample = recentVisits.sortedDescending().take(SAMPLE)
        val points = sample.sumOf { weight(now - it) } + if (bookmarked) 100 else 0
        val counted = sample.size + if (bookmarked) 1 else 0
        if (counted == 0) return 0
        val visits = maxOf(totalVisits, sample.size) + if (bookmarked) 1 else 0
        return ceil(visits.toDouble() * points / counted).toInt()
    }
}

/** A page from the history or the bookmarks, for suggestions and the home page. */
data class PlaceEntry(val url: String, val title: String, val frecency: Int, val bookmarked: Boolean = false)

/** Address bar suggestions: pages whose address or title has every word typed. */
object Suggestions {
    const val LIMIT = 8

    /** [url] without its scheme and "www.", as people type it. */
    fun bare(url: String): String = url.substringAfter("://").removePrefix("www.")

    fun matches(query: String, entry: PlaceEntry): Boolean {
        val words = words(query)
        if (words.isEmpty()) return false
        val url = entry.url.lowercase()
        val title = entry.title.lowercase()
        return words.all { url.contains(it) || title.contains(it) }
    }

    /**
     * The best [limit] matches: addresses that start as typed first, then those where a word
     * starts a word of the title or address, then the rest; by frecency within each, bookmarks
     * as if visited more. One entry per address.
     */
    fun rank(query: String, entries: List<PlaceEntry>, limit: Int = LIMIT): List<PlaceEntry> {
        val words = words(query)
        if (words.isEmpty()) return emptyList()
        val typed = query.trim().lowercase()
        return entries
            .groupBy { it.url }
            .map { (url, same) ->
                PlaceEntry(url, same.firstOrNull { it.title.isNotBlank() }?.title.orEmpty(), same.maxOf { it.frecency }, same.any { it.bookmarked })
            }
            .filter { matches(query, it) }
            .sortedWith(compareBy<PlaceEntry> { tier(typed, words, it) }.thenByDescending { it.frecency + if (it.bookmarked) BOOKMARK_BONUS else 0 })
            .take(limit)
    }

    private const val BOOKMARK_BONUS = 100

    private fun tier(typed: String, words: List<String>, entry: PlaceEntry): Int {
        val bare = bare(entry.url.lowercase())
        if (bare.startsWith(typed) || entry.url.lowercase().startsWith(typed)) return 0
        val boundary = Regex("(^|[^\\p{L}\\p{N}])(" + words.joinToString("|") { Regex.escape(it) } + ")")
        return if (boundary.containsMatchIn(entry.title.lowercase()) || boundary.containsMatchIn(bare)) 1 else 2
    }

    private fun words(query: String): List<String> = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
}

/** The home page's top sites: the most frecent page of each site. */
object TopSites {
    const val LIMIT = 8

    fun host(url: String): String = Suggestions.bare(url).substringBefore('/').substringBefore(':').lowercase()

    fun pick(entries: List<PlaceEntry>, limit: Int = LIMIT): List<PlaceEntry> =
        entries.filter { it.frecency > 0 }
            .sortedByDescending { it.frecency }
            .distinctBy { host(it.url) }
            .take(limit)
}

/** A history entry for the history page, with the day it is shown under. */
data class HistoryItem(val url: String, val title: String, val time: Long, val day: LocalDate)

/** One visit, with its row [id], which orders visits of the same millisecond. */
data class HistoryVisit(val id: Long, val url: String, val title: String, val time: Long)

/** Where an older page of the history starts: the visits before this one. */
data class HistoryCursor(val time: Long, val id: Long)

/** The history page's days: each page once per day, at its latest visit, newest first. */
object HistoryDays {
    /**
     * Where the page after [visits] (newest first, as read) starts: after the oldest visit
     * read, not the oldest entry shown, as an entry shows its day's latest visit; null if there
     * is no [more].
     */
    fun nextCursor(visits: List<HistoryVisit>, more: Boolean): HistoryCursor? =
        if (more) visits.lastOrNull()?.let { HistoryCursor(it.time, it.id) } else null

    enum class Label { TODAY, YESTERDAY, DATE }

    /** [visits] as (url, title, time), in any order. */
    fun group(visits: List<Triple<String, String, Long>>, zone: ZoneId): List<HistoryItem> =
        visits.sortedByDescending { it.third }
            .map { (url, title, time) -> HistoryItem(url, title, time, Instant.ofEpochMilli(time).atZone(zone).toLocalDate()) }
            .distinctBy { it.day to it.url }

    fun label(day: LocalDate, today: LocalDate): Label = when (day) {
        today -> Label.TODAY
        today.minusDays(1) -> Label.YESTERDAY
        else -> Label.DATE
    }

    /** When "clear the last hour" or "clear today" starts, for [now]. */
    fun clearSince(range: String, now: Long, zone: ZoneId): Long? = when (range) {
        "hour" -> now - 60 * 60 * 1000L
        "today" -> Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        "all" -> 0L
        else -> null
    }
}

/** A bookmark: its address, title, folder ("" for none) and when it was added (ms). */
data class BookmarkEntry(val url: String, val title: String, val folder: String = "", val added: Long = 0)

/**
 * Bookmarks files in the Netscape format, which Firefox, Chrome and others import and export.
 * Folders are one level: a nested folder becomes "Outer / Inner".
 */
object NetscapeBookmarks {
    private val TAG = Regex("<(/?)(dl|h3|a)\\b([^>]*)>", RegexOption.IGNORE_CASE)
    private val ATTRIBUTE = Regex("([a-zA-Z_-]+)\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s>]+))")

    /** The web bookmarks in [html]; others (javascript:, place:, file:) are left out. */
    fun parse(html: String): List<BookmarkEntry> {
        val result = mutableListOf<BookmarkEntry>()
        val folders = ArrayDeque<String?>()
        var pendingFolder: String? = null
        var position = 0
        while (true) {
            val tag = TAG.find(html, position) ?: break
            position = tag.range.last + 1
            val closing = tag.groupValues[1] == "/"
            when (tag.groupValues[2].lowercase()) {
                "dl" -> if (closing) {
                    folders.removeLastOrNull()
                } else {
                    folders.addLast(pendingFolder)
                    pendingFolder = null
                }
                "h3" -> if (!closing) {
                    val end = html.indexOf("</h3", position, ignoreCase = true).takeIf { it >= 0 } ?: break
                    pendingFolder = text(html.substring(position, end))
                    position = end
                }
                "a" -> if (!closing) {
                    val end = html.indexOf("</a", position, ignoreCase = true).takeIf { it >= 0 } ?: break
                    val attributes = attributes(tag.groupValues[3])
                    val url = attributes["href"]?.trim().orEmpty()
                    if (VisitFilter.isWeb(url)) {
                        val title = text(html.substring(position, end)).ifBlank { url }
                        val added = attributes["add_date"]?.toLongOrNull()?.let { it * 1000 } ?: 0
                        result += BookmarkEntry(url, title, folders.filterNotNull().filter { it.isNotBlank() }.joinToString(" / "), added)
                    }
                    position = end
                }
            }
        }
        return result
    }

    /** [bookmarks] as a bookmarks file, those without a folder first. */
    fun write(bookmarks: List<BookmarkEntry>): String = buildString {
        appendLine("<!DOCTYPE NETSCAPE-Bookmark-file-1>")
        appendLine("<!-- This is an automatically generated file.")
        appendLine("     It will be read and overwritten.")
        appendLine("     DO NOT EDIT! -->")
        appendLine("<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">")
        appendLine("<TITLE>Bookmarks</TITLE>")
        appendLine("<H1>Bookmarks</H1>")
        appendLine("<DL><p>")
        val byFolder = bookmarks.groupBy { it.folder }
        byFolder[""]?.forEach { appendBookmark(it, "    ") }
        for ((folder, inFolder) in byFolder) {
            if (folder.isEmpty()) continue
            val added = inFolder.minOf { it.added } / 1000
            appendLine("    <DT><H3 ADD_DATE=\"$added\">${escape(folder)}</H3>")
            appendLine("    <DL><p>")
            inFolder.forEach { appendBookmark(it, "        ") }
            appendLine("    </DL><p>")
        }
        appendLine("</DL><p>")
    }

    private fun StringBuilder.appendBookmark(bookmark: BookmarkEntry, indent: String) {
        appendLine("$indent<DT><A HREF=\"${escape(bookmark.url)}\" ADD_DATE=\"${bookmark.added / 1000}\">${escape(bookmark.title)}</A>")
    }

    private fun attributes(text: String): Map<String, String> = ATTRIBUTE.findAll(text).associate { match ->
        val value = match.groups[3]?.value ?: match.groups[4]?.value ?: match.groups[5]?.value.orEmpty()
        match.groupValues[1].lowercase() to unescape(value)
    }

    private fun text(html: String): String = unescape(html.replace(Regex("<[^>]*>"), "")).replace(Regex("\\s+"), " ").trim()

    fun escape(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun unescape(text: String): String = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos|nbsp);").replace(text) { match ->
        when (val name = match.groupValues[1]) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            "nbsp" -> " "
            else -> {
                val code = if (name.startsWith("#x", ignoreCase = true)) name.substring(2).toIntOrNull(16) else name.substring(1).toIntOrNull()
                code?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) } ?: match.value
            }
        }
    }
}
