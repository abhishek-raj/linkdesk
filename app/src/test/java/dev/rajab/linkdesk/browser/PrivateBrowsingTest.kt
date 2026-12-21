package dev.rajab.linkdesk.browser

import dev.rajab.linkdesk.browser.PrivateBrowsing.Kept
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateBrowsingTest {
    @Test
    fun `a normal window keeps everything`() {
        for (kept in Kept.entries) assertTrue(kept.name, PrivateBrowsing.keeps(kept, private = false))
    }

    @Test
    fun `a private window keeps only bookmarks and downloaded files`() {
        assertEquals(
            setOf(Kept.BOOKMARKS, Kept.DOWNLOADS),
            Kept.entries.filter { PrivateBrowsing.keeps(it, private = true) }.toSet(),
        )
        assertFalse(PrivateBrowsing.keeps(Kept.SESSION, private = true))
        assertFalse(PrivateBrowsing.keeps(Kept.VISITS, private = true))
        assertFalse(PrivateBrowsing.keeps(Kept.ZOOM, private = true))
    }

    private fun window(url: String) = SavedWindow(listOf(SavedTab(url)))

    @Test
    fun `private windows are left out of the saved browser`() {
        val a = window("https://a.example/")
        val b = window("https://b.example/")
        val saved = SavedBrowser.of(listOf(a, null, b), focused = 2)
        assertEquals(listOf(a, b), saved.windows)
        assertEquals(1, saved.activeWindow)
        // Read back, no trace of the private window.
        assertEquals(saved, SavedBrowser.fromJson(saved.toJson()))
    }

    @Test
    fun `a focused private window hands the focus to the next normal one`() {
        val a = window("https://a.example/")
        val b = window("https://b.example/")
        assertEquals(1, SavedBrowser.of(listOf(a, null, b), focused = 1).activeWindow)
        // Private at the end: the last normal window.
        assertEquals(1, SavedBrowser.of(listOf(a, b, null), focused = 2).activeWindow)
        assertEquals(0, SavedBrowser.of(listOf(null, a), focused = 0).activeWindow)
    }

    @Test
    fun `only private windows save none, so the next start opens a new tab`() {
        val saved = SavedBrowser.of(listOf(null, null), focused = 1)
        assertTrue(saved.windows.isEmpty())
        assertNull(SavedBrowser.fromJson(saved.toJson()))
    }

    @Test
    fun `a private window's downloads show only in private windows`() {
        val normal = Download(1, "a.pdf")
        val private = Download(2, "secret.pdf", private = true)
        assertEquals(listOf(normal), BrowserDownloads.visibleTo(listOf(private, normal), private = false))
        assertEquals(listOf(private, normal), BrowserDownloads.visibleTo(listOf(private, normal), private = true))
    }
}
