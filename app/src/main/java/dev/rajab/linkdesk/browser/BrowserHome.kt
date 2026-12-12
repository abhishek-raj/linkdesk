package dev.rajab.linkdesk.browser

/** The browser's home page, app/src/main/assets/linkdesk/home.html, which GeckoView serves from the app's assets. */
internal object BrowserHome {
    const val URI = "resource://android/assets/linkdesk/home.html"

    /** What the address bar shows for [url]: nothing for the home page, whose address means nothing to users. */
    fun displayed(url: String): String = if (url == URI) "" else url
}
