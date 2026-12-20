package dev.rajab.linkdesk.browser

import androidx.annotation.StringRes
import dev.rajab.linkdesk.R

/** One line of what an extension asks for, as Firefox words it when installing. */
sealed interface PermissionLine {
    data object AllSites : PermissionLine

    data class Site(val host: String) : PermissionLine

    /** Every site in [domain] ("*.example.com"). */
    data class Domain(val domain: String) : PermissionLine

    /** Sites beyond those listed. */
    data class OtherSites(val count: Int) : PermissionLine

    data class Api(@StringRes val message: Int) : PermissionLine

    /** A permission without a known wording, shown by name. */
    data class Other(val permission: String) : PermissionLine

    /** What the developer says the extension collects; empty if nothing. */
    data class DataCollection(val kinds: List<String>) : PermissionLine
}

/** Turns an extension's permissions into lines for its install, update or permission dialog. */
object ExtensionPermissions {
    /** More sites than this are summed up as "other sites". */
    const val MAX_SITES = 5

    private val MESSAGES: Map<String, Int> = mapOf(
        "bookmarks" to R.string.ext_perm_bookmarks,
        "browserSettings" to R.string.ext_perm_browser_settings,
        "browsingData" to R.string.ext_perm_browsing_data,
        "clipboardRead" to R.string.ext_perm_clipboard_read,
        "clipboardWrite" to R.string.ext_perm_clipboard_write,
        "declarativeNetRequest" to R.string.ext_perm_block_content,
        "declarativeNetRequestFeedback" to R.string.ext_perm_history,
        "devtools" to R.string.ext_perm_devtools,
        "downloads" to R.string.ext_perm_downloads,
        "downloads.open" to R.string.ext_perm_downloads_open,
        "find" to R.string.ext_perm_find,
        "geolocation" to R.string.ext_perm_geolocation,
        "history" to R.string.ext_perm_history,
        "topSites" to R.string.ext_perm_history,
        "management" to R.string.ext_perm_management,
        "nativeMessaging" to R.string.ext_perm_native_messaging,
        "notifications" to R.string.ext_perm_notifications,
        "pkcs11" to R.string.ext_perm_pkcs11,
        "privacy" to R.string.ext_perm_privacy,
        "proxy" to R.string.ext_perm_proxy,
        "sessions" to R.string.ext_perm_sessions,
        "tabs" to R.string.ext_perm_tabs,
        "tabHide" to R.string.ext_perm_tab_hide,
        "webNavigation" to R.string.ext_perm_web_navigation,
    )

    // Permissions Firefox does not mention when installing.
    private val SILENT = setOf(
        "activeTab", "alarms", "captivePortal", "contextMenus", "contextualIdentities", "cookies",
        "declarativeNetRequestWithHostAccess", "dns", "identity", "idle", "menus", "menus.overrideContext",
        "offscreen", "publicSuffix", "scripting", "search", "storage", "theme", "unlimitedStorage",
        "webRequest", "webRequestAuthProvider", "webRequestBlocking", "webRequestFilterResponse",
        "webRequestFilterResponse.serviceWorkerScript",
    )

    private val ALL_SITES = setOf("<all_urls>", "*://*/*", "http://*/*", "https://*/*")
    private val ORIGIN = Regex("^(\\*|https?|wss?|ftp)://([^/]*)(/.*)?$")

    /**
     * The lines for [permissions], host [origins] and [dataCollection] permissions: all sites, or
     * each site and domain (up to [MAX_SITES]), then the other permissions, each wording once,
     * then what data the developer says is collected.
     */
    fun describe(permissions: List<String>, origins: List<String>, dataCollection: List<String> = emptyList()): List<PermissionLine> {
        val lines = mutableListOf<PermissionLine>()
        val patterns = origins + permissions.filter { it in ALL_SITES || ORIGIN.matches(it) }
        if (patterns.any { it in ALL_SITES || ORIGIN.find(it)?.groupValues?.get(2) == "*" }) {
            lines += PermissionLine.AllSites
        } else {
            val sites = patterns.mapNotNull(::site).distinct()
            val shown = if (sites.size > MAX_SITES) sites.take(MAX_SITES - 1) else sites
            lines += shown
            if (sites.size > shown.size) lines += PermissionLine.OtherSites(sites.size - shown.size)
        }
        val apis = permissions.filterNot { it in ALL_SITES || ORIGIN.matches(it) || it in SILENT }
        lines += apis.mapNotNull { MESSAGES[it] }.distinct().map(PermissionLine::Api)
        lines += apis.filter { it !in MESSAGES }.distinct().map(PermissionLine::Other)
        val collected = dataCollection.filter { it.isNotBlank() }
        if (collected.isNotEmpty()) lines += PermissionLine.DataCollection(collected.filter { it != "none" }.map(::readable))
        return lines
    }

    private fun site(pattern: String): PermissionLine? {
        val host = ORIGIN.find(pattern)?.groupValues?.get(2)?.substringBefore(':')?.takeIf { it.isNotBlank() } ?: return null
        return if (host.startsWith("*.")) PermissionLine.Domain(host.removePrefix("*.")) else PermissionLine.Site(host)
    }

    /** "browsingActivity" as "browsing activity". */
    fun readable(kind: String): String =
        kind.replace(Regex("([a-z])([A-Z])"), "$1 $2").replace("And", "and").lowercase()
}
