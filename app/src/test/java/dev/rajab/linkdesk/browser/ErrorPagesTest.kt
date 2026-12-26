package dev.rajab.linkdesk.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mozilla.geckoview.WebRequestError

class ErrorPagesTest {
    @Test
    fun onlyGeckosHttpsOnlyErrorOffersHttp() {
        val httpsOnly = ErrorPages.kind(WebRequestError.ERROR_HTTPS_ONLY, WebRequestError.ERROR_CATEGORY_NETWORK)
        assertEquals("https_only", httpsOnly)
    }

    @Test
    fun onlyOverridableCertificateErrorsOfferToAcceptTheRisk() {
        val badCertificate =
            ErrorPages.kind(WebRequestError.ERROR_SECURITY_BAD_CERT, WebRequestError.ERROR_CATEGORY_SECURITY)
        // Gecko reports a bad certificate on an HSTS or pinned site with a network-category code.
        val hsts = ErrorPages.kind(WebRequestError.ERROR_BAD_HSTS_CERT, WebRequestError.ERROR_CATEGORY_NETWORK)
        val tls = ErrorPages.kind(WebRequestError.ERROR_SECURITY_SSL, WebRequestError.ERROR_CATEGORY_SECURITY)
        val malware = ErrorPages.kind(
            WebRequestError.ERROR_SAFEBROWSING_MALWARE_URI,
            WebRequestError.ERROR_CATEGORY_SAFEBROWSING,
        )
        assertEquals(ErrorPages.CERT, badCertificate)
        assertEquals(ErrorPages.CERT_STRICT, hsts)
        assertEquals("security", tls)
        assertEquals("blocked", malware)
    }

    @Test
    fun onlyPrivateCertificateErrorsAskForATemporaryException() {
        assertTrue(ErrorPages.uriFor("https://a.test/", ErrorPages.CERT, private = true).endsWith("&private=1"))
        assertFalse(ErrorPages.uriFor("https://a.test/", ErrorPages.CERT, private = false).contains("private"))
        assertFalse(ErrorPages.uriFor("https://a.test/", ErrorPages.CERT_STRICT, private = true).contains("private"))
    }
}
