package dev.rajab.linkdesk.browser

import dev.rajab.linkdesk.browser.LinkStatus.Kind
import dev.rajab.linkdesk.browser.LinkStatus.Part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkStatusTest {
    private fun domainOf(url: String) = LinkStatus.parts(url).single { it.kind == Kind.DOMAIN }.text

    private fun text(parts: List<Part>) = parts.joinToString("") { it.text }

    private val byLength: (String, Boolean) -> Float = { s, _ -> s.length.toFloat() }

    @Test
    fun `the registrable host is the part a look-alike cannot fake`() {
        val parts = LinkStatus.parts("https://login.example.com.evil.net/signin?x=1")
        assertEquals(
            listOf(
                Part("https://", Kind.SCHEME),
                Part("login.example.com.", Kind.SUBDOMAIN),
                Part("evil.net", Kind.DOMAIN),
                Part("/signin?x=1", Kind.PATH),
            ),
            parts,
        )
        // A user name before @ is not the host.
        val userinfo = LinkStatus.parts("https://www.paypal.com@evil.net:8443/")
        assertEquals("www.paypal.com@", userinfo.single { it.kind == Kind.USERINFO }.text)
        assertEquals("evil.net", userinfo.single { it.kind == Kind.DOMAIN }.text)
        assertEquals(":8443", userinfo.single { it.kind == Kind.PORT }.text)
    }

    @Test
    fun `shared suffixes, addresses and short hosts`() {
        assertEquals("bbc.co.uk", domainOf("https://www.bbc.co.uk/news"))
        assertEquals("shop.com.au", domainOf("http://a.b.shop.com.au"))
        assertEquals("someone.github.io", domainOf("https://someone.github.io/project/"))
        assertEquals("example.com", domainOf("https://EXAMPLE.com"))
        assertEquals("localhost", domainOf("http://localhost:8080/"))
        assertEquals("192.168.1.10", domainOf("http://192.168.1.10/admin"))
        assertEquals("[::1]", domainOf("http://[::1]:3000/x"))
        assertEquals(":3000", LinkStatus.parts("http://[::1]:3000/x").single { it.kind == Kind.PORT }.text)
    }

    @Test
    fun `international hosts show in their xn-- form`() {
        // Cyrillic letters that look like "apple".
        assertEquals("xn--80ak6aa92e.com", domainOf("https://аррӏе.com/"))
        assertEquals("xn--80ak6aa92e.com", domainOf("https://xn--80ak6aa92e.com/"))
        assertEquals("www.xn--mnchen-3ya.de", LinkStatus.displayHost("www.München.de"))
    }

    @Test
    fun `other addresses show as they are, data shortened`() {
        assertEquals(listOf(Part("mailto:someone@example.com", Kind.OTHER)), LinkStatus.parts("mailto:someone@example.com"))
        assertEquals(listOf(Part("javascript:void(0)", Kind.OTHER)), LinkStatus.parts("javascript:void(0)"))
        assertEquals(listOf(Part("file:///sdcard/a.html", Kind.OTHER)), LinkStatus.parts("file:///sdcard/a.html"))
        val data = "data:text/html;base64," + "A".repeat(500)
        val shown = LinkStatus.parts(data).single().text
        assertEquals(LinkStatus.DATA_MAX + 1, shown.length)
        assertTrue(shown.startsWith("data:text/html;base64,") && shown.endsWith(LinkStatus.ELLIPSIS))
    }

    @Test
    fun `characters that hide or reverse text are shown as replacements`() {
        assertEquals("javascript:\uFFFDgpj.exe", LinkStatus.parts("javascript:\u202Egpj.exe").single().text)
    }

    @Test
    fun `long addresses lose the middle of the path first, keeping the host and the end`() {
        val parts = LinkStatus.parts("https://www.example.com/a/very/long/path/that/goes/on/and/on/page.html")
        val fitted = LinkStatus.fit(parts, 50f, byLength)
        assertEquals("https://www.example.com/a/very/…n/and/on/page.html", text(fitted))
        assertTrue(text(fitted).length <= 50)
        assertEquals("example.com", fitted.single { it.kind == Kind.DOMAIN }.text)
        // Short enough: unchanged.
        assertEquals(parts, LinkStatus.fit(parts, 1000f, byLength))
    }

    @Test
    fun `then the start of the subdomains goes, never the registrable host`() {
        val parts = LinkStatus.parts("https://secure.login.paypal.com.account-verify.evil.net/x/y/z/path/index.php")
        val fitted = LinkStatus.fit(parts, 40f, byLength)
        assertEquals("https://…nt-verify.evil.net/x/y…ndex.php", text(fitted))
        assertEquals("evil.net", fitted.single { it.kind == Kind.DOMAIN }.text)
        // Very narrow: the domain and scheme stay whole even if it does not fit.
        val tiny = LinkStatus.fit(parts, 10f, byLength)
        assertEquals("https://…evil.net…", text(tiny))
    }

    @Test
    fun `other addresses lose their middle`() {
        val fitted = LinkStatus.fit(listOf(Part("javascript:" + "x".repeat(100), Kind.OTHER)), 21f, byLength)
        assertEquals("javascript…xxxxxxxxxx", text(fitted))
    }
}
