package dev.rajab.linkdesk.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SavedBrowserTest {
    @Test
    fun `windows and tabs survive a round trip`() {
        val saved = SavedBrowser(
            windows = listOf(
                SavedWindow(listOf(SavedTab("https://a.example/", "A", state = """{"history":[1]}"""), SavedTab("https://b.example/")), selected = 1),
                SavedWindow(listOf(SavedTab("resource://android/assets/linkdesk/home.html", "Home"))),
            ),
            activeWindow = 1,
        )

        assertEquals(saved, SavedBrowser.fromJson(saved.toJson()))
    }

    @Test
    fun `empty windows are dropped and indexes kept in range`() {
        val json = """{"version":1,"activeWindow":5,"windows":[{"selected":0,"tabs":[]},{"selected":9,"tabs":[{"url":"u"}]}]}"""

        assertEquals(SavedBrowser(listOf(SavedWindow(listOf(SavedTab("u")), selected = 0)), activeWindow = 0), SavedBrowser.fromJson(json))
    }

    @Test
    fun `damaged, unknown or empty saves restore nothing`() {
        assertNull(SavedBrowser.fromJson("{not json"))
        assertNull(SavedBrowser.fromJson("""{"version":2,"windows":[]}"""))
        assertNull(SavedBrowser.fromJson("""{"version":1,"windows":[]}"""))
    }
}
