package dev.rajab.linkdesk.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.rajab.linkdesk.display.FrameSink
import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.display.SwitchableSink
import dev.rajab.linkdesk.screen.VirtualScreen
import dev.rajab.linkdesk.screen.WindowInput
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebResponse
import java.io.Closeable

/** A window's tabs in order and which one is selected (-1 only while it has none). */
data class WindowTabs(val tabs: List<BrowserSession>, val selected: Int) {
    val selectedTab: BrowserSession? get() = tabs.getOrNull(selected)
}

/**
 * One browser window: its tabs, and the virtual screen that shows it with its own pointer. Only
 * the selected tab of the window on the monitor is active; Gecko stops drawing the others and
 * slows their timers. Each window has its own screen so it can later have its own monitor.
 * A private window ([isPrivate]) holds only private tabs and saves nothing (see [PrivateBrowsing]):
 * its closed tabs and zoom levels live in memory and go with it.
 *
 * Threading: main thread.
 */
class TabbedWindow(
    private val context: Context,
    private val runtime: GeckoRuntime,
    /** Stable while LinkDesk runs; names the window to the desk. */
    val id: Int,
    size: FrameSize,
    maxFps: Int,
    private val controller: Controller,
    restored: SavedWindow? = null,
    override val isPrivate: Boolean = false,
) : BrowserSession.Host, Closeable {
    interface Controller {
        /** Opens a new window where [from] is shown, with [url] or the home page; a private one if [private]. */
        fun newWindow(from: TabbedWindow, url: String?, private: Boolean)

        fun closeWindow(window: TabbedWindow)

        /** Shows the window [offset] places away from [from] where [from] is shown, wrapping around. */
        fun switchWindow(from: TabbedWindow, offset: Int)

        /** A tab's address, title or state changed, or tabs were added, closed or switched. */
        fun onChanged()

        /** LinkDesk's built-in extension, once installed. */
        val extension: WebExtension?

        /** The extensions from addons.mozilla.org, uBlock Origin among them. */
        val extensions: Extensions

        /** One of [window]'s extension buttons was clicked: its tab becomes the one extensions act on. */
        fun onExtensionButton(window: TabbedWindow)

        val downloads: BrowserDownloads
        val clipboard: BrowserClipboard

        /** Downloads [url], e.g. "Save image", as if from [referrer]'s page, in a [private] window's context if so. */
        fun saveUrl(url: String, referrer: String?, private: Boolean)

        fun zoomFor(site: String): Float

        fun setZoom(site: String, zoom: Float)

        /** The bookmarks and history, shared by every window. */
        val places: Places

        /** Whether the address of the link under the pointer shows at the bottom of the page. */
        val showLinkAddresses: StateFlow<Boolean>

        /** How tall the pointer is drawn, in screen pixels. */
        val pointerHeightPx: Int

        fun onPlacesRequest(request: JSONObject, private: Boolean): GeckoResult<Any>
    }

    private val tabList = TabList<BrowserSession>()
    private val _tabs = MutableStateFlow(WindowTabs(emptyList(), -1))
    val tabs: StateFlow<WindowTabs> = _tabs.asStateFlow()

    // "2/3" while there are several windows, shown in the tab strip.
    private val _label = MutableStateFlow<String?>(null)
    val label: StateFlow<String?> = _label.asStateFlow()

    // Recently closed tabs and where they were, newest last, for Ctrl+Shift+T.
    private val closedTabs = ArrayDeque<Pair<Int, SavedTab>>()

    // Where this window's frames go: the screen it is on, or nowhere while it is hidden.
    private val output = SwitchableSink()

    // Paused until shown, so a new window never draws over the one on the monitor.
    val screen = VirtualScreen(context, output, size).apply {
        this.maxFps = maxFps
        setPaused(true)
        setCursorHeight(controller.pointerHeightPx)
    }
    private val view = BrowserWindow(context, screen.display, this)
    val input = WindowInput(screen) { view.window?.decorView }

    // Whether this window is on the monitor and someone can see it.
    private var shown = false

    // Whether extensions act on this window's selected tab: it is the focused window, or was last.
    private var extensionFocus = false

    private val mainHandler = Handler(Looper.getMainLooper())

    init {
        view.show()
        restored?.tabs?.forEach { addTab(BrowserSession(runtime, this, it), select = false) }
        if (tabList.size > 0) tabList.select(restored?.selected?.coerceIn(0, tabList.size - 1) ?: 0)
        applySelection()
    }

    val selectedTab: BrowserSession? get() = tabList.selected

    fun setLabel(text: String?) {
        _label.value = text
    }

    /** Sends this window's frames to [sink], or nowhere if null. */
    fun setOutput(sink: FrameSink?) {
        output.target = sink
    }

    /** Called on every desk pass, so only a change from hidden to shown recovers a crashed page. */
    fun setShown(isShown: Boolean) {
        val wasShown = shown
        shown = isShown
        // Its link bubble goes with the window, and does not come back with it.
        if (!isShown && wasShown) selectedTab?.clearHoverLink()
        // A page whose process went while out of sight comes back when seen.
        if (isShown && !wasShown) selectedTab?.takeIf { it.isCrashed }?.ensureOpen()
        // An extension popup left on a window nobody sees would only swallow the next click.
        if (!isShown && wasShown) view.closeExtensionPopup()
        applyActivity()
    }

    /** Makes this window's selected tab the one extensions act on (e.g. uBlock Origin's popup shows its page), or not. */
    fun setExtensionFocus(focused: Boolean) {
        if (focused == extensionFocus) return
        extensionFocus = focused
        applyActivity()
    }

    /** Opens a new tab, by default the home page with the address bar ready for typing. */
    fun newTab(url: String? = null) {
        val tab = BrowserSession(runtime, this)
        addTab(tab, select = true)
        applySelection()
        if (url == null) {
            tab.goHome()
            view.focusAddress()
        } else {
            tab.load(url)
        }
        controller.onChanged()
    }

    /** Loads [text] (a URL, host or search) in the selected tab, or a new one if there is none. */
    fun open(text: String) {
        val uri = UrlInput.toUri(text) ?: return
        selectedTab?.load(uri) ?: newTab(uri)
    }

    fun closeTab(tab: BrowserSession? = selectedTab) {
        tab ?: return
        val index = tabList.remove(tab)
        if (index < 0) return
        closedTabs.addLast(index to tab.toSaved())
        if (closedTabs.size > MAX_CLOSED_TABS) closedTabs.removeFirst()
        view.onTabClosing(tab)
        tab.close()
        if (tabList.size == 0) {
            // The window goes with its last tab, unless it is the only one; that gets a new tab.
            controller.closeWindow(this)
        } else {
            applySelection()
            controller.onChanged()
        }
    }

    fun reopenClosedTab() {
        val (index, saved) = closedTabs.removeLastOrNull() ?: return
        addTab(BrowserSession(runtime, this, saved), select = true, index = index)
        applySelection()
        controller.onChanged()
    }

    /** Closes every tab, keeping them for Ctrl+Shift+T, e.g. when the only window is closed. */
    fun closeAllTabs() {
        // From the last tab, so reopening them one by one puts each back where it was.
        for (tab in tabList.tabs.asReversed()) {
            closedTabs.addLast(tabList.indexOf(tab) to tab.toSaved())
            tabList.remove(tab)
            view.onTabClosing(tab)
            tab.close()
        }
        while (closedTabs.size > MAX_CLOSED_TABS) closedTabs.removeFirst()
        applySelection()
    }

    fun selectTab(index: Int) = changeSelection { tabList.select(index) }

    fun selectRelative(offset: Int) = changeSelection { tabList.selectRelative(offset) }

    fun selectNumber(number: Int) = changeSelection { tabList.selectNumber(number) }

    /** Opens a new window, a private one if [private] (Ctrl+N opens a normal one, as in Firefox). */
    fun newWindow(url: String? = null, private: Boolean = false) = controller.newWindow(this, url, private)

    /** Where the pointer is on this window's screen, for placing the right-click menu. */
    fun pointer(): Pair<Float, Float> = input.pointerX to input.pointerY

    /** Opens [url] in a new tab right after [opener], in the background unless [foreground]. */
    fun openInNewTab(opener: BrowserSession, url: String, foreground: Boolean) = onOpenInNewTab(opener, url, foreground)

    val downloads: BrowserDownloads get() = controller.downloads
    val clipboard: BrowserClipboard get() = controller.clipboard

    fun saveUrl(url: String, referrer: String?) = controller.saveUrl(url, referrer, isPrivate)

    fun closeWindow() = controller.closeWindow(this)

    fun switchWindow(offset: Int) = controller.switchWindow(this, offset)

    /** A dialog is about to show for [session]'s page: switch to its tab, as desktop browsers do. */
    fun showDialogFor(session: GeckoSession) {
        val index = tabList.tabs.indexOfFirst { it.session === session }
        if (index >= 0 && index != tabList.selectedIndex) selectTab(index)
    }

    fun toSaved() = SavedWindow(tabList.tabs.map { it.toSaved() }, tabList.selectedIndex.coerceAtLeast(0))

    fun resize(size: FrameSize) {
        screen.resize(size)
        input.resize(size)
    }

    fun debugSummary(): String {
        val open = tabList.tabs.count { it.isOpen }
        return "tabs=${tabList.size} open=$open selected=${tabList.selectedIndex} shown=$shown | " +
            "${screen.debugSummary()} | keys=${input.keysDelivered} handled=${input.keysHandled} | ${view.debugSummary()}"
    }

    override fun onNewTab(opener: BrowserSession): BrowserSession {
        val tab = BrowserSession(runtime, this, openedByGecko = true)
        addTab(tab, opener = opener, select = true)
        applySelection()
        controller.onChanged()
        activateWhenOpen(tab)
        return tab
    }

    // GeckoView opens a session a page asked for only after it is returned; until then the
    // tab is skipped when tabs are marked active, so extensions would keep the opener as theirs.
    private fun activateWhenOpen(tab: BrowserSession, attempts: Int = OPEN_CHECKS) {
        mainHandler.postDelayed({
            when {
                tab.isOpen -> if (tab === tabList.selected) applyActivity()
                attempts > 1 && tab in tabList.tabs -> activateWhenOpen(tab, attempts - 1)
            }
        }, OPEN_CHECK_MS)
    }

    override fun onChanged(tab: BrowserSession) {
        view.onTabChanged(tab)
        controller.onChanged()
    }

    override fun onOpenInNewTab(opener: BrowserSession, url: String, foreground: Boolean) {
        if (tabList.indexOf(opener) < 0) return
        val tab = BrowserSession(runtime, this)
        addTab(tab, opener = opener, select = foreground)
        tab.loadFrom(opener, url)
        applySelection()
        controller.onChanged()
    }

    override fun onContextMenu(tab: BrowserSession, element: GeckoSession.ContentDelegate.ContextElement) {
        if (tab === tabList.selected) view.showContextMenu(tab, element)
    }

    override fun onPageMenu(tab: BrowserSession, selection: String, editable: Boolean) {
        if (tab === tabList.selected) view.showContextMenu(tab, element = null, selection = selection, editable = editable)
    }

    override fun onDownload(response: WebResponse) {
        val type = response.headers.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value
        if (ExtensionFiles.isExtension(type, response.uri)) {
            // "Add to Firefox", or a link to an extension: offered for installing, not saved.
            runCatching { response.body?.close() }
            controller.extensions.install(response.uri)
        } else {
            controller.downloads.save(response, isPrivate)
        }
    }

    // A private window's zoom levels, in memory only; it starts from those saved.
    private val privateZoom = mutableMapOf<String, Float>()

    override fun zoomFor(site: String): Float = privateZoom[site] ?: controller.zoomFor(site)

    override fun setZoom(site: String, zoom: Float) {
        if (PrivateBrowsing.keeps(PrivateBrowsing.Kept.ZOOM, isPrivate)) controller.setZoom(site, zoom) else privateZoom[site] = zoom
    }

    override fun onCopied(text: String) = controller.clipboard.onCopiedInPage(text)

    override val places: Places get() = controller.places

    val showLinkAddresses: StateFlow<Boolean> get() = controller.showLinkAddresses

    override fun onPlacesRequest(request: JSONObject, private: Boolean): GeckoResult<Any> = controller.onPlacesRequest(request, private)

    /** Shows the browser's page [name] (bookmarks, history): this window's tab already showing it, or a new one. */
    fun openOwnPage(name: String) {
        val url = BrowserHome.page(name) ?: return
        val index = tabList.tabs.indexOfFirst { it.page.value.url.substringBefore('#').substringBefore('?') == url }
        if (index >= 0) selectTab(index) else newTab(url)
    }

    override fun onPointerIconChange(tab: BrowserSession) {
        if (tab === tabList.selected) input.refreshCursor()
    }

    override fun onCloseRequest(tab: BrowserSession) {
        if (tabList.indexOf(tab) >= 0) closeTab(tab)
    }

    override fun onProcessGone(tab: BrowserSession) {
        val now = SystemClock.elapsedRealtime()
        val onScreen = shown && tab === tabList.selected
        if (!CrashRecovery.shouldReopen(onScreen, tab.lastAutoReopenMs, now)) return
        tab.lastAutoReopenMs = now
        // Once GeckoView is done with the closed session.
        mainHandler.post { if (tab === tabList.selected && tab.isCrashed) tab.ensureOpen() }
    }

    // The page view lets go of the dead session first, as switching tabs does: a session reopened
    // while still in the view stays blank.
    override fun onReopening(tab: BrowserSession) {
        if (view.isShowing(tab)) view.showTab(null)
    }

    override fun onReopened(tab: BrowserSession) {
        if (tab !== tabList.selected) return
        view.showTab(tab)
        input.refreshCursor()
        applyActivity()
    }

    /** The built-in extension was installed: every tab takes its requests, and gets its home page. */
    fun attach(extension: WebExtension) = tabList.tabs.forEach {
        it.attach(extension)
        it.upgradeHome()
    }

    /** An extension is installed and on: every tab follows its toolbar buttons. */
    fun attachExtension(extension: WebExtension) {
        if (runsHere(extension)) tabList.tabs.forEach { it.attachExtension(extension) } else detachExtension(extension)
    }

    /** Whether [extension] runs in this window: in a private one, only if allowed in private windows. */
    fun runsHere(extension: WebExtension): Boolean = !isPrivate || extension.metaData.allowedInPrivateBrowsing

    fun detachExtension(extension: WebExtension) = tabList.tabs.forEach { it.detachExtension(extension) }

    val extensions: Extensions get() = controller.extensions

    /** One of this window's extension buttons: extensions act on its tab, and its popup opens here. */
    fun clickExtension(id: String, action: WebExtension.Action) {
        controller.onExtensionButton(this)
        controller.extensions.click(id, action)
    }

    /** Asks about an extension's permissions in this window. */
    fun askExtension(request: Extensions.PermissionRequest): GeckoResult<Boolean> = view.askExtension(request)

    fun showExtensionInstallFailed(name: String?, code: Int) = view.showExtensionInstallFailed(name, code)

    /** A tab for an extension to open: a new, unopened session that GeckoView opens and loads. */
    fun newTabForExtension(select: Boolean): GeckoSession {
        val tab = BrowserSession(runtime, this, openedByGecko = true)
        addTab(tab, opener = selectedTab, select = select)
        applySelection()
        controller.onChanged()
        if (select) activateWhenOpen(tab)
        return tab.session
    }

    /** Shows an extension's popup over this window's page; false if the window is not ready for it. */
    fun showExtensionPopup(popup: GeckoSession): Boolean = view.showExtensionPopup(popup)

    fun closeExtensionPopup() = view.closeExtensionPopup()

    val isExtensionPopupShowing: Boolean get() = view.isPopupShowing

    override fun close() {
        mainHandler.removeCallbacksAndMessages(null)
        // GeckoView, an extension install or an update check would otherwise wait for ever.
        view.cancelDialogs()
        view.dismiss()
        // Every session closes: once a private window's last one does, Gecko drops its data.
        tabList.tabs.forEach(BrowserSession::close)
        closedTabs.clear()
        privateZoom.clear()
        screen.close()
    }

    private fun addTab(tab: BrowserSession, opener: BrowserSession? = null, select: Boolean, index: Int? = null) {
        view.attach(tab)
        controller.extension?.let(tab::attach)
        controller.extensions.enabledExtensions().filter(::runsHere).forEach(tab::attachExtension)
        tabList.add(tab, opener, select, index)
    }

    private fun changeSelection(change: () -> Unit) {
        val before = tabList.selected
        change()
        if (tabList.selected === before) return
        applySelection()
        controller.onChanged()
    }

    private fun applySelection() {
        tabList.selected?.ensureOpen()
        _tabs.value = WindowTabs(tabList.tabs, tabList.selectedIndex)
        view.showTab(tabList.selected)
        input.refreshCursor()
        applyActivity()
    }

    private fun applyActivity() {
        screen.setPaused(!shown)
        val selected = tabList.selected
        for (tab in tabList.tabs) {
            if (!tab.isOpen) continue
            val active = shown && tab === selected
            tab.session.setActive(active)
            // Extensions act on one tab: the selected one of the focused window.
            tab.setActiveForExtensions(extensionFocus && tab === selected)
            // Android keeps the shown page's process alive first when memory runs short.
            tab.session.setPriorityHint(if (active) GeckoSession.PRIORITY_HIGH else GeckoSession.PRIORITY_DEFAULT)
        }
    }

    private companion object {
        const val MAX_CLOSED_TABS = 10
        const val OPEN_CHECKS = 20
        const val OPEN_CHECK_MS = 50L
    }
}
