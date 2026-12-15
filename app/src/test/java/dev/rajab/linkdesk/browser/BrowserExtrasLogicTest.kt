package dev.rajab.linkdesk.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserExtrasLogicTest {
    private val extensions = mapOf("application/pdf" to "pdf", "image/png" to "png")

    private fun name(url: String, disposition: String? = null, type: String? = null) =
        DownloadNames.fileName(url, disposition, type) { extensions[it] }

    @Test
    fun `the server's suggested name wins, with filename-star over filename`() {
        assertEquals("report.pdf", name("https://a.example/get?id=1", "attachment; filename=\"report.pdf\""))
        assertEquals("naïve.txt", name("https://a.example/x", "attachment; filename=\"naive.txt\"; filename*=UTF-8''na%C3%AFve.txt"))
        assertEquals("plain name.zip", name("https://a.example/x", "attachment; filename=plain name.zip"))
    }

    @Test
    fun `otherwise the last path segment, decoded, with an extension from the content type`() {
        assertEquals("my file.pdf", name("https://a.example/docs/my%20file.pdf?x=1#top"))
        assertEquals("image.png", name("https://a.example/image", type = "image/png; charset=binary"))
        assertEquals("download.pdf", name("https://a.example/", type = "application/pdf"))
        assertEquals("download", name("https://a.example"))
    }

    @Test
    fun `names cannot escape the downloads folder or hide`() {
        assertEquals("passwd", name("https://a.example/x", "attachment; filename=\"../../etc/passwd\""))
        assertEquals("evil_name.txt", name("https://a.example/x", "attachment; filename=\".evil:name.txt\""))
    }

    @Test
    fun `zoom steps through Firefox's levels and stops at the ends`() {
        assertEquals(1.1f, ZoomLevels.step(1f, 1), 0f)
        assertEquals(0.9f, ZoomLevels.step(1f, -1), 0f)
        assertEquals(3f, ZoomLevels.step(3f, 1), 0f)
        assertEquals(0.3f, ZoomLevels.step(0.3f, -1), 0f)
        assertEquals(1.1f, ZoomLevels.step(1.05f, 1), 0f)
    }
}
