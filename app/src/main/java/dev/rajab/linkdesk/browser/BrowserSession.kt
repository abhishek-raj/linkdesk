package dev.rajab.linkdesk.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebRequestError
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
 * One web page in desktop mode: a desktop user agent, and a page width taken from the window
 * rather than a phone's. [BrowserWindow] shows it.
 *
 * Threading: main thread, as GeckoView requires.
 */
class BrowserSession(runtime: GeckoRuntime) : Closeable {
    private val _page = MutableStateFlow(PageState())
    val page: StateFlow<PageState> = _page.asStateFlow()

    val session = GeckoSession(
        GeckoSessionSettings.Builder()
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_DESKTOP)
            .build(),
    )

    init {
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) =
                _page.update { it.copy(title = title.orEmpty()) }

            override fun onCrash(session: GeckoSession) = _page.update { it.copy(crashed = true, loading = false) }

            override fun onKill(session: GeckoSession) = _page.update { it.copy(crashed = true, loading = false) }

            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) =
                _page.update { it.copy(fullScreen = fullScreen) }
        }
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) =
                _page.update { it.copy(loading = true, progress = 0) }

            override fun onProgressChange(session: GeckoSession, progress: Int) =
                _page.update { it.copy(progress = progress) }

            override fun onPageStop(session: GeckoSession, success: Boolean) = _page.update { it.copy(loading = false) }
        }
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) = _page.update { it.copy(url = url.orEmpty()) }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) =
                _page.update { it.copy(canGoBack = canGoBack) }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) =
                _page.update { it.copy(canGoForward = canGoForward) }

            override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String> {
                val kind = ErrorPages.kind(error.code, error.category)
                _page.update { it.copy(lastError = "0x%x category %d -> %s".format(error.code, error.category, kind)) }
                return GeckoResult.fromValue(ErrorPages.uriFor(uri.orEmpty(), kind))
            }

            // Without tabs yet, a link meant for a new window opens in this page, as coming from
            // it; GeckoView would otherwise refuse the new window and the link would do nothing.
            // Blank new windows (window.open() filled in by script) stay refused.
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny>? {
                if (request.target != GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW) return null
                if (request.uri != BLANK_PAGE) session.load(GeckoSession.Loader().uri(request.uri).referrer(session))
                return GeckoResult.deny()
            }
        }
        // Text fields are typed into with the external keyboard; never raise the phone's keyboard.
        session.textInput.setDelegate(object : GeckoSession.TextInputDelegate {})
        session.open(runtime)
        // The monitor keeps showing the page while LinkDesk is in the background.
        session.setPriorityHint(GeckoSession.PRIORITY_HIGH)
    }

    fun load(url: String) = session.loadUri(url)

    fun goHome() = load(BrowserHome.URI)

    fun goBack() = session.goBack()

    fun goForward() = session.goForward()

    fun reload() = session.reload()

    fun exitFullScreen() = session.exitFullScreen()

    override fun close() = session.close()

    private companion object {
        const val BLANK_PAGE = "about:blank"
    }
}
