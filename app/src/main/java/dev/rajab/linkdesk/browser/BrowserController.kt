package dev.rajab.linkdesk.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.rajab.linkdesk.display.FrameRatePolicy
import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.display.PointerSize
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
import org.json.JSONObject
import org.mozilla.gecko.GeckoThread
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension

/** The browser's windows in order, and which one is on the focused screen (-1 if none). */
data class BrowserWindows(val windows: List<TabbedWindow>, val active: Int) {
    val activeWindow: TabbedWindow? get() = windows.getOrNull(active)
}

/**
 * Owns the browser: the GeckoView runtime and its windows, each with its own tabs and virtual
 * screen. Which screen shows which window is up to the [placement]; windows on no screen are
 * paused. Windows and tabs are saved as they change and restored when the browser starts again.
 * Everything starts on first use; the runtime is large and there can be only one per process.
 *
 * Threading: main thread only, as GeckoView requires.
 */
class BrowserController(private val context: Context) : TabbedWindow.Controller {
    /** Decides where windows are shown. */
    interface Placement {
        /** Shows [window] on the screen [near] is on, or on the focused screen if [near] is null. */
        fun showWindow(window: TabbedWindow, near: TabbedWindow?)

        /** The screen [window] is on, or null while it is hidden. */
        fun screenOf(window: TabbedWindow): String?
    }

    var placement: Placement? = null

    private var runtime: GeckoRuntime? = null

    override var extension: WebExtension? = null
        private set

    override val extensions = Extensions(
        context,
        object : Extensions.Host {
            // Options pages and the add-ons site, from the phone: in a normal window, as an
            // extension not allowed in private windows cannot show its pages there.
            override fun openTab(url: String): Boolean {
                val window = extensionTarget()?.let(::normalWindowFor) ?: return false
                window.newTab(url)
                // Opened from the phone, e.g. "Get extensions", it must be seen.
                if (placement?.screenOf(window) == null) placement?.showWindow(window, near = null)
                return true
            }

            // In the window extensions act on, unless it is private and [extension] may not run
            // there: then in a normal window, shown where the private one is if it is on no monitor.
            override fun newTab(extension: WebExtension, select: Boolean): GeckoSession? {
                val target = extensionTarget() ?: return null
                val window = if (target.runsHere(extension)) target else normalWindowFor(target)
                if (window !== target && placement?.screenOf(window) == null) placement?.showWindow(window, near = target)
                return window.newTabForExtension(select)
            }

            override fun showPopup(popup: GeckoSession): Boolean = extensionTarget()?.showExtensionPopup(popup) ?: false

            override fun closePopup() = windows.forEach(TabbedWindow::closeExtensionPopup)

            override fun popupInTargetWindow(): Boolean = extensionTarget()?.isExtensionPopupShowing == true

            override fun onReady(extension: WebExtension) = windows.forEach { it.attachExtension(extension) }

            override fun onGone(extension: WebExtension) = windows.forEach { it.detachExtension(extension) }

            override fun ask(request: Extensions.PermissionRequest): GeckoResult<Boolean> =
                questionWindow()?.askExtension(request) ?: GeckoResult.fromValue(false)

            override fun onInstallFailed(name: String?, code: Int) {
                questionWindow()?.showExtensionInstallFailed(name, code)
            }
        },
    )

    // The window whose selected tab extensions act on, and where their popups and tabs open: the
    // focused window, or the last one focused while the keyboard is on a terminal.
    private var extensionWindow: TabbedWindow? = null

    private val _showLinkAddresses = MutableStateFlow(true)
    override val showLinkAddresses: StateFlow<Boolean> = _showLinkAddresses.asStateFlow()

    fun setShowLinkAddresses(show: Boolean) {
        _showLinkAddresses.value = show
    }

    override var pointerHeightPx: Int = PointerSize.NORMAL.heightPx
        private set

    /** Draws the pointer [heightPx] tall on every window's screen, at once. */
    fun setPointerHeight(heightPx: Int) {
        pointerHeightPx = heightPx
        windows.forEach { it.screen.setCursorHeight(heightPx) }
    }

    override val places = Places(context)

    private val certExceptions = CertExceptions()

    /**
     * Forgets every "Accept the Risk and Continue" answer, starting the browser engine if it is
     * not running (its built-in extension does it); [onDone] gets whether that worked.
     */
    fun clearCertificateExceptions(onDone: (Boolean) -> Unit) {
        runtime()
        certExceptions.clear(onDone)
    }
    private val placesBridge = PlacesBridge(context, places)

    override fun onPlacesRequest(request: JSONObject, private: Boolean): GeckoResult<Any> = placesBridge.handle(request, private)

    override val downloads = BrowserDownloads(context)
    override val clipboard = BrowserClipboard(context)
    private val zoomStore = ZoomStore(context)

    override fun zoomFor(site: String): Float = zoomStore.zoomFor(site)

    override fun setZoom(site: String, zoom: Float) = zoomStore.setZoom(site, zoom)

    override fun saveUrl(url: String, referrer: String?, private: Boolean) {
        val engine = runtime ?: return
        downloads.saveUrl(engine, url, referrer, private)
    }
    private val windows = mutableListOf<TabbedWindow>()
    private var nextWindowId = 1

    // The window on the focused screen, or -1.
    private var active = -1

    // The window that was focused when the browser was last saved, until it is first shown.
    private var restoredActive: TabbedWindow? = null

    private val _windows = MutableStateFlow(BrowserWindows(emptyList(), -1))
    val windowsState: StateFlow<BrowserWindows> = _windows.asStateFlow()

    /** The selected tab of the window on the focused screen, or null if there is none. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val selectedTab: StateFlow<BrowserSession?> = _windows
        .flatMapLatest { state -> state.activeWindow?.tabs?.map { it.selectedTab } ?: flowOf(null) }
        .stateIn(MainScope(), SharingStarted.Eagerly, null)

    val isRunning: Boolean get() = windows.isNotEmpty()

    private val store = BrowserStateStore(context.filesDir)
    private val handler = Handler(Looper.getMainLooper())
    private val saveTask = Runnable(::save)

    // The size new windows start at, and that pages are told the screen has.
    private var size = FrameSize(1920, 1080)

    // Whether anyone can see a window: on a monitor, or in the phone's preview.
    private var visible = false

    // The frame-rate limit now (lowered when the phone is hot) and the one the user chose.
    private var maxFps = FrameRatePolicy.NORMAL_FPS
    private var chosenFps = FrameRatePolicy.NORMAL_FPS

    /** Starts the browser with the windows and tabs it had, or a new tab, if it is not running. */
    fun start() {
        if (windows.isNotEmpty()) return
        val saved = store.load()
        if (saved == null) {
            addWindow(restored = null).newTab()
        } else {
            saved.windows.forEach(::addWindow)
            restoredActive = windows.getOrNull(saved.activeWindow)
        }
        publish()
    }

    /**
     * A window to show on a screen that asks for the browser: the one last focused if it is
     * hidden, else another hidden one, else a new one. Starts the browser if needed.
     */
    fun windowToShow(): TabbedWindow {
        start()
        val hidden = windows.filter { placement?.screenOf(it) == null }
        return restoredActive?.takeIf { it in hidden }
            ?: hidden.firstOrNull()
            ?: addWindow(restored = null).also {
                publish()
                it.newTab()
                scheduleSave()
            }
    }

    /** Closes every window, saving them to come back next time. */
    fun close() {
        if (windows.isEmpty()) return
        handler.removeCallbacks(saveTask)
        save()
        stayInForeground.release()
        setExtensionWindow(null)
        windows.forEach(TabbedWindow::close)
        windows.clear()
        downloads.forgetPrivate()
        active = -1
        restoredActive = null
        publish()
    }

    /** Opens a window on [from]'s monitor, with [url] or the home page; a private one if [private]. */
    override fun newWindow(from: TabbedWindow, url: String?, private: Boolean) {
        val window = addWindow(restored = null, private = private)
        publish()
        placement?.showWindow(window, near = from)
        window.newTab(url)
        scheduleSave()
    }

    /** [shown] if it is a normal window, else the last normal window, or a new one. */
    fun normalWindowFor(shown: TabbedWindow): TabbedWindow {
        if (!shown.isPrivate) return shown
        return windows.lastOrNull { !it.isPrivate } ?: addWindow(restored = null).also {
            publish()
            it.newTab()
            scheduleSave()
        }
    }

    override fun closeWindow(window: TabbedWindow) {
        val index = windows.indexOf(window)
        if (index < 0) return
        // The last private window goes, so Gecko drops its data; a normal window takes its place,
        // on its monitor if it is on one (a hidden one stays off every monitor).
        if (windows.size == 1 && window.isPrivate) {
            val replacement = addWindow(restored = null)
            publish()
            if (placement?.screenOf(window) != null) placement?.showWindow(replacement, near = window)
            replacement.newTab()
            scheduleSave()
        }
        if (windows.size == 1) {
            // The browser keeps one window; closing it starts afresh, with its tabs reopenable.
            window.closeAllTabs()
            window.newTab()
            return
        }
        window.close()
        windows.removeAt(index)
        // With the last private window, Gecko drops the private data; its downloads leave the lists too.
        if (window.isPrivate && windows.none { it.isPrivate }) downloads.forgetPrivate()
        if (index < active) active-- else if (index == active) active = -1
        if (window === extensionWindow) setExtensionWindow(windows.getOrNull(active) ?: shownWindows().firstOrNull())
        publish()
        scheduleSave()
    }

    /** Cycles through the windows that are hidden or on [from]'s screen. */
    override fun switchWindow(from: TabbedWindow, offset: Int) {
        val candidates = windows.filter { it === from || placement?.screenOf(it) == null }
        if (candidates.size < 2) return
        val index = candidates.indexOf(from)
        placement?.showWindow(candidates[Math.floorMod(index + offset, candidates.size)], near = from)
    }

    /** Shows window [index] on the focused screen. */
    fun selectWindow(index: Int) {
        windows.getOrNull(index)?.let { placement?.showWindow(it, near = null) }
    }

    /** The window on the focused screen changed (null: it shows no window). */
    fun setFocusedWindow(window: TabbedWindow?) {
        val index = window?.let(windows::indexOf) ?: -1
        if (index == active) return
        active = index
        if (window != null) {
            restoredActive = null
            setExtensionWindow(window)
        }
        publish()
        scheduleSave()
    }

    override fun onChanged() = scheduleSave()

    /**
     * Whether anyone can see a window. While nobody can, Gecko may pause in the background; each
     * window's own page activity follows whether it is shown.
     */
    fun setVisible(isVisible: Boolean) {
        if (isVisible == visible) return
        visible = isVisible
        stayInForeground.update()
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

    // Whether videos in several windows play at once; read when the browser engine starts.
    private var severalVideos = true

    /** Whether videos in several windows play at once, from when the browser engine next starts. */
    fun setSeveralVideos(enabled: Boolean) {
        severalVideos = enabled
    }

    /** The size new windows start at, and that pages are told the screen has (when the engine starts). */
    fun setDefaultSize(newSize: FrameSize) {
        size = newSize
    }

    fun debugSummary(): String {
        if (windows.isEmpty()) return "browser: not open"
        return "browser: windows=${windows.size} focused=$active\n" +
            windows.withIndex().joinToString("\n") { (index, window) ->
                "  window $index (on ${placement?.screenOf(window) ?: "no screen"}): ${window.debugSummary()}"
            }
    }

    override fun onExtensionButton(window: TabbedWindow) = setExtensionWindow(window)

    private fun setExtensionWindow(window: TabbedWindow?) {
        if (window === extensionWindow) return
        extensionWindow?.setExtensionFocus(false)
        extensionWindow = window
        window?.setExtensionFocus(true)
    }

    private fun shownWindows(): List<TabbedWindow> = windows.filter { placement?.screenOf(it) != null }

    // Where extensions' tabs and popups go.
    private fun extensionTarget(): TabbedWindow? =
        extensionWindow?.takeIf { it in windows } ?: windows.getOrNull(active) ?: shownWindows().firstOrNull() ?: windows.firstOrNull()

    // Where extensions' questions go: the focused window, else one on a monitor, else the first,
    // which asks once it is shown.
    private fun questionWindow(): TabbedWindow? =
        windows.getOrNull(active) ?: shownWindows().firstOrNull() ?: extensionWindow?.takeIf { it in windows } ?: windows.firstOrNull()

    private fun addWindow(restored: SavedWindow?, private: Boolean = false): TabbedWindow =
        TabbedWindow(context, runtime(), nextWindowId++, size, maxFps, this, restored, private).also { windows += it }

    private fun publish() {
        windows.forEachIndexed { index, window ->
            window.setLabel(if (windows.size > 1) "${index + 1}/${windows.size}" else null)
        }
        _windows.value = BrowserWindows(windows.toList(), active)
        stayInForeground.update()
    }

    // At most one save a second: pages that keep changing their title must not postpone it forever.
    private fun scheduleSave() {
        if (!handler.hasCallbacks(saveTask)) handler.postDelayed(saveTask, SAVE_DELAY_MS)
    }

    private fun save() {
        if (windows.isEmpty()) return
        val focused = if (active >= 0) active else restoredActive?.let(windows::indexOf) ?: 0
        // Private windows are never written down.
        val saving = windows.map { window ->
            window.takeIf { PrivateBrowsing.keeps(PrivateBrowsing.Kept.SESSION, it.isPrivate) }?.toSaved()
        }
        store.save(SavedBrowser.of(saving, focused.coerceAtLeast(0)))
    }

    private fun runtime(): GeckoRuntime = runtime ?: GeckoRuntime.create(
        context,
        DesktopProfile.apply(GeckoRuntimeSettings.Builder(), context.filesDir, size, chosenFps, severalVideos)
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
        extensions.start(it)
        FilePicker.clearOldUploads(context)
    }

    // Middle-click and Ctrl+click on links (assets/linkdesk/extension). Tabs opened before it is
    // ready take its requests once it is.
    private fun installExtension(runtime: GeckoRuntime) {
        runtime.webExtensionController.ensureBuiltIn(EXTENSION_URI, EXTENSION_ID).accept(
            { installed ->
                if (installed == null) return@accept
                extension = installed
                // Its links, zoom, clipboard, link addresses and pages work in private windows too.
                if (!installed.metaData.allowedInPrivateBrowsing) {
                    runtime.webExtensionController.setAllowedInPrivateBrowsing(installed, true)
                }
                BrowserHome.pagesBase = installed.metaData.baseUrl.trimEnd('/') + "/pages/"
                // Should Gecko deliver the browser pages' requests to the extension rather than their tab.
                installed.setMessageDelegate(
                    object : WebExtension.MessageDelegate {
                        override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
                            val request = message as? JSONObject ?: return null
                            val own = sender.environmentType == WebExtension.MessageSender.ENV_TYPE_EXTENSION &&
                                BrowserHome.pagesBase?.let { sender.url.startsWith(it) } == true
                            val private = sender.session?.settings?.usePrivateMode == true
                            return if (own && request.optString("type") == "places") placesBridge.handle(request, private) else null
                        }

                        // The background script's port, for what needs Gecko's privileged side.
                        override fun onConnect(port: WebExtension.Port) {
                            if (port.sender.environmentType == WebExtension.MessageSender.ENV_TYPE_EXTENSION &&
                                port.sender.session == null
                            ) {
                                certExceptions.attach(port)
                            }
                        }
                    },
                    EXTENSION_APP,
                )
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

        // The native app name the extension's scripts and pages send their messages to.
        const val EXTENSION_APP = "linkdesk"
        const val SAVE_DELAY_MS = 1000L
    }
}
