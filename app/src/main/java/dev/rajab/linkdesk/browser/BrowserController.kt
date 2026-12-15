package dev.rajab.linkdesk.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.rajab.linkdesk.display.FrameSink
import dev.rajab.linkdesk.display.FrameRatePolicy
import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.input.MouseSample
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.mozilla.gecko.GeckoThread
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.WebExtension

/** The browser's windows in order, and which one is on the monitor (-1 while closed). */
data class BrowserWindows(val windows: List<TabbedWindow>, val active: Int) {
    val activeWindow: TabbedWindow? get() = windows.getOrNull(active)
}

/**
 * Owns the browser: the GeckoView runtime and its windows, each with its own tabs and virtual
 * screen. One window is on the monitor; the others are paused until switched to. Windows and
 * tabs are saved as they change and restored when the browser starts again. Everything starts on
 * first use; the runtime is large and there can be only one per process.
 *
 * Threading: main thread only, as GeckoView requires.
 */
class BrowserController(private val context: Context, private val sink: FrameSink) : TabbedWindow.Controller {
    private var runtime: GeckoRuntime? = null

    override var extension: WebExtension? = null
        private set

    override val downloads = BrowserDownloads(context)
    override val clipboard = BrowserClipboard(context)
    private val zoomStore = ZoomStore(context)

    override fun zoomFor(site: String): Float = zoomStore.zoomFor(site)

    override fun setZoom(site: String, zoom: Float) = zoomStore.setZoom(site, zoom)

    override fun saveUrl(url: String, referrer: String?) {
        val engine = runtime ?: return
        downloads.saveUrl(engine, url, referrer)
    }
    private val windows = mutableListOf<TabbedWindow>()
    private var active = -1
    private val _windows = MutableStateFlow(BrowserWindows(emptyList(), -1))
    val windowsState: StateFlow<BrowserWindows> = _windows.asStateFlow()

    /** The selected tab of the window on the monitor, or null while the browser is closed. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val selectedTab: StateFlow<BrowserSession?> = _windows
        .flatMapLatest { state -> state.activeWindow?.tabs?.map { it.selectedTab } ?: flowOf(null) }
        .stateIn(MainScope(), SharingStarted.Eagerly, null)

    val isRunning: Boolean get() = windows.isNotEmpty()

    private val store = BrowserStateStore(context.filesDir)
    private val handler = Handler(Looper.getMainLooper())
    private val saveTask = Runnable(::save)

    private var size = FrameSize(1920, 1080)

    // Whether anyone can see the browser: on the monitor, or in the phone's preview.
    private var visible = true

    // The frame-rate limit now (lowered when the phone is hot) and the one the user chose.
    private var maxFps = FrameRatePolicy.NORMAL_FPS
    private var chosenFps = FrameRatePolicy.NORMAL_FPS

    /** Starts the browser with the windows and tabs it had, or a new tab, if it is not running. */
    fun start() {
        if (windows.isNotEmpty()) return
        val saved = store.load()
        if (saved == null) {
            addWindow(restored = null)
            active = 0
            windows[0].newTab()
        } else {
            saved.windows.forEach(::addWindow)
            active = saved.activeWindow
        }
        applyWindows()
    }

    /** Opens [text] (a URL, host or search terms) in the shown tab, starting the browser if needed. */
    fun open(text: String) {
        start()
        windows[active].open(text)
    }

    /** Closes every window, saving them to come back next time. */
    fun close() {
        if (windows.isEmpty()) return
        handler.removeCallbacks(saveTask)
        save()
        stayInForeground.release()
        windows.forEach(TabbedWindow::close)
        windows.clear()
        active = -1
        applyWindows()
    }

    override fun newWindow(url: String?) {
        val window = addWindow(restored = null)
        active = windows.lastIndex
        applyWindows()
        window.newTab(url)
        scheduleSave()
    }

    override fun closeWindow(window: TabbedWindow) {
        val index = windows.indexOf(window)
        if (index < 0) return
        if (windows.size == 1) {
            // The browser keeps one window; closing it starts afresh, with its tabs reopenable.
            window.closeAllTabs()
            window.newTab()
            return
        }
        window.close()
        windows.removeAt(index)
        if (index < active || active > windows.lastIndex) active--
        applyWindows()
        scheduleSave()
    }

    override fun switchWindow(offset: Int) {
        if (windows.size < 2) return
        selectWindow(Math.floorMod(active + offset, windows.size))
    }

    fun selectWindow(index: Int) {
        if (index !in windows.indices || index == active) return
        windows[active].input.release()
        active = index
        applyWindows()
        scheduleSave()
    }

    override fun onChanged() = scheduleSave()

    /**
     * While nobody can see the browser, its page is made inactive (GeckoView stops drawing it and
     * slows its timers), the virtual display stops producing frames, and Gecko may pause in the
     * background.
     */
    fun setVisible(isVisible: Boolean) {
        if (isVisible == visible) return
        visible = isVisible
        applyWindows()
    }

    /**
     * Frames are taken at most [effectiveFps] times a second, from now on. [chosenFps] also limits
     * how often Gecko draws, which it reads only when the browser engine starts.
     */
    fun setFrameRateLimits(effectiveFps: Int, chosenFps: Int) {
        maxFps = effectiveFps
        this.chosenFps = chosenFps
        windows.forEach { it.screen.maxFps = effectiveFps }
    }

    fun setSize(newSize: FrameSize) {
        size = newSize
        windows.forEach { it.resize(newSize) }
    }

    private val shownWindow: TabbedWindow? get() = windows.getOrNull(active)

    fun sendKey(event: KeyEvent) = shownWindow?.input?.onKey(event)

    fun goBack() = shownWindow?.selectedTab?.goBack()

    fun goForward() = shownWindow?.selectedTab?.goForward()

    fun sendMouse(sample: MouseSample) = shownWindow?.input?.onMouse(sample)

    fun releasePointer() = windows.forEach { it.input.release() }

    fun requestRedraw() = shownWindow?.screen?.requestRedraw()

    fun debugSummary(): String {
        if (windows.isEmpty()) return "browser: not open"
        return "browser: windows=${windows.size} shown=$active\n" +
            windows.withIndex().joinToString("\n") { (index, window) -> "  window $index: ${window.debugSummary()}" }
    }

    private fun addWindow(restored: SavedWindow?): TabbedWindow =
        TabbedWindow(context, runtime(), sink, size, maxFps, this, restored).also { windows += it }

    private fun applyWindows() {
        // Hide the others first, so only the shown window's screen ever delivers frames.
        windows.forEachIndexed { index, window ->
            window.setLabel(if (windows.size > 1) "${index + 1}/${windows.size}" else null)
            if (index != active) window.setShown(false)
        }
        shownWindow?.setShown(visible)
        // A frame the previous window took just before pausing could still arrive after the
        // shown window's first one; draw the shown window again shortly after, to be sure.
        handler.removeCallbacks(redrawShown)
        handler.postDelayed(redrawShown, REDRAW_AFTER_SWITCH_MS)
        _windows.value = BrowserWindows(windows.toList(), active)
        stayInForeground.update()
    }

    private val redrawShown = Runnable { requestRedraw() }

    // At most one save a second: pages that keep changing their title must not postpone it forever.
    private fun scheduleSave() {
        if (!handler.hasCallbacks(saveTask)) handler.postDelayed(saveTask, SAVE_DELAY_MS)
    }

    private fun save() {
        if (windows.isEmpty()) return
        store.save(SavedBrowser(windows.map(TabbedWindow::toSaved), active))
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
        installExtension(it)
        FilePicker.clearOldUploads(context)
    }

    // Middle-click and Ctrl+click on links (assets/linkdesk/extension). Tabs opened before it is
    // ready take its requests once it is.
    private fun installExtension(runtime: GeckoRuntime) {
        runtime.webExtensionController.ensureBuiltIn(EXTENSION_URI, EXTENSION_ID).accept(
            { installed ->
                if (installed == null) return@accept
                extension = installed
                windows.forEach { it.attach(installed) }
            },
            { error -> Log.w(TAG, "Could not install the built-in extension", error) },
        )
    }

    private val stayInForeground = StayInForeground()

    /**
     * When LinkDesk leaves the phone's screen, GeckoView treats the pages as unseen: it lets Android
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
            // Android may end the app any time while it is in the background.
            handler.removeCallbacks(saveTask)
            save()
        }

        override fun onResume(owner: LifecycleOwner) {
            appInBackground = false
            update()
        }

        /** Holds Gecko in the foreground exactly while LinkDesk is in the background and the page is seen. */
        fun update() {
            val hold = appInBackground && visible && windows.isNotEmpty()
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

    private companion object {
        const val TAG = "BrowserController"
        const val EXTENSION_URI = "resource://android/assets/linkdesk/extension/"
        const val EXTENSION_ID = "browser@linkdesk.rajab.dev"
        const val SAVE_DELAY_MS = 1000L
        const val REDRAW_AFTER_SWITCH_MS = 150L
    }
}
