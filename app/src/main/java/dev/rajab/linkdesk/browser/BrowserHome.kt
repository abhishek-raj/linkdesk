package dev.rajab.linkdesk.browser

/**
 * The browser's own pages: the home page (new tabs), bookmarks and history, in the built-in
 * extension's pages folder (app/src/main/assets/linkdesk/extension/pages), where they can ask
 * the app for bookmarks and history. Until the extension is ready, e.g. on the very first start,
 * the home page is a plain one in the app's assets ([FALLBACK_URI]).
 */
internal object BrowserHome {
    const val FALLBACK_URI = "resource://android/assets/linkdesk/home.html"

    /** The extension's pages folder, e.g. "moz-extension://<id>/pages/", once it is installed. */
    var pagesBase: String? = null

    val URI: String get() = page(HOME) ?: FALLBACK_URI

    const val HOME = "home"
    const val BOOKMARKS = "bookmarks"
    const val HISTORY = "history"

    /** The address of the browser's page [name], once the extension is ready. */
    fun page(name: String): String? = pagesBase?.let { "$it$name.html" }

    /** Whether [url] is one of the browser's own pages. */
    fun isOwnPage(url: String): Boolean {
        val base = pagesBase
        return url == FALLBACK_URI || (base != null && url.startsWith(base))
    }

    /** What the address bar shows for [url]: nothing for the browser's own pages, whose addresses mean nothing to users. */
    fun displayed(url: String): String = if (isOwnPage(url)) "" else url
}
