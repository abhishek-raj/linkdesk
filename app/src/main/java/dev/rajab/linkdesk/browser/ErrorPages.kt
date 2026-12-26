package dev.rajab.linkdesk.browser

import android.net.Uri
import org.mozilla.geckoview.WebRequestError

/**
 * The page GeckoView shows when a page fails to load. GeckoView has no error pages of its own:
 * without one the browser just stays blank. The page is app/src/main/assets/linkdesk/error.html,
 * which GeckoView serves from the app's assets. It offers to continue to a site that HTTPS-only
 * mode refused, and, as Firefox does, to accept the risk of a certificate error that Gecko lets
 * the user override. It never bypasses a certificate error on a site that requires a secure
 * connection (HSTS or pinning), other security errors, or blocked sites.
 *
 * GeckoView gives onLoadError no certificate (WebRequestError.certificate is always null there),
 * so the page asks Gecko itself for the certificate's details and the exact NSS error, through
 * document.getFailedCertSecurityInfo(), which Gecko offers to error pages. That keeps the details
 * out of the address too: only the kind of error and whether the window is private are passed.
 */
internal object ErrorPages {
    private const val PAGE = "resource://android/assets/linkdesk/error.html"

    /** A certificate error the user may accept the risk of, as in Firefox. */
    const val CERT = "cert"

    /** A certificate error on a site that requires a secure connection (HSTS or pinning): no way past. */
    const val CERT_STRICT = "cert_strict"

    /**
     * The error page for [failedUri]. A certificate exception accepted in a [private] window is
     * temporary: Gecko keeps it in memory and drops it with the last private tab.
     */
    fun uriFor(failedUri: String, kind: String, private: Boolean = false): String =
        "$PAGE?kind=$kind&url=${Uri.encode(failedUri)}" + if (private && kind == CERT) "&private=1" else ""

    /**
     * The page's name for the kind of error, which picks its text and buttons. Only Gecko's own
     * HTTPS-only error offers to continue over HTTP: Gecko reports it exactly when HTTPS-only
     * mode's upgrade caused the failure.
     *
     * Gecko reports a certificate error it allows to be overridden as ERROR_SECURITY_BAD_CERT (its
     * NSS error class "bad certificate"); one on an HSTS or pinned site as ERROR_BAD_HSTS_CERT,
     * whose category is network; and every other TLS failure (protocol, cipher, revoked
     * certificate) as ERROR_SECURITY_SSL.
     */
    fun kind(code: Int, category: Int): String = when {
        code == WebRequestError.ERROR_HTTPS_ONLY -> "https_only"
        code == WebRequestError.ERROR_BAD_HSTS_CERT -> CERT_STRICT
        code == WebRequestError.ERROR_SECURITY_BAD_CERT -> CERT
        code == WebRequestError.ERROR_UNKNOWN_HOST -> "not_found"
        code == WebRequestError.ERROR_OFFLINE -> "offline"
        category == WebRequestError.ERROR_CATEGORY_SAFEBROWSING -> "blocked"
        category == WebRequestError.ERROR_CATEGORY_NETWORK || category == WebRequestError.ERROR_CATEGORY_PROXY -> "connection"
        category == WebRequestError.ERROR_CATEGORY_SECURITY -> "security"
        else -> "unknown"
    }
}
