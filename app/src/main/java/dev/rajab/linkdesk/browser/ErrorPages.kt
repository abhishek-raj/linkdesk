package dev.rajab.linkdesk.browser

import android.net.Uri
import org.mozilla.geckoview.WebRequestError

/**
 * The page GeckoView shows when a page fails to load. GeckoView has no error pages of its own:
 * without one the browser just stays blank. The page is app/src/main/assets/linkdesk/error.html,
 * which GeckoView serves from the app's assets; it offers to continue to a site that HTTPS-only
 * mode refused, and never to bypass certificate errors or blocked sites.
 */
internal object ErrorPages {
    private const val PAGE = "resource://android/assets/linkdesk/error.html"

    fun uriFor(failedUri: String, kind: String): String = "$PAGE?kind=$kind&url=${Uri.encode(failedUri)}"

    /**
     * The page's name for the kind of error, which picks its text and buttons. Only Gecko's own
     * HTTPS-only error offers to continue over HTTP: Gecko reports it exactly when HTTPS-only
     * mode's upgrade caused the failure.
     */
    fun kind(code: Int, category: Int): String = when {
        code == WebRequestError.ERROR_HTTPS_ONLY -> "https_only"
        code == WebRequestError.ERROR_UNKNOWN_HOST -> "not_found"
        code == WebRequestError.ERROR_OFFLINE -> "offline"
        category == WebRequestError.ERROR_CATEGORY_SAFEBROWSING -> "blocked"
        category == WebRequestError.ERROR_CATEGORY_NETWORK || category == WebRequestError.ERROR_CATEGORY_PROXY -> "connection"
        category == WebRequestError.ERROR_CATEGORY_SECURITY -> "security"
        else -> "unknown"
    }
}
