package dev.rajab.linkdesk.browser

import dev.rajab.linkdesk.browser.LinkReports.Source.FOCUS
import dev.rajab.linkdesk.browser.LinkReports.Source.POINTER
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkReportsTest {
    private val reports = LinkReports()
    private val now = 1_800_000_000_000L

    @Test
    fun `a focus report never replaces what the pointer is on`() {
        reports.report(POINTER, "https://evil.example/", now, now)
        // A frame's script focusing another link, later.
        reports.report(FOCUS, "https://bank.example/", now + 50, now + 50)
        assertEquals("https://evil.example/", reports.links.shown(pointerInPage = true))
        // Off the page, the focused link shows.
        assertEquals("https://bank.example/", reports.links.shown(pointerInPage = false))
        // Pointer on no link: still nothing from focus while the pointer is on the page.
        reports.report(POINTER, null, now + 100, now + 100)
        assertNull(reports.links.shown(pointerInPage = true))
    }

    @Test
    fun `an older report changes nothing`() {
        assertTrue(reports.report(POINTER, "https://a.example/", now, now))
        assertFalse(reports.report(POINTER, "https://b.example/", now - 20, now))
        assertEquals("https://a.example/", reports.links.pointer)
        // Each source has its own order.
        assertTrue(reports.report(FOCUS, "https://c.example/", now - 20, now))
    }

    @Test
    fun `reports from before a clearing are ignored, later ones count`() {
        reports.report(POINTER, "https://a.example/", now, now)
        reports.report(FOCUS, "https://f.example/", now, now)
        reports.clear(POINTER, now + 100)
        assertEquals(LinkReports.Links(null, "https://f.example/"), reports.links)
        assertFalse(reports.report(POINTER, "https://late.example/", now + 50, now + 120))
        assertTrue(reports.report(POINTER, "https://new.example/", now + 150, now + 150))
        reports.clear(null, now + 200)
        assertEquals(LinkReports.Links(), reports.links)
    }

    @Test
    fun `future times count as now, and a clock set far back still reports`() {
        reports.report(POINTER, "https://a.example/", now + 60_000, now)
        assertTrue(reports.report(POINTER, "https://b.example/", now, now))
        assertTrue(reports.report(POINTER, "https://c.example/", now - 3_600_000, now - 3_600_000))
        assertEquals("https://c.example/", reports.links.pointer)
    }
}
