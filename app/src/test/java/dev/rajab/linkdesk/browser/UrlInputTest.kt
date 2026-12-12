package dev.rajab.linkdesk.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UrlInputTest {
    @Test
    fun `keeps full URLs as typed`() {
        assertEquals("https://example.com/a?b=1", UrlInput.toUri("  https://example.com/a?b=1 "))
        assertEquals("about:config", UrlInput.toUri("about:config"))
    }

    @Test
    fun `adds https to bare hosts`() {
        assertEquals("https://github.com", UrlInput.toUri("github.com"))
        assertEquals("https://localhost:8080", UrlInput.toUri("localhost:8080"))
    }

    @Test
    fun `searches anything else`() {
        assertEquals("https://duckduckgo.com/?q=linkdesk+displaylink", UrlInput.toUri("linkdesk displaylink"))
        assertNull(UrlInput.toUri("   "))
    }
}
