package dev.rajab.linkdesk.browser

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
)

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
        /** The page asked for a new window; returns the new tab, which GeckoView opens and loads. */
        fun onNewTab(opener: BrowserSession): BrowserSession

        /** Something worth saving changed: the address, title or Gecko's session state. */
        fun onChanged(tab: BrowserSession)

        /** A middle-click or Ctrl+click on a link asked for [url] in a new tab. */
        fun onOpenInNewTab(opener: BrowserSession, url: String, foreground: Boolean)
    }

    private val _page = MutableStateFlow(PageState(url = restored?.url.orEmpty(), title = restored?.title.orEmpty()))
    val page: StateFlow<PageState> = _page.asStateFlow()

    // Whether opening the page should restore it: from its saved state, or else its address.
    private var restorePending = restored != null
    private var pendingUrl: String? = restored?.url

    // The last saved state known, kept until Gecko reports a newer one; Gecko's own takes over then.
    private var savedState: String? = restored?.state

    // GeckoView opens a new window's tab itself, once it has it; opening it here would fail.
    private var awaitingGecko = openedByGecko

    // Gecko's latest saved state: history, scroll position and form data.
    private var sessionState: GeckoSession.SessionState? = null

    val session = GeckoSession(
        GeckoSessionSettings.Builder()
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_DESKTOP)
            .build(),
    )

    init {
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                _page.update { it.copy(title = title.orEmpty()) }
                host.onChanged(this@BrowserSession)
            }

            override fun onCrash(session: GeckoSession) = onProcessGone()

            override fun onKill(session: GeckoSession) = onProcessGone()

            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) =
                _page.update { it.copy(fullScreen = fullScreen) }
        }
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) =
                _page.update { it.copy(loading = true, progress = 0) }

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
                _page.update { it.copy(url = url.orEmpty()) }
                host.onChanged(this@BrowserSession)
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) =
                _page.update { it.copy(canGoBack = canGoBack) }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) =
                _page.update { it.copy(canGoForward = canGoForward) }

            override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String> {
                val kind = ErrorPages.kind(error.code, error.category)
                _page.update { it.copy(lastError = "0x%x category %d -> %s".format(error.code, error.category, kind)) }
                return GeckoResult.fromValue(ErrorPages.uriFor(uri.orEmpty(), kind))
            }

            // Links and scripts that open a new window get a new tab; Gecko's popup blocker
            // still refuses windows the user did not ask for.
            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession> =
                GeckoResult.fromValue(host.onNewTab(this@BrowserSession).session)
        }
        // Text fields are typed into with the external keyboard; never raise the phone's keyboard.
        session.textInput.setDelegate(object : GeckoSession.TextInputDelegate {})
    }

    val isOpen: Boolean get() = session.isOpen

    /** Takes requests from LinkDesk's built-in extension in this tab's pages (see assets/linkdesk/extension). */
    fun attach(extension: WebExtension) {
        session.webExtensionController.setMessageDelegate(
            extension,
            object : WebExtension.MessageDelegate {
                override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
                    val request = message as? JSONObject ?: return null
                    val url = request.optString("url")
                    // Only web addresses: pages must not get other schemes opened this way.
                    val web = url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)
                    if (request.optString("type") == "openInNewTab" && web) {
                        host.onOpenInNewTab(this@BrowserSession, url, request.optBoolean("foreground"))
                    }
                    return null
                }
            },
            EXTENSION_APP,
        )
    }

    /** Loads [url] as opened from [opener]'s page, which becomes its referrer. */
    fun loadFrom(opener: BrowserSession, url: String) {
        ensureOpen()
        session.load(GeckoSession.Loader().uri(url).referrer(opener.session))
    }

    /** Opens the page if it is not open yet, from its saved state or address if it has one. */
    fun ensureOpen() {
        if (session.isOpen || awaitingGecko) return
        session.open(runtime)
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
    }

    /** What to save so this tab can be restored later. */
    fun toSaved(): SavedTab {
        val state = page.value
        return SavedTab(url = state.url, title = state.title, state = latestState())
    }

    fun load(url: String) {
        ensureOpen()
        session.loadUri(url)
    }

    fun goHome() = load(BrowserHome.URI)

    fun goBack() = session.goBack()

    fun goForward() = session.goForward()

    /** Reloads the page, or reopens it if its process is gone. */
    fun reload() = if (session.isOpen) session.reload() else ensureOpen()

    fun exitFullScreen() = session.exitFullScreen()

    override fun close() {
        if (session.isOpen) session.close()
    }

    private fun latestState(): String? = sessionState?.toString() ?: savedState

    private companion object {
        /** The native app name the extension's content script sends its messages to. */
        const val EXTENSION_APP = "linkdesk"
    }

    // The session is closed now; keep what is needed to reopen it where it was.
    private fun onProcessGone() {
        val state = page.value
        awaitingGecko = false
        savedState = latestState()
        sessionState = null
        restorePending = true
        pendingUrl = state.url
        _page.update { it.copy(crashed = true, loading = false, fullScreen = false) }
    }
}
