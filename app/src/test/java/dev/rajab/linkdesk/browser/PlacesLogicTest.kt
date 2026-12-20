package dev.rajab.linkdesk.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class PlacesLogicTest {
    private val day = 24 * 60 * 60 * 1000L
    private val now = 1_800_000_000_000L

    @Test
    fun `only pages the user saw are recorded`() {
        assertTrue(VisitFilter.shouldRecord("https://example.com", VisitFilter.TOP_LEVEL))
        assertFalse(VisitFilter.shouldRecord("https://example.com/frame", 0))
        assertFalse(VisitFilter.shouldRecord("http://example.com", VisitFilter.TOP_LEVEL or VisitFilter.REDIRECT_SOURCE))
        assertFalse(VisitFilter.shouldRecord("https://example.com", VisitFilter.TOP_LEVEL or VisitFilter.UNRECOVERABLE_ERROR))
        assertFalse(VisitFilter.shouldRecord("moz-extension://x/pages/home.html", VisitFilter.TOP_LEVEL))
        assertFalse(VisitFilter.shouldRecord("about:blank", VisitFilter.TOP_LEVEL))
    }

    @Test
    fun `frecency favours recent and frequent visits, and bookmarks`() {
        val recentOnce = Frecency.score(listOf(now - day), 1, now)
        val oldOnce = Frecency.score(listOf(now - 60 * day), 1, now)
        val recentOften = Frecency.score(List(5) { now - it * 1000L }, 50, now)
        assertTrue(recentOnce > oldOnce)
        assertTrue(recentOften > recentOnce)
        // Only the latest visits are sampled, scaled up to the total.
        assertEquals(100 * 50, recentOften)
        assertTrue(Frecency.score(listOf(now - 60 * day), 1, now, bookmarked = true) > oldOnce)
        assertEquals(0, Frecency.score(emptyList(), 0, now))
        assertEquals(100, Frecency.score(emptyList(), 0, now, bookmarked = true))
    }

    @Test
    fun `suggestions match every word and put typed addresses first`() {
        val entries = listOf(
            PlaceEntry("https://news.example.com/", "Example News", frecency = 500),
            PlaceEntry("https://www.wikipedia.org/wiki/Example", "Example - Wikipedia", frecency = 900),
            PlaceEntry("https://wiki.example.org/start", "Start page", frecency = 50),
            PlaceEntry("https://other.org/", "Nothing here", frecency = 2000),
            PlaceEntry("https://blog.org/news-today", "Daily", frecency = 5000),
        )
        assertEquals(
            listOf("https://www.wikipedia.org/wiki/Example", "https://wiki.example.org/start"),
            Suggestions.rank("wiki", entries).map { it.url },
        )
        // An address that starts as typed beats a more frecent one that only contains it.
        assertEquals(listOf("https://news.example.com/", "https://blog.org/news-today"), Suggestions.rank("news", entries).map { it.url })
        assertEquals(listOf("https://www.wikipedia.org/wiki/Example"), Suggestions.rank("example wikipedia", entries).map { it.url })
        assertEquals(
            listOf("https://www.wikipedia.org/wiki/Example", "https://news.example.com/", "https://wiki.example.org/start"),
            Suggestions.rank("example", entries).map { it.url },
        )
        assertTrue(Suggestions.rank("  ", entries).isEmpty())
    }

    @Test
    fun `a page both visited and bookmarked is suggested once, as bookmarked`() {
        val merged = Suggestions.rank(
            "exa",
            listOf(PlaceEntry("https://example.com/", "", 300), PlaceEntry("https://example.com/", "Example", 0, bookmarked = true)),
        ).single()
        assertEquals(PlaceEntry("https://example.com/", "Example", 300, bookmarked = true), merged)
    }

    @Test
    fun `top sites take each site once, by frecency`() {
        val picked = TopSites.pick(
            listOf(
                PlaceEntry("https://example.com/a", "A", 100),
                PlaceEntry("https://www.example.com/b", "B", 300),
                PlaceEntry("https://other.org/", "O", 200),
                PlaceEntry("https://never.org/", "N", 0),
            ),
        )
        assertEquals(listOf("https://www.example.com/b", "https://other.org/"), picked.map { it.url })
    }

    @Test
    fun `history shows each page once a day, newest first`() {
        val zone = ZoneOffset.UTC
        val today = LocalDate.of(2027, 1, 15)
        val noon = today.atStartOfDay(zone).toInstant().toEpochMilli() + day / 2
        val items = HistoryDays.group(
            listOf(
                Triple("https://a.com", "A", noon - 3_600_000),
                Triple("https://a.com", "A", noon),
                Triple("https://b.com", "B", noon - day),
                Triple("https://a.com", "A", noon - day - 1000),
            ),
            zone,
        )
        assertEquals(listOf("https://a.com" to noon, "https://b.com" to noon - day, "https://a.com" to noon - day - 1000), items.map { it.url to it.time })
        assertEquals(listOf(today, today.minusDays(1), today.minusDays(1)), items.map { it.day })
        assertEquals(HistoryDays.Label.TODAY, HistoryDays.label(today, today))
        assertEquals(HistoryDays.Label.YESTERDAY, HistoryDays.label(today.minusDays(1), today))
        assertEquals(HistoryDays.Label.DATE, HistoryDays.label(today.minusDays(2), today))
    }

    @Test
    fun `clearing starts an hour ago, at midnight, or at the beginning`() {
        val zone = ZoneId.of("Europe/Berlin")
        val time = java.time.ZonedDateTime.of(2027, 3, 1, 10, 30, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(time - 3_600_000, HistoryDays.clearSince("hour", time, zone))
        assertEquals(java.time.ZonedDateTime.of(2027, 3, 1, 0, 0, 0, 0, zone).toInstant().toEpochMilli(), HistoryDays.clearSince("today", time, zone))
        assertEquals(0L, HistoryDays.clearSince("all", time, zone))
        assertEquals(null, HistoryDays.clearSince("week", time, zone))
    }

    @Test
    fun `a Firefox bookmarks file is read with its folders`() {
        val html = """
            <!DOCTYPE NETSCAPE-Bookmark-file-1>
            <META HTTP-EQUIV="Content-Type" CONTENT="text/html; charset=UTF-8">
            <TITLE>Bookmarks</TITLE>
            <H1>Bookmarks Menu</H1>
            <DL><p>
                <DT><A HREF="https://example.com/?a=1&amp;b=2" ADD_DATE="1700000000" LAST_MODIFIED="1700000001">Tom &amp; Jerry&#39;s</A>
                <DT><A HREF="javascript:alert(1)">Bookmarklet</A>
                <DT><H3 ADD_DATE="1" PERSONAL_TOOLBAR_FOLDER="true">Bookmarks Toolbar</H3>
                <DL><p>
                    <DT><A HREF="http://toolbar.org/" ADD_DATE="1600000000">Toolbar <b>link</b></A>
                    <DT><H3>News</H3>
                    <DL><p>
                        <DT><A href='https://news.org/'>News</a>
                    </DL><p>
                </DL><p>
                <DT><A HREF="https://last.org/"></A>
            </DL>
        """.trimIndent()
        assertEquals(
            listOf(
                BookmarkEntry("https://example.com/?a=1&b=2", "Tom & Jerry's", "", 1_700_000_000_000),
                BookmarkEntry("http://toolbar.org/", "Toolbar link", "Bookmarks Toolbar", 1_600_000_000_000),
                BookmarkEntry("https://news.org/", "News", "Bookmarks Toolbar / News", 0),
                BookmarkEntry("https://last.org/", "https://last.org/", "", 0),
            ),
            NetscapeBookmarks.parse(html),
        )
    }

    @Test
    fun `written bookmarks read back the same`() {
        val bookmarks = listOf(
            BookmarkEntry("https://example.com/?a=1&b=<2>", "A \"quoted\" <title>", "", 1_700_000_000_000),
            BookmarkEntry("https://news.org/", "News", "Daily / Reading", 1_600_000_000_000),
            BookmarkEntry("https://more.org/", "More ünïcode ✓", "Daily / Reading", 1_650_000_000_000),
        )
        val html = NetscapeBookmarks.write(bookmarks)
        assertTrue(html.startsWith("<!DOCTYPE NETSCAPE-Bookmark-file-1>"))
        assertEquals(bookmarks, NetscapeBookmarks.parse(html))
    }

    @Test
    fun `the next history page starts after the oldest visit read, not the oldest entry shown`() {
        // A page visited often today shows once, at its latest visit; its older visits were read too.
        val visits = listOf(
            HistoryVisit(9, "https://often.com", "", now),
            HistoryVisit(8, "https://often.com", "", now - 1000),
            HistoryVisit(7, "https://often.com", "", now - 2000),
        )
        assertEquals(HistoryCursor(now - 2000, 7), HistoryDays.nextCursor(visits, more = true))
        assertEquals(null, HistoryDays.nextCursor(visits, more = false))
    }

    @Test
    fun `answers to the browser pages are JSON text, which GeckoView can pass on`() {
        val answer = org.json.JSONObject().put("items", org.json.JSONArray().put(org.json.JSONObject().put("url", "https://a.com"))).put("next", org.json.JSONObject.NULL)
        val message = PlacesBridge.message(answer)
        assertTrue(message is String)
        assertEquals("https://a.com", org.json.JSONObject(message as String).getJSONArray("items").getJSONObject(0).getString("url"))
    }
}
