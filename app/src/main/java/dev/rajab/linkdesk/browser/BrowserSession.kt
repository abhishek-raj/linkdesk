package dev.rajab.linkdesk.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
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
            override fun onPageStart(session: GeckoSession, url: String) = _page.update { it.copy(loading = true) }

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
        }
        // Text fields are typed into with the external keyboard; never raise the phone's keyboard.
        session.textInput.setDelegate(object : GeckoSession.TextInputDelegate {})
        session.open(runtime)
        // The monitor keeps showing the page while LinkDesk is in the background.
        session.setPriorityHint(GeckoSession.PRIORITY_HIGH)
    }

    fun load(url: String) = session.loadUri(url)

    fun goBack() = session.goBack()

    fun goForward() = session.goForward()

    fun reload() = session.reload()

    fun exitFullScreen() = session.exitFullScreen()

    override fun close() = session.close()
}
