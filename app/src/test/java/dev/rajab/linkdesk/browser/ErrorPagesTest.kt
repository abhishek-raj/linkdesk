package dev.rajab.linkdesk.browser

import org.junit.Assert.assertEquals
import org.junit.Test
import org.mozilla.geckoview.WebRequestError

class ErrorPagesTest {
    @Test
    fun onlyGeckosHttpsOnlyErrorOffersHttp() {
        val httpsOnly = ErrorPages.kind(WebRequestError.ERROR_HTTPS_ONLY, WebRequestError.ERROR_CATEGORY_NETWORK)
        assertEquals("https_only", httpsOnly)
    }

    @Test
    fun certificateErrorsAndBlockedSitesOfferNoWayPast() {
        val badCertificate =
            ErrorPages.kind(WebRequestError.ERROR_SECURITY_BAD_CERT, WebRequestError.ERROR_CATEGORY_SECURITY)
        val malware = ErrorPages.kind(
            WebRequestError.ERROR_SAFEBROWSING_MALWARE_URI,
            WebRequestError.ERROR_CATEGORY_SAFEBROWSING,
        )
        assertEquals("security", badCertificate)
        assertEquals("blocked", malware)
    }
}
