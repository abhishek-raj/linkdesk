package dev.rajab.linkdesk.browser

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PointerIcon
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse
import org.json.JSONObject
import java.io.Closeable

data class PageState(
    val url: String = "",
    val title: String = "",
    val loading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val crashed: Boolean = false,
    /** The page shows an element fullscreen, e.g. a video. */
    val fullScreen: Boolean = false,
    /** Loading progress, 0 to 100, while [loading]. */
    val progress: Int = 0,
    /** The last load error, as Gecko's code and category, for diagnostics. */
    val lastError: String? = null,
    /** Page zoom, 1 = 100%. */
    val zoom: Float = 1f,
)

/** What an extension set its toolbar ([browser]) and address-bar ([page]) buttons to for one tab only. */
data class TabActions(val browser: WebExtension.Action? = null, val page: WebExtension.Action? = null)

/**
 * One tab: a web page in desktop mode, with a desktop user agent and a page width taken from the
 * window rather than a phone's. [BrowserWindow] shows the selected tab of its window.
 *
 * A tab opens its page only when first shown, so restored tabs cost nothing until then. If the
 * page's process crashes or Android kills it, the tab reopens from its last saved state the next
 * time it is shown or reloaded.
 *
 * Threading: main thread, as GeckoView requires.
 */
class BrowserSession(
    private val runtime: GeckoRuntime,
    private val host: Host,
    restored: SavedTab? = null,
    /** Opened by GeckoView itself, as the new window a page asked for: do not open it here. */
    openedByGecko: Boolean = false,
) : Closeable {
    interface Host {
        /** Whether the tab is in a private window: it saves nothing, see [PrivateBrowsing]. */
        val isPrivate: Boolean

        /** The page asked for a new window; returns the new tab, which GeckoView opens and loads. */
        fun onNewTab(opener: BrowserSession): BrowserSession

        /** Something worth saving changed: the address, title or Gecko's session state. */
        fun onChanged(tab: BrowserSession)

        /** A middle-click or Ctrl+click on a link asked for [url] in a new tab. */
        fun onOpenInNewTab(opener: BrowserSession, url: String, foreground: Boolean)

        /** The page was right-clicked on [element] (a link, image or media). */
        fun onContextMenu(tab: BrowserSession, element: GeckoSession.ContentDelegate.ContextElement)

        /** The page was right-clicked elsewhere, with [selection] selected, in a text field if [editable]. */
        fun onPageMenu(tab: BrowserSession, selection: String, editable: Boolean)

        /** Gecko could not show a response (an attachment or other file): save it. */
        fun onDownload(response: WebResponse)

        /** The zoom level remembered for [site] (a host), 1 if none. */
        fun zoomFor(site: String): Float

        fun setZoom(site: String, zoom: Float)

        /** Text was copied or cut in this tab's page. */
        fun onCopied(text: String)

        /** The bookmarks and history, shared by every window. */
        val places: Places

        /** A request from one of the browser's own pages (home, bookmarks, history), in a private window if [private]. */
        fun onPlacesRequest(request: JSONObject, private: Boolean): GeckoResult<Any>

        /** The page in [tab] changed the pointer's shape. */
        fun onPointerIconChange(tab: BrowserSession)

        /** [tab]'s page process crashed or Android ended it; the tab is closed until reopened. */
        fun onProcessGone(tab: BrowserSession)

        /** [tab] is about to reopen after its process went: a page view showing it must let go of it first. */
        fun onReopening(tab: BrowserSession)

        /** [tab] reopened after its process went. */
        fun onReopened(tab: BrowserSession)

        /** A page in [tab] it opened itself asked to close it (window.close()). */
        fun onCloseRequest(tab: BrowserSession)
    }

    /**
     * The cursor this tab's page last asked for, or null for the arrow. Tabs share a window's
     * view, and Gecko only reports changes, so the view gets it back when the tab is shown.
     */
    var pointerIcon: PointerIcon? = null
        private set

    private val _page = MutableStateFlow(PageState(url = restored?.url.orEmpty(), title = restored?.title.orEmpty()))
    val page: StateFlow<PageState> = _page.asStateFlow()

    // Whether opening the page should restore it: from its saved state, or else its address.
    private var restorePending = restored != null
    private var pendingUrl: String? = restored?.url

    // The last saved state known, kept until Gecko reports a newer one; Gecko's own takes over then.
    private var savedState: String? = restored?.state

    // GeckoView opens a new window's tab itself, once it has it; opening it here would fail.
    private var awaitingGecko = openedByGecko
    private val openedByPage = openedByGecko

    // Gecko's latest saved state: history, scroll position and form data.
    private var sessionState: GeckoSession.SessionState? = null

    /** Whether this is a private tab, whose cookies, cache and site data Gecko keeps in memory only. */
    val isPrivate: Boolean = host.isPrivate

    val session = GeckoSession(
        GeckoSessionSettings.Builder()
            .usePrivateMode(isPrivate)
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
            // Has no effect while DesktopProfile turns meta viewports off: pages are as wide as the window.
            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_DESKTOP)
            .build(),
    )

    init {
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            // Like desktop Firefox, a script may close only a window a script opened, e.g. a
            // sign-in or payment popup that is done.
            override fun onCloseRequest(session: GeckoSession) {
                if (openedByPage) host.onCloseRequest(this@BrowserSession)
            }

            override fun onTitleChange(session: GeckoSession, title: String?) {
                _page.update { it.copy(title = title.orEmpty()) }
                if (PrivateBrowsing.keeps(PrivateBrowsing.Kept.TITLES, isPrivate)) {
                    page.value.url.takeIf(VisitFilter::isWeb)?.let { host.places.setTitle(it, title.orEmpty()) }
                }
                host.onChanged(this@BrowserSession)
            }

            override fun onCrash(session: GeckoSession) = onProcessGone()

            // Android ended the process, e.g. to free memory.
            override fun onKill(session: GeckoSession) = onProcessGone()

            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) =
                _page.update { it.copy(fullScreen = fullScreen) }

            override fun onContextMenu(session: GeckoSession, screenX: Int, screenY: Int, element: GeckoSession.ContentDelegate.ContextElement) =
                host.onContextMenu(this@BrowserSession, element)

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) = host.onDownload(response)

            // GeckoView's default sets the icon on its view, where the window's views find it.
            override fun onPointerIconChange(session: GeckoSession, icon: PointerIcon) {
                pointerIcon = icon
                super.onPointerIconChange(session, icon)
                host.onPointerIconChange(this@BrowserSession)
            }
        }
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                clearHoverLink()
                _page.update { it.copy(loading = true, progress = 0) }
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) =
                _page.update { it.copy(progress = progress) }

            override fun onPageStop(session: GeckoSession, success: Boolean) = _page.update { it.copy(loading = false) }

            override fun onSessionStateChange(session: GeckoSession, sessionState: GeckoSession.SessionState) {
                this@BrowserSession.sessionState = sessionState
                host.onChanged(this@BrowserSession)
            }
        }
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                // Not cleared here: same-document changes (pushState, #anchors) leave the
                // pointer where it was, and hover.js reports only changes.
                _page.update { it.copy(url = url.orEmpty(), zoom = site(url)?.let(host::zoomFor) ?: 1f) }
                host.onChanged(this@BrowserSession)
                upgradeHome()
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) =
                _page.update { it.copy(canGoBack = canGoBack) }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) =
                _page.update { it.copy(canGoForward = canGoForward) }

            override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String> {
                val kind = ErrorPages.kind(error.code, error.category)
                _page.update { it.copy(lastError = "0x%x category %d -> %s".format(error.code, error.category, kind)) }
                return GeckoResult.fromValue(ErrorPages.uriFor(uri.orEmpty(), kind, isPrivate))
            }

            // Links and scripts that open a new window get a new tab; Gecko's popup blocker
            // still refuses windows the user did not ask for.
            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession> =
                GeckoResult.fromValue(host.onNewTab(this@BrowserSession).session)
        }
        session.historyDelegate = object : GeckoSession.HistoryDelegate {
            override fun onVisited(session: GeckoSession, url: String, lastVisitedURL: String?, flags: Int): GeckoResult<Boolean> {
                // Private tabs record nothing; their links still show visited from the history.
                val record = PrivateBrowsing.keeps(PrivateBrowsing.Kept.VISITS, isPrivate) && VisitFilter.shouldRecord(url, flags)
                if (record) host.places.recordVisit(url)
                return GeckoResult.fromValue(record)
            }

            // For :visited link colours.
            override fun getVisited(session: GeckoSession, urls: Array<String>): GeckoResult<BooleanArray> {
                val result = GeckoResult<BooleanArray>()
                host.places.visited(urls.toList()) { result.complete(it) }
                return result
            }
        }
        // Text fields are typed into with the external keyboard; never raise the phone's keyboard.
        session.textInput.setDelegate(object : GeckoSession.TextInputDelegate {})
    }

    val isOpen: Boolean get() = session.isOpen

    private val _extensionActions = MutableStateFlow<Map<String, TabActions>>(emptyMap())

    /** Extensions' buttons as set for this tab (e.g. a count of what was blocked), by extension ID. */
    val extensionActions: StateFlow<Map<String, TabActions>> = _extensionActions.asStateFlow()

    /** Follows [extension]'s toolbar buttons for this tab. */
    fun attachExtension(extension: WebExtension) {
        val id = extension.id
        session.webExtensionController.setActionDelegate(
            extension,
            object : WebExtension.ActionDelegate {
                override fun onBrowserAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) =
                    _extensionActions.update { it + (id to (it[id] ?: TabActions()).copy(browser = action)) }

                override fun onPageAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) =
                    _extensionActions.update { it + (id to (it[id] ?: TabActions()).copy(page = action)) }
            },
        )
    }

    /** The plain home page of the first start becomes the full one once that is ready, in place. */
    fun upgradeHome() {
        if (!session.isOpen || page.value.url != BrowserHome.FALLBACK_URI || BrowserHome.pagesBase == null) return
        session.load(GeckoSession.Loader().uri(BrowserHome.URI).flags(GeckoSession.LOAD_FLAGS_REPLACE_HISTORY))
    }

    private fun isOwnPage(sender: WebExtension.MessageSender): Boolean =
        sender.environmentType == WebExtension.MessageSender.ENV_TYPE_EXTENSION && BrowserHome.pagesBase?.let { sender.url.startsWith(it) } == true

    /** [extension] was removed or turned off. */
    fun detachExtension(extension: WebExtension) {
        session.webExtensionController.setActionDelegate(extension, null)
        _extensionActions.update { it - extension.id }
    }

    // What extensions were last told about this tab being the one they act on, while it is open.
    private var activeForExtensions: Boolean? = null

    /**
     * Tells extensions whether this is the tab they act on (the selected tab of the focused
     * window), only when that changes: it is set on every pass over the windows.
     */
    fun setActiveForExtensions(active: Boolean) {
        if (!session.isOpen || activeForExtensions == active) return
        activeForExtensions = active
        runtime.webExtensionController.setTabActive(session, active)
    }

    /** Takes requests from LinkDesk's built-in extension in this tab's pages (see assets/linkdesk/extension). */
    fun attach(extension: WebExtension) {
        session.webExtensionController.setMessageDelegate(
            extension,
            object : WebExtension.MessageDelegate {
                override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
                    val request = message as? JSONObject ?: return null
                    // Only the browser's own pages may read and change bookmarks and history.
                    if (request.optString("type") == "places") {
                        return if (isOwnPage(sender)) host.onPlacesRequest(request, isPrivate) else null
                    }
                    val url = request.optString("url")
                    // Only web addresses: pages must not get other schemes opened this way.
                    val web = url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)
                    when (request.optString("type")) {
                        "openInNewTab" -> if (web) host.onOpenInNewTab(this@BrowserSession, url, request.optBoolean("foreground"))
                        "pageMenu" -> host.onPageMenu(this@BrowserSession, request.optString("selection"), request.optBoolean("editable"))
                        "hoverLink" -> onHoverLink(request)
                    }
                    return null
                }

                // The zoom script in this tab's top page.
                override fun onConnect(port: WebExtension.Port) {
                    zoomPort = port
                    port.setDelegate(
                        object : WebExtension.PortDelegate {
                            override fun onPortMessage(message: Any, port: WebExtension.Port) {
                                val request = message as? JSONObject ?: return
                                when (request.optString("type")) {
                                    // A page shown again from Back/Forward's cache says hello on
                                    // its own port, which becomes the one zoomed.
                                    "hello" -> {
                                        zoomPort = port
                                        sendZoom(port)
                                    }
                                    "zoomStep" -> zoomStep(if (request.optInt("direction") > 0) 1 else -1)
                                }
                            }

                            override fun onDisconnect(port: WebExtension.Port) {
                                if (zoomPort === port) zoomPort = null
                            }
                        },
                    )
                }
            },
            EXTENSION_APP,
        )
        // Every frame's clipboard script; only the focused frame pastes.
        session.webExtensionController.setMessageDelegate(
            extension,
            object : WebExtension.MessageDelegate {
                override fun onConnect(port: WebExtension.Port) {
                    clipboardPorts += port
                    port.setDelegate(
                        object : WebExtension.PortDelegate {
                            override fun onPortMessage(message: Any, port: WebExtension.Port) {
                                val request = message as? JSONObject ?: return
                                if (request.optString("type") == "copied") {
                                    request.optString("text").takeIf { it.isNotEmpty() }?.let(host::onCopied)
                                }
                            }

                            override fun onDisconnect(port: WebExtension.Port) {
                                clipboardPorts.remove(port)
                            }
                        },
                    )
                }
            },
            CLIPBOARD_APP,
        )
    }

    private val clipboardPorts = mutableListOf<WebExtension.Port>()

    /** Pastes [text] into the focused field of this tab's page. */
    fun paste(text: String) {
        val message = JSONObject().put("type", "paste").put("text", text)
        clipboardPorts.toList().forEach { it.postMessage(message) }
    }

    /** Whether the page can take [paste] (its clipboard script runs; not on internal pages). */
    val canPaste: Boolean get() = clipboardPorts.isNotEmpty()

    // The zoom script of the page shown now, if it is running there (not on internal pages).
    private var zoomPort: WebExtension.Port? = null

    /** Zooms in ([direction] > 0) or out one step, remembered for the site. */
    fun zoomStep(direction: Int) {
        val current = page.value.zoom
        setZoom(ZoomLevels.step(current, direction))
    }

    fun resetZoom() = setZoom(1f)

    private fun setZoom(zoom: Float) {
        val site = site(page.value.url) ?: return
        host.setZoom(site, zoom)
        _page.update { it.copy(zoom = zoom) }
        zoomPort?.let(::sendZoom)
    }

    private fun sendZoom(port: WebExtension.Port) {
        val zoom = site(page.value.url)?.let(host::zoomFor) ?: 1f
        _page.update { it.copy(zoom = zoom) }
        port.postMessage(JSONObject().put("type", "zoom").put("factor", zoom.toDouble()))
    }

    private fun site(url: String?): String? = url?.let { runCatching { java.net.URI(it).host }.getOrNull() }?.takeIf { it.isNotBlank() }

    /** Loads [url] as opened from [opener]'s page, which becomes its referrer. */
    fun loadFrom(opener: BrowserSession, url: String) {
        ensureOpen()
        requestedUrl = url
        session.load(GeckoSession.Loader().uri(url).referrer(opener.session))
    }

    /**
     * Opens the page if it is not open yet, from its saved state or address if it has one. Every
     * way of reopening a tab whose process is gone comes here (selecting, Reload, loading an
     * address), so the host can take the dead session out of the page view first.
     */
    fun ensureOpen() {
        if (session.isOpen || awaitingGecko) return
        val reopening = isCrashed
        if (reopening) host.onReopening(this)
        session.open(runtime)
        activeForExtensions = null
        if (restorePending) {
            restorePending = false
            val state = savedState?.let(GeckoSession.SessionState::fromString)
            val url = pendingUrl
            pendingUrl = null
            when {
                state != null -> session.restoreState(state)
                !url.isNullOrEmpty() -> session.loadUri(url)
            }
        }
        _page.update { it.copy(crashed = false) }
        if (reopening) host.onReopened(this)
    }

    /** What to save so this tab can be restored later. */
    fun toSaved(): SavedTab {
        val state = page.value
        return SavedTab(url = state.url.ifEmpty { requestedUrl.orEmpty() }, title = state.title, state = latestState())
    }

    // What was last asked to load, saved until Gecko reports where the page is, so a tab saved
    // in between (e.g. force stopped right after opening it) is not restored blank.
    private var requestedUrl: String? = null

    fun load(url: String) {
        ensureOpen()
        requestedUrl = url
        session.loadUri(url)
    }

    fun goHome() = load(BrowserHome.URI)

    fun goBack() = session.goBack()

    fun goForward() = session.goForward()

    /** Reloads the page, or reopens it if its process is gone. */
    fun reload() = if (session.isOpen) session.reload() else ensureOpen()

    fun exitFullScreen() = session.exitFullScreen()

    override fun close() {
        clearHoverLink()
        if (session.isOpen) session.close()
    }

    private fun latestState(): String? = sessionState?.toString() ?: savedState

    private val handler = Handler(Looper.getMainLooper())
    private val linkReports = LinkReports()
    private val _hoverLinks = MutableStateFlow(LinkReports.Links())

    /** The links under the pointer and focused with the keyboard in this tab's page (hover.js). */
    val hoverLinks: StateFlow<LinkReports.Links> = _hoverLinks.asStateFlow()

    private var hoverScheduled = false
    private var hoverAppliedAt = 0L
    private val applyHover = Runnable {
        hoverScheduled = false
        hoverAppliedAt = SystemClock.uptimeMillis()
        _hoverLinks.value = linkReports.links
    }

    // Reports apply at most every HOVER_INTERVAL_MS, the latest one winning, so a page cannot
    // flood the window with them.
    private fun onHoverLink(request: JSONObject) {
        val source = if (request.optString("source") == "focus") LinkReports.Source.FOCUS else LinkReports.Source.POINTER
        val url = if (request.isNull("url")) null else request.optString("url").take(HOVER_MAX_CHARS).ifEmpty { null }
        if (!linkReports.report(source, url, request.optLong("time"), System.currentTimeMillis())) return
        if (hoverScheduled) return
        hoverScheduled = true
        handler.postDelayed(applyHover, (hoverAppliedAt + HOVER_INTERVAL_MS - SystemClock.uptimeMillis()).coerceAtLeast(0))
    }

    /**
     * Forgets the link under the pointer ([LinkReports.Source.POINTER]), the focused one, or
     * both (null), e.g. when the pointer leaves the page or another page loads.
     */
    fun clearHoverLink(source: LinkReports.Source? = null) {
        linkReports.clear(source, System.currentTimeMillis())
        _hoverLinks.value = linkReports.links
    }

    private companion object {
        const val HOVER_INTERVAL_MS = 50L
        const val HOVER_MAX_CHARS = 4096

        // The native app names the extension's scripts talk to; Gecko accepts only letters,
        // digits, underscores and dots in them.
        const val EXTENSION_APP = "linkdesk"
        const val CLIPBOARD_APP = "linkdesk_clipboard"
    }

    // The session is closed now; keep what is needed to reopen it where it was.
    private fun onProcessGone() {
        val state = page.value
        awaitingGecko = false
        savedState = latestState()
        sessionState = null
        activeForExtensions = null
        restorePending = true
        pendingUrl = state.url
        _page.update { it.copy(crashed = true, loading = false, fullScreen = false) }
        clearHoverLink()
        host.onProcessGone(this)
    }

    /** Whether the page's process is gone, until the tab is reopened. */
    val isCrashed: Boolean get() = page.value.crashed

    /** When this tab last reopened by itself after its process went (elapsed realtime), if it did. */
    var lastAutoReopenMs: Long? = null
}
