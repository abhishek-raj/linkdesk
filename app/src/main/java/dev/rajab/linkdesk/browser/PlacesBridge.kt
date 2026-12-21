package dev.rajab.linkdesk.browser

import android.content.Context
import dev.rajab.linkdesk.R
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Answers the requests of LinkDesk's own pages (home, bookmarks, history; in the built-in
 * extension's pages folder) for the bookmarks and history in [places]. Main thread.
 */
class PlacesBridge(private val context: Context, private val places: Places) {
    private val dayFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)
    private val timeFormat = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

    /** Answers [request] from one of the browser's pages, in a private window if [private]. */
    fun handle(request: JSONObject, private: Boolean): GeckoResult<Any> {
        val result = GeckoResult<Any>()
        val reply = { value: JSONObject -> result.complete(message(value)) }
        val done = { reply(JSONObject().put("ok", true)) }
        when (request.optString("op")) {
            // A private window's new tab shows no top sites, which come from browsing.
            "home" -> places.home { top, recent ->
                reply(
                    JSONObject()
                        .put("private", private)
                        .put("topSites", entries(if (private) emptyList() else top))
                        .put("bookmarks", bookmarks(recent)),
                )
            }
            "bookmarks" -> places.bookmarks(request.optString("query")) { reply(JSONObject().put("items", bookmarks(it))) }
            "updateBookmark" -> {
                val url = request.optString("url").trim()
                if (!VisitFilter.isWeb(url)) {
                    reply(JSONObject().put("error", "address"))
                } else {
                    places.updateBookmark(request.optLong("id"), url, request.optString("title"), request.optString("folder"), done)
                }
            }
            "deleteBookmark" -> places.deleteBookmark(request.optLong("id"), done)
            "importBookmarks" -> DocumentFiles.readText(context, arrayOf("text/html", "application/xhtml+xml", "text/plain", "application/octet-stream")) { text ->
                if (text == null) return@readText reply(JSONObject().put("cancelled", true))
                val entries = NetscapeBookmarks.parse(text)
                places.importBookmarks(entries) { added -> reply(JSONObject().put("found", entries.size).put("added", added)) }
            }
            "exportBookmarks" -> places.allBookmarks { all ->
                val name = "bookmarks-${LocalDate.now()}.html"
                DocumentFiles.writeText(context, name, "text/html", NetscapeBookmarks.write(all)) { saved ->
                    reply(JSONObject().put("saved", saved).put("count", all.size))
                }
            }
            "history" -> {
                val before = request.optJSONObject("before")?.let { HistoryCursor(it.optLong("time"), it.optLong("id")) }
                val limit = request.optInt("limit", HISTORY_PAGE).coerceIn(1, HISTORY_PAGE * 4)
                places.history(request.optString("query"), before, limit) { page ->
                    val next = page.next?.let { JSONObject().put("time", it.time).put("id", it.id) }
                    reply(JSONObject().put("items", history(page.items)).put("next", next ?: JSONObject.NULL))
                }
            }
            "deleteHistory" -> places.deleteHistory(request.optString("url"), done)
            "clearHistory" -> {
                val since = HistoryDays.clearSince(request.optString("range"), System.currentTimeMillis(), ZoneId.systemDefault())
                if (since == null) reply(JSONObject().put("error", "range")) else places.clearHistory(since, done)
            }
            else -> reply(JSONObject().put("error", "unknown"))
        }
        return result
    }

    private fun entries(list: List<PlaceEntry>) = JSONArray().apply {
        list.forEach { put(JSONObject().put("url", it.url).put("title", it.title)) }
    }

    private fun bookmarks(list: List<Places.Bookmark>) = JSONArray().apply {
        list.forEach { put(JSONObject().put("id", it.id).put("url", it.url).put("title", it.title).put("folder", it.folder).put("added", it.added)) }
    }

    private fun history(items: List<HistoryItem>): JSONArray {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        return JSONArray().apply {
            for (item in items) {
                val label = when (HistoryDays.label(item.day, today)) {
                    HistoryDays.Label.TODAY -> context.getString(R.string.history_today)
                    HistoryDays.Label.YESTERDAY -> context.getString(R.string.history_yesterday)
                    HistoryDays.Label.DATE -> dayFormat.format(item.day)
                }
                put(
                    JSONObject()
                        .put("url", item.url)
                        .put("title", item.title)
                        .put("time", item.time)
                        .put("timeLabel", timeFormat.format(Instant.ofEpochMilli(item.time).atZone(zone)))
                        .put("day", item.day.toString())
                        .put("dayLabel", label),
                )
            }
        }
    }

    companion object {
        private const val HISTORY_PAGE = 300

        /**
         * What a page's request is answered with: JSON text, which the page parses. GeckoView
         * passes only plain values (strings, numbers, booleans) back to an extension, not org.json
         * objects ("Invalid event data for callback").
         */
        fun message(value: JSONObject): Any = value.toString()
    }
}
