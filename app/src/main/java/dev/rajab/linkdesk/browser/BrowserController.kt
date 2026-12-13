package dev.rajab.linkdesk.browser

import android.content.Context
import android.view.KeyEvent
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.rajab.linkdesk.display.FrameSink
import dev.rajab.linkdesk.display.FrameRatePolicy
import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.input.MouseSample
import dev.rajab.linkdesk.screen.VirtualScreen
import dev.rajab.linkdesk.screen.WindowInput
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.mozilla.gecko.GeckoThread
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings

/**
 * Owns the browser: the GeckoView runtime, the page, and the virtual screen that shows the
 * browser window on the monitor. Everything starts on first use; the runtime is large and
 * there can be only one per process.
 *
 * Threading: main thread only, as GeckoView requires.
 */
class BrowserController(private val context: Context, private val sink: FrameSink) {
    private var runtime: GeckoRuntime? = null
    private val _session = MutableStateFlow<BrowserSession?>(null)
    val session: StateFlow<BrowserSession?> = _session.asStateFlow()

    private var size = FrameSize(1920, 1080)

    // Whether anyone can see the page: on the monitor, or in the phone's preview.
    private var visible = true

    // The frame-rate limit now (lowered when the phone is hot) and the one the user chose.
    private var maxFps = FrameRatePolicy.NORMAL_FPS
    private var chosenFps = FrameRatePolicy.NORMAL_FPS
    private var screen: VirtualScreen? = null
    private var window: BrowserWindow? = null
    private var input: WindowInput? = null

    /** Opens [text] (a URL, host or search terms), starting the browser if needed. */
    fun open(text: String) {
        val uri = UrlInput.toUri(text) ?: return
        (_session.value ?: start()).load(uri)
    }

    /** Shows the home page, starting the browser if needed. */
    fun openHome() = (_session.value ?: start()).goHome()

    fun close() {
        stayInForeground.release()
        window?.dismiss()
        window = null
        input = null
        _session.value?.close()
        _session.value = null
        screen?.close()
        screen = null
    }

    /**
     * While nobody can see the page, it is made inactive (GeckoView stops drawing it and slows its
     * timers), the virtual display stops producing frames, and Gecko may pause in the background.
     */
    fun setVisible(isVisible: Boolean) {
        if (isVisible == visible) return
        visible = isVisible
        applyVisibility()
    }

    /**
     * Frames are taken at most [effectiveFps] times a second, from now on. [chosenFps] also limits
     * how often Gecko draws, which it reads only when the browser engine starts.
     */
    fun setFrameRateLimits(effectiveFps: Int, chosenFps: Int) {
        maxFps = effectiveFps
        this.chosenFps = chosenFps
        screen?.maxFps = effectiveFps
    }

    fun setSize(newSize: FrameSize) {
        size = newSize
        screen?.resize(newSize)
        input?.resize(newSize)
    }

    fun sendKey(event: KeyEvent) = input?.onKey(event)

    fun goBack() = _session.value?.goBack()

    fun goForward() = _session.value?.goForward()

    fun sendMouse(sample: MouseSample) = input?.onMouse(sample)

    fun releasePointer() = input?.release()

    fun requestRedraw() = screen?.requestRedraw()

    fun debugSummary(): String {
        val page = _session.value ?: return "browser: not open"
        val keys = input?.let { "keys=${it.keysDelivered} handled=${it.keysHandled}" }
        return "browser: ${screen?.debugSummary()} | $keys | ${window?.debugSummary()} | page=${page.page.value}"
    }

    private fun start(): BrowserSession {
        val newScreen = VirtualScreen(context, sink, size).apply { maxFps = this@BrowserController.maxFps }
        val browser = BrowserSession(runtime())
        val newWindow = BrowserWindow(context, newScreen.display, browser, onOpen = ::open)
        newWindow.show()
        screen = newScreen
        window = newWindow
        input = WindowInput(newScreen) { newWindow.window?.decorView }
        _session.value = browser
        applyVisibility()
        return browser
    }

    private fun applyVisibility() {
        val browser = _session.value ?: return
        browser.session.setActive(visible)
        screen?.setPaused(!visible)
        stayInForeground.update()
    }

    private fun runtime(): GeckoRuntime = runtime ?: GeckoRuntime.create(
        context,
        DesktopProfile.apply(GeckoRuntimeSettings.Builder(), context.filesDir, size, chosenFps)
            .consoleOutput(false)
            // Each site in its own content process (site isolation), as in desktop Firefox.
            .fissionEnabled(true)
            // Plain HTTP pages are upgraded to HTTPS; an error page offers to continue without.
            .allowInsecureConnections(GeckoRuntimeSettings.HTTPS_ONLY)
            .contentBlocking(
                ContentBlocking.Settings.Builder()
                    // Firefox's "Standard" protection, plus cryptominers and fingerprinters.
                    .antiTracking(
                        ContentBlocking.AntiTracking.DEFAULT or ContentBlocking.AntiTracking.CRYPTOMINING or
                            ContentBlocking.AntiTracking.FINGERPRINTING,
                    )
                    .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.DEFAULT)
                    .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
                    .safeBrowsing(ContentBlocking.SafeBrowsing.DEFAULT)
                    .build(),
            )
            .build(),
    ).also {
        runtime = it
        ProcessLifecycleOwner.get().lifecycle.addObserver(stayInForeground)
    }

    private val stayInForeground = StayInForeground()

    /**
     * When LinkDesk leaves the phone's screen, GeckoView treats the page as unseen: it lets Android
     * kill its GPU and media processes and only restarts them once LinkDesk is back, freezing the
     * page. While a page is open and someone can see it on the monitor, this cancels Gecko's pause;
     * an unseen page is left to pause, so it costs nothing in the background.
     *
     * Gecko counts pauses and acts only on the first pause and the last resume, so each extra
     * resume here is matched by a pause later. Added after GeckoRuntime's own observer, this one
     * runs before it on pause and after it on resume, so Gecko never sees the background at all.
     */
    private inner class StayInForeground : DefaultLifecycleObserver {
        private var holding = false
        private var appInBackground = false

        override fun onPause(owner: LifecycleOwner) {
            appInBackground = true
            update()
        }

        override fun onResume(owner: LifecycleOwner) {
            appInBackground = false
            update()
        }

        /** Holds Gecko in the foreground exactly while LinkDesk is in the background and the page is seen. */
        fun update() {
            val hold = appInBackground && visible && _session.value != null
            if (hold && !holding) {
                GeckoThread.onResume()
                holding = true
            } else if (!hold && holding) {
                GeckoThread.onPause()
                holding = false
            }
        }

        fun release() {
            if (holding) {
                GeckoThread.onPause()
                holding = false
            }
        }
    }
}
