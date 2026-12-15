package dev.rajab.linkdesk.browser

import java.net.URLEncoder

/** Turns what the user typed into something to load: a URL as given, a bare host, or a search. */
object UrlInput {
    // "host:port" also looks like "scheme:", so only these count as already being a URL.
    private val SCHEME = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*://|about:|data:|view-source:|moz-extension:)")
    private const val SEARCH_URL = "https://duckduckgo.com/?q="

    fun toUri(text: String): String? {
        val input = text.trim()
        if (input.isEmpty()) return null
        if (SCHEME.containsMatchIn(input) && !input.contains(' ')) return input
        val looksLikeHost = !input.contains(' ') && (input.contains('.') || input.startsWith("localhost"))
        return if (looksLikeHost) "https://$input" else searchUri(input)
    }

    /** A web search for [text], whatever it looks like. */
    fun searchUri(text: String): String = SEARCH_URL + URLEncoder.encode(text.trim(), "UTF-8")
}
