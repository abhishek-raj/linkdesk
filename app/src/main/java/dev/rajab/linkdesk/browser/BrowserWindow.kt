package dev.rajab.linkdesk.browser

import android.app.Presentation
import android.content.Context
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import dev.rajab.linkdesk.screen.WindowPointer
import android.util.Log
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import dev.rajab.linkdesk.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.Image
import org.mozilla.geckoview.WebExtension
import java.util.WeakHashMap

/**
 * A browser window as shown on the monitor: the tab strip and toolbar, a find bar, the selected
 * tab's page, and a layer on top for the page's dialogs. It is a window on its [TabbedWindow]'s
 * virtual screen, so Android lays it out, draws it and routes the injected mouse and keyboard to
 * whichever of its views is under the pointer or focused. Dialogs must be views inside this
 * window, not separate windows, or the injected input would not reach them.
 *
 * Threading: main thread.
 */
class BrowserWindow(
    context: Context,
    display: Display,
    private val owner: TabbedWindow,
) : Presentation(context, display, android.R.style.Theme_Material_NoActionBar) {
    private lateinit var back: ImageButton
    private lateinit var forward: ImageButton
    private lateinit var address: EditText
    private lateinit var star: ImageButton
    private lateinit var suggestions: AddressSuggestions

    // While the app, not the user, changes the address text: no suggestions for that.
    private var settingAddress = false
    private var suggestionRequest = 0

    // The address the star shows the bookmark state of, and whether it is bookmarked.
    private var starUrl: String? = null
    private var starred = false
    private lateinit var page: GeckoView

    // The tab strip, toolbar row and loading bar; hidden together in fullscreen.
    private lateinit var toolbar: LinearLayout
    private lateinit var tabStrip: TabStrip
    private lateinit var progress: ProgressBar
    private lateinit var findBar: FindBar

    // Zoom level beside the address (hidden at 100%) and the downloads line under the toolbar.
    private lateinit var zoomLabel: TextView
    private lateinit var downloadBar: TextView
    private lateinit var contextMenu: ContextMenu
    private val hideDownloadBar = Runnable { if (::downloadBar.isInitialized) downloadBar.visibility = View.GONE }

    // Extensions' toolbar buttons (and the overflow menu's), and the popup of one of them.
    private lateinit var extensionBar: LinearLayout
    private var extensionButtons: List<ExtensionButton> = emptyList()
    private val extensionIcons = WeakHashMap<Image, Bitmap>()
    private var extensionsJob: Job? = null
    private lateinit var popupLayer: FrameLayout
    private lateinit var popupView: GeckoView
    private var popup: GeckoSession? = null

    val isPopupShowing: Boolean get() = popup != null

    // The address of the link under the pointer, at the page's bottom left (or right, when the
    // pointer is there), and what decides it.
    private lateinit var linkBubble: TextView
    private var hoverLinks = LinkReports.Links()
    private var showLinkAddresses = true
    private var pointerInPage = true
    private var linkShown: String? = null
    private var linkShownWidth = 0
    private val hideLinkBubble = Runnable {
        if (::linkBubble.isInitialized) linkBubble.visibility = View.GONE
        linkShown = null
    }

    // Where the page's dialogs are shown, above the page.
    private lateinit var dialogLayer: FrameLayout
    private lateinit var prompts: PromptHost

    // Site permissions. Only playing DRM-controlled content is asked for, on the monitor; every
    // other request (camera, location, notifications...) is refused, as GeckoView does without a
    // delegate.
    private val permissions = object : GeckoSession.PermissionDelegate {
        // A tab's requests for a site while it is being asked share the answer: players ask
        // several times. Each tab gets its own question, which goes if the tab leaves the site.
        private val pending = mutableMapOf<Pair<GeckoSession, String>, MutableList<GeckoResult<Int>>>()

        override fun onContentPermissionRequest(
            session: GeckoSession,
            perm: GeckoSession.PermissionDelegate.ContentPermission,
        ): GeckoResult<Int>? {
            if (perm.permission != GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS) return null
            val allow = GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
            // Private windows remember no answer: asked each time.
            if (perm.value == allow && !session.settings.usePrivateMode) return GeckoResult.fromValue(allow)
            val site = session to runCatching { Uri.parse(perm.uri).let { "${it.scheme}://${it.host}" } }.getOrDefault(perm.uri)
            val result = GeckoResult<Int>()
            pending[site]?.let { waiting ->
                waiting += result
                return result
            }
            pending[site] = mutableListOf(result)
            prompts.askDrm(session, perm.uri).accept { answer ->
                pending.remove(site)?.forEach { it.complete(answer ?: GeckoSession.PermissionDelegate.ContentPermission.VALUE_PROMPT) }
            }
            return result
        }
    }
    private var scope: CoroutineScope? = null
    private var tabJob: Job? = null

    // The tab shown in this window.
    private var tab: BrowserSession? = null

    // F11, as on desktop browsers: hides the toolbar until pressed again.
    private var toolbarHidden = false

    // For diagnostics: function keys that reached this window and shortcuts handled. Function
    // keys and shortcuts are not typed text, so recording them reveals nothing typed.
    private val functionKeysSeen = linkedMapOf<String, Int>()
    private val shortcutsHandled = linkedMapOf<String, Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Esc and Back must reach the page, not close the browser.
        setCancelable(false)
        // Input arrives only through WindowInput; never take the phone's keyboard focus.
        window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)

        back = iconButton(context, R.drawable.ic_browser_back) { tab?.goBack() }
        forward = iconButton(context, R.drawable.ic_browser_forward) { tab?.goForward() }
        val reload = iconButton(context, R.drawable.ic_browser_reload) { tab?.reload() }
        address = BrowserEditText(context).apply {
            isSingleLine = true
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setSelectAllOnFocus(true)
            showSoftInputOnFocus = false
            hint = context.getString(R.string.browser_address_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, BrowserStyle.TEXT_PX)
            setOnEditorActionListener { _, _, event ->
                if (event == null || event.action == KeyEvent.ACTION_DOWN) {
                    suggestions.hide()
                    owner.open(text.toString())
                    focusPage()
                }
                true
            }
            addTextChangedListener(
                object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

                    override fun afterTextChanged(s: Editable?) = suggest(s?.toString().orEmpty())
                },
            )
            setOnFocusChangeListener { _, focused -> if (!focused) suggestions.hide() }
        }
        star = iconButton(context, R.drawable.ic_browser_star_border) { toggleBookmark() }.apply {
            contentDescription = context.getString(R.string.bookmark_add)
            tooltipText = context.getString(R.string.bookmark_add)
        }
        val library = iconButton(context, R.drawable.ic_browser_library) {}
        library.contentDescription = context.getString(R.string.library)
        library.tooltipText = context.getString(R.string.library)
        library.setOnClickListener { showLibraryMenu(library) }
        // Page zoom: − and +, and the level, which goes back to 100% when clicked.
        zoomLabel = zoomButton("100%") { tab?.resetZoom() }.apply { minWidth = ZOOM_LABEL_WIDTH_PX }
        val zoomOut = zoomButton("−") { tab?.zoomStep(-1) }
        val zoomIn = zoomButton("+") { tab?.zoomStep(1) }
        extensionBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(BrowserStyle.BAR_PADDING_PX, 0, BrowserStyle.BAR_PADDING_PX, 0)
            addView(back)
            addView(forward)
            addView(reload)
            addView(address, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(star)
            addView(library)
            addView(zoomOut, LinearLayout.LayoutParams(BrowserStyle.BUTTON_SIZE_PX, LinearLayout.LayoutParams.MATCH_PARENT))
            addView(zoomLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT))
            addView(zoomIn, LinearLayout.LayoutParams(BrowserStyle.BUTTON_SIZE_PX, LinearLayout.LayoutParams.MATCH_PARENT))
            addView(extensionBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT))
        }
        downloadBar = TextView(context).apply {
            setBackgroundColor(barColor)
            setTextColor(BrowserStyle.SECONDARY_TEXT_COLOR)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, BrowserStyle.SMALL_TEXT_PX)
            setPadding(BrowserStyle.BAR_PADDING_PX * 2, BrowserStyle.BAR_PADDING_PX, BrowserStyle.BAR_PADDING_PX * 2, BrowserStyle.BAR_PADDING_PX)
            isSingleLine = true
            visibility = View.GONE
        }
        tabStrip = TabStrip(
            context,
            onSelect = owner::selectTab,
            onClose = { index -> owner.tabs.value.tabs.getOrNull(index)?.let(owner::closeTab) },
            onNewTab = { owner.newTab() },
            onNewMenu = ::showNewMenu,
            onNewPrivateWindow = { owner.newWindow(private = true) },
            private = owner.isPrivate,
        )
        progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(BrowserStyle.ACCENT_COLOR)
            progressBackgroundTintList = ColorStateList.valueOf(barColor)
            // Invisible rather than gone, so the page does not move when loading starts or ends.
            visibility = View.INVISIBLE
        }
        toolbar = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(barColor)
            addView(tabStrip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, TabStrip.HEIGHT_PX))
            addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, BrowserStyle.BAR_HEIGHT_PX))
            addView(progress, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, PROGRESS_HEIGHT_PX))
        }
        findBar = FindBar(context, onClosed = ::focusPage)
        page = GeckoView(context).apply {
            isFocusable = true
            isFocusableInTouchMode = true
        }
        dialogLayer = FrameLayout(context).apply { visibility = View.GONE }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(toolbar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(findBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, BrowserStyle.BAR_HEIGHT_PX))
            addView(downloadBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(page, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        val menuLayer = FrameLayout(context)
        contextMenu = ContextMenu(context, menuLayer, onClosed = ::focusPage)
        val suggestionLayer = FrameLayout(context)
        suggestions = AddressSuggestions(context, suggestionLayer) { url ->
            owner.open(url)
            focusPage()
        }
        // A texture rather than a surface, so it shows above the page, which is a surface.
        popupView = GeckoView(context).apply {
            setViewBackend(GeckoView.BACKEND_TEXTURE_VIEW)
            isFocusable = true
            isFocusableInTouchMode = true
            background = GradientDrawable().apply { setColor(BrowserStyle.BAR_COLOR) }
            elevation = POPUP_ELEVATION_PX
        }
        popupLayer = FrameLayout(context).apply {
            visibility = View.GONE
            // A click beside the popup closes it, as on desktop browsers.
            setOnClickListener { closeExtensionPopup() }
            addView(popupView, FrameLayout.LayoutParams(POPUP_WIDTH_PX, POPUP_HEIGHT_PX, Gravity.TOP or Gravity.END))
        }
        linkBubble = TextView(context).apply {
            setTextColor(BrowserStyle.SECONDARY_TEXT_COLOR)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, BrowserStyle.SMALL_TEXT_PX)
            background = GradientDrawable().apply {
                setColor(BrowserStyle.BAR_COLOR)
                cornerRadius = LINK_CORNER_PX
                setStroke(1, LINK_BORDER_COLOR)
            }
            setPadding(LINK_PADDING_PX * 2, LINK_PADDING_PX, LINK_PADDING_PX * 2, LINK_PADDING_PX)
            isSingleLine = true
            // Only if LinkStatus.fit could not make it fit.
            ellipsize = TextUtils.TruncateAt.END
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.GONE
        }
        setContentView(
            FrameLayout(context).apply {
                addView(column)
                addView(
                    linkBubble,
                    FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
                        setMargins(LINK_MARGIN_PX, LINK_MARGIN_PX, LINK_MARGIN_PX, LINK_MARGIN_PX)
                    },
                )
                addView(suggestionLayer)
                addView(menuLayer)
                addView(popupLayer)
                addView(dialogLayer)
            },
        )
        prompts = PromptHost(
            context,
            dialogLayer,
            currentUrl = { tab?.page?.value?.url.orEmpty() },
            onClosed = ::focusPage,
            onShowing = { session ->
                // A dialog takes over from an open right-click menu.
                if (::contextMenu.isInitialized) contextMenu.close()
                owner.showDialogFor(session)
            },
        )
        focusPage()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onStart() {
        super.onStart()
        scope = MainScope().apply {
            launch {
                // Every tab's title, so the strip follows them all, not only the shown one.
                combine(owner.tabs, owner.label) { tabs, label -> tabs to label }
                    .flatMapLatest { (window, label) ->
                        val titles = window.tabs.map { tab -> tab.page.map(::stripLabel).distinctUntilChanged() }
                        if (titles.isEmpty()) {
                            flowOf(Triple(emptyList(), window.selected, label))
                        } else {
                            combine(titles) { Triple(it.toList(), window.selected, label) }
                        }
                    }
                    .collect { (labels, selected, label) -> tabStrip.update(labels, selected, label) }
            }
            // A private window's downloads show only in private windows.
            launch { owner.downloads.downloads.collect { showDownloads(BrowserDownloads.visibleTo(it, owner.isPrivate)) } }
            launch {
                owner.showLinkAddresses.collect {
                    showLinkAddresses = it
                    updateLinkBubble()
                }
            }
            launch { owner.input.position.collect(::onPointer) }
            launch {
                owner.places.bookmarksChanged.collect {
                    starUrl = null
                    updateStar()
                }
            }
        }
        observeTab()
    }

    // Set once the virtual display is gone; only then may the window be cancelled.
    private var displayRemoved = false

    override fun onDisplayRemoved() {
        displayRemoved = true
        super.onDisplayRemoved()
    }

    // Before Android 12, Presentation cancels itself whenever its display's size changes, which
    // LinkDesk does whenever a window moves to a monitor of another size. The window follows the
    // new size instead; LinkDesk closes it with dismiss().
    override fun cancel() {
        if (displayRemoved) super.cancel()
    }

    override fun onStop() {
        closeExtensionPopup()
        hideLinkBubbleNow()
        extensionsJob = null
        scope?.cancel()
        scope = null
        tabJob = null
        owner.tabs.value.tabs.forEach {
            if (it.session.promptDelegate === prompts) it.session.promptDelegate = null
            if (it.session.permissionDelegate === permissions) it.session.permissionDelegate = null
        }
        super.onStop()
    }

    /** [tab] is closing: questions it asked are withdrawn. */
    fun onTabClosing(tab: BrowserSession) {
        if (::prompts.isInitialized) prompts.withdrawPermissionQuestions(tab.session, null)
    }

    /** [tab]'s page changed: questions for a site it left are withdrawn. */
    fun onTabChanged(tab: BrowserSession) {
        if (::prompts.isInitialized) prompts.withdrawPermissionQuestions(tab.session, tab.page.value.url)
    }

    /** A tab joined this window: its dialogs and permission questions show here. */
    fun attach(tab: BrowserSession) {
        tab.session.promptDelegate = prompts
        tab.session.permissionDelegate = permissions
    }

    fun isShowing(tab: BrowserSession): Boolean = this.tab === tab

    /**
     * Shows an extension's [session] (uBlock Origin's popup) under the toolbar's right end, above
     * the page, until a click beside it, Esc, or the popup closes itself.
     */
    fun showExtensionPopup(session: GeckoSession): Boolean {
        if (!::popupView.isInitialized) return false
        closeExtensionPopup()
        if (::contextMenu.isInitialized) contextMenu.close()
        popup = session
        val top = if (toolbar.visibility == View.VISIBLE) toolbar.height else 0
        val room = (window?.decorView?.height ?: 0) - top - POPUP_MARGIN_PX
        popupView.layoutParams = (popupView.layoutParams as FrameLayout.LayoutParams).apply {
            topMargin = top
            height = if (room > 0) minOf(POPUP_HEIGHT_PX, room) else POPUP_HEIGHT_PX
        }
        popupView.setSession(session)
        popupLayer.visibility = View.VISIBLE
        popupView.requestFocus()
        return true
    }

    fun closeExtensionPopup() {
        val session = popup ?: return
        popup = null
        popupView.releaseSession()
        popupLayer.visibility = View.GONE
        owner.extensions.onPopupClosed(session)
        focusPage()
    }

    /** Asks about an extension's permissions over this window's page. */
    fun askExtension(request: Extensions.PermissionRequest): GeckoResult<Boolean> =
        if (::prompts.isInitialized) prompts.askExtension(request) else GeckoResult.fromValue(false)

    /** Answers all dialogs as cancelled, before the window closes. */
    fun cancelDialogs() {
        if (::prompts.isInitialized) prompts.cancelAll()
    }

    fun showExtensionInstallFailed(name: String?, code: Int) {
        if (::prompts.isInitialized) prompts.showExtensionInstallFailed(name, code)
    }

    /** A toolbar button of extension [id]: its own ([page] false) or its address-bar one, as set for the tab shown. */
    private data class ExtensionButton(val id: String, val name: String, val action: WebExtension.Action, val page: Boolean, val icon: Bitmap?)

    private fun extensionButtonsFor(state: Extensions.State, tabActions: Map<String, TabActions>): List<ExtensionButton> =
        // In a private window, only extensions allowed there.
        state.installed.filter { it.enabled && (!owner.isPrivate || it.allowedInPrivate) }.flatMap { extension ->
            val forTab = tabActions[extension.id]
            val browser = merged(forTab?.browser, extension.browserAction)
            // Address-bar buttons show only where the extension shows them.
            val page = merged(forTab?.page, extension.pageAction)?.takeIf { it.enabled == true }
            listOfNotNull(
                browser?.let { ExtensionButton(extension.id, extension.name, it, page = false, icon = extension.icon) },
                page?.let { ExtensionButton(extension.id, extension.name, it, page = true, icon = extension.icon) },
            )
        }

    private fun merged(forTab: WebExtension.Action?, default: WebExtension.Action?): WebExtension.Action? =
        if (forTab != null && default != null) forTab.withDefault(default) else forTab ?: default

    private fun showExtensionButtons(buttons: List<ExtensionButton>) {
        if (!::extensionBar.isInitialized) return
        extensionButtons = buttons
        extensionBar.removeAllViews()
        val (visible, overflow) = ExtensionToolbar.split(buttons.size)
        val size = LinearLayout.LayoutParams(BrowserStyle.BUTTON_SIZE_PX + 4, LinearLayout.LayoutParams.MATCH_PARENT)
        buttons.take(visible).forEach { extensionBar.addView(extensionButtonView(it), LinearLayout.LayoutParams(size)) }
        if (overflow) {
            val more = iconButton(context, R.drawable.ic_browser_extensions) {}
            more.tooltipText = context.getString(R.string.ext_more)
            more.contentDescription = context.getString(R.string.ext_more)
            more.setOnClickListener { showExtensionMenu(more, extensionButtons.drop(visible)) }
            extensionBar.addView(more, LinearLayout.LayoutParams(size))
        }
    }

    private fun extensionButtonView(button: ExtensionButton): View {
        val action = button.action
        val icon = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        setExtensionIcon(icon, action.icon, button.icon)
        val badge = TextView(context).apply {
            setTextColor(action.badgeTextColor ?: Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, BADGE_TEXT_PX)
            background = GradientDrawable().apply {
                cornerRadius = BADGE_TEXT_PX
                setColor(action.badgeBackgroundColor ?: BADGE_COLOR)
            }
            setPadding(3, 0, 3, 0)
            isSingleLine = true
            text = action.badgeText.orEmpty()
            visibility = if (action.badgeText.isNullOrBlank()) View.GONE else View.VISIBLE
        }
        return FrameLayout(context).apply {
            val ripple = TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
            setBackgroundResource(ripple.resourceId)
            addView(icon, FrameLayout.LayoutParams(EXTENSION_ICON_PX, EXTENSION_ICON_PX, Gravity.CENTER))
            addView(
                badge,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END),
            )
            val title = action.title?.takeIf { it.isNotBlank() } ?: button.name
            tooltipText = title
            contentDescription = title
            isFocusable = false
            // Greyed out where the extension turned its button off for this page.
            isEnabled = action.enabled != false
            alpha = if (isEnabled) 1f else DISABLED_ALPHA
            setOnClickListener { owner.clickExtension(button.id, action) }
        }
    }

    private fun setExtensionIcon(view: ImageView, image: Image?, fallback: Bitmap?) {
        if (image == null) {
            view.setImageBitmap(fallback)
            return
        }
        extensionIcons[image]?.let {
            view.setImageBitmap(it)
            return
        }
        view.setImageBitmap(fallback)
        image.getBitmap(EXTENSION_ICON_BITMAP_PX).accept(
            { bitmap ->
                if (bitmap == null) return@accept
                extensionIcons[image] = bitmap
                view.setImageBitmap(bitmap)
            },
            { },
        )
    }

    /** The overflow menu: the extensions without room on the toolbar, under its button. */
    private fun showExtensionMenu(anchor: View, buttons: List<ExtensionButton>) {
        if (!::contextMenu.isInitialized || buttons.isEmpty()) return
        closeExtensionPopup()
        val items = buttons.map { button ->
            val title = button.action.title?.takeIf { it.isNotBlank() } ?: button.name
            val badge = button.action.badgeText?.takeIf { it.isNotBlank() }?.let { "  ($it)" }.orEmpty()
            ContextMenu.Item(title + badge, enabled = button.action.enabled != false) { owner.clickExtension(button.id, button.action) }
        }
        val at = IntArray(2)
        anchor.getLocationInWindow(at)
        contextMenu.show(items, at[0].toFloat(), (at[1] + anchor.height).toFloat())
    }

    /** Shows [newTab]'s page, or none. */
    fun showTab(newTab: BrowserSession?) {
        if (newTab === tab) return
        // A link under the pointer in one tab is not one in the next.
        tab?.clearHoverLink()
        newTab?.clearHoverLink()
        hoverLinks = LinkReports.Links()
        hideLinkBubbleNow()
        if (::contextMenu.isInitialized) contextMenu.close()
        closeExtensionPopup()
        findBar.close()
        tab = newTab
        findBar.finder = newTab?.session?.finder
        if (newTab != null) page.setSession(newTab.session) else page.releaseSession()
        page.pointerIcon = newTab?.pointerIcon
        suggestions.hide()
        setAddress(BrowserHome.displayed(newTab?.page?.value?.url.orEmpty()))
        updateStar()
        observeTab()
        focusPage()
    }

    // The key event handled last, to drop the same event arriving a second time.
    private var lastKey: KeyEvent? = null
    var duplicateKeys = 0
        private set

    @Suppress("DEPRECATION") // KeyEvent.characters, for "multiple" events
    private fun isDuplicate(event: KeyEvent): Boolean {
        val last = lastKey
        lastKey = KeyEvent(event)
        return last != null && last.action == event.action && last.keyCode == event.keyCode &&
            last.downTime == event.downTime && last.eventTime == event.eventTime &&
            last.repeatCount == event.repeatCount && last.deviceId == event.deviceId &&
            last.scanCode == event.scanCode && last.metaState == event.metaState &&
            // Text typed as one "multiple" event (e.g. emoji) differs only in its characters.
            last.characters == event.characters
    }

    /** Browser shortcuts as on desktop browsers, handled before the page sees the key. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Each key once, however it arrives: a press reaching the window twice would type twice.
        if (isDuplicate(event)) {
            duplicateKeys++
            Log.w(TAG, "Dropped a repeated delivery of ${KeyEvent.keyCodeToString(event.keyCode)}", Throwable("delivered from"))
            return true
        }
        // An open dialog or menu takes the keyboard; shortcuts and the page wait until it closes.
        if (::contextMenu.isInitialized && contextMenu.isShowing) return contextMenu.onKey(event)
        if (::suggestions.isInitialized && address.hasFocus() && suggestions.onKey(event)) return true
        // The popup takes the keyboard; Esc closes it.
        if (popup != null) {
            if (event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                if (event.action == KeyEvent.ACTION_UP) closeExtensionPopup()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        if (::prompts.isInitialized) {
            if (prompts.swallowsRelease(event)) return true
            if (prompts.isShowing) return prompts.onKey(event) || super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (isFunctionKey(event.keyCode)) functionKeysSeen.merge(KeyEvent.keyCodeToString(event.keyCode), 1, Int::plus)
            if (handleShortcut(event)) {
                shortcutsHandled.merge(KeyEvent.keyCodeToString(event.keyCode), 1, Int::plus)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    fun debugSummary(): String {
        val toolbarState = if (::toolbar.isInitialized) {
            if (toolbar.visibility == View.VISIBLE) "shown" else "hidden"
        } else {
            "not created"
        }
        // A private window's address, title and errors stay out of reports: only plain flags.
        val page = tab?.page?.value
        val pageText = if (owner.isPrivate) {
            page?.let { "<private> loading=${it.loading} crashed=${it.crashed} fullScreen=${it.fullScreen}" } ?: "<private> none"
        } else {
            page.toString()
        }
        return "window: ${if (owner.isPrivate) "private, " else ""}toolbar $toolbarState, duplicate keys $duplicateKeys (F11 hidden=$toolbarHidden, page fullscreen=" +
            "${page?.fullScreen}) | function keys $functionKeysSeen | shortcuts $shortcutsHandled" +
            " | page=$pageText"
    }

    /** Gives keyboard focus back to the page, e.g. after a dialog closes. */
    fun focusPage() {
        if (::suggestions.isInitialized) suggestions.hide()
        page.requestFocus()
    }

    private fun setAddress(text: String) {
        settingAddress = true
        address.setText(text)
        settingAddress = false
    }

    // What the user typed: matching bookmarks and history, newest answer only.
    private fun suggest(text: String) {
        if (settingAddress || !address.hasFocus()) return
        val request = ++suggestionRequest
        if (text.isBlank()) return suggestions.hide()
        owner.places.suggest(text) { found ->
            if (request == suggestionRequest && address.hasFocus()) suggestions.show(found, address)
        }
    }

    // The pointer moved: off the page (onto the toolbar, another monitor or a terminal), its
    // link is gone; over the bubble, the bubble moves aside.
    private fun onPointer(position: WindowPointer) {
        if (!::page.isInitialized) return
        val at = IntArray(2)
        page.getLocationInWindow(at)
        val inPage = position.shown && position.x >= at[0] && position.x < at[0] + page.width && position.y >= at[1] && position.y < at[1] + page.height
        if (!inPage && pointerInPage) tab?.clearHoverLink(LinkReports.Source.POINTER)
        pointerInPage = inPage
        updateLinkBubble()
    }

    // Shows the link under the pointer at once; hides it a moment after, so moving from link
    // to link does not flicker.
    private fun updateLinkBubble() {
        if (!::linkBubble.isInitialized) return
        // While the pointer is on the page, only the link under it: a focused link, which a
        // frame's script can cause, must not stand in for it.
        val url = hoverLinks.shown(pointerInPage)?.takeIf { showLinkAddresses && page.width > 0 }
        if (url == null) {
            if (linkBubble.visibility == View.VISIBLE) {
                linkBubble.removeCallbacks(hideLinkBubble)
                linkBubble.postDelayed(hideLinkBubble, LINK_HIDE_DELAY_MS)
            }
            return
        }
        linkBubble.removeCallbacks(hideLinkBubble)
        if (url != linkShown || page.width != linkShownWidth) {
            linkShown = url
            linkShownWidth = page.width
            val maxWidth = (page.width * LINK_MAX_WIDTH_FRACTION).toInt()
            linkBubble.maxWidth = maxWidth
            linkBubble.text = linkText(url, (maxWidth - linkBubble.paddingLeft - linkBubble.paddingRight).toFloat())
            linkBubble.measure(
                View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
        }
        linkBubble.visibility = View.VISIBLE
        placeLinkBubble()
    }

    private fun hideLinkBubbleNow() {
        if (!::linkBubble.isInitialized) return
        linkBubble.removeCallbacks(hideLinkBubble)
        hideLinkBubble.run()
    }

    /** [url] fitted to [maxWidth] pixels: the site's own name bold and bright, the host bright, the rest dim. */
    private fun linkText(url: String, maxWidth: Float): CharSequence {
        val regular = linkBubble.paint
        val bold = TextPaint(regular).apply { typeface = Typeface.create(regular.typeface, Typeface.BOLD) }
        val parts = LinkStatus.fit(LinkStatus.parts(url), maxWidth) { text, strong -> (if (strong) bold else regular).measureText(text) }
        return SpannableStringBuilder().apply {
            for (part in parts) {
                val start = length
                append(part.text)
                when (part.kind) {
                    LinkStatus.Kind.DOMAIN -> {
                        setSpan(StyleSpan(Typeface.BOLD), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        setSpan(ForegroundColorSpan(Color.WHITE), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    LinkStatus.Kind.SUBDOMAIN, LinkStatus.Kind.PORT, LinkStatus.Kind.OTHER ->
                        setSpan(ForegroundColorSpan(Color.WHITE), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    else -> Unit
                }
            }
        }
    }

    // Bottom left, or bottom right while the pointer is where it would be on the left.
    private fun placeLinkBubble() {
        val params = linkBubble.layoutParams as FrameLayout.LayoutParams
        val position = owner.input.position.value
        val at = IntArray(2)
        page.getLocationInWindow(at)
        val width = linkBubble.measuredWidth + 2 * LINK_MARGIN_PX
        val height = linkBubble.measuredHeight + 2 * LINK_MARGIN_PX
        val bottom = at[1] + page.height
        val overLeft = position.shown && position.x < at[0] + width && position.y >= bottom - height
        val gravity = Gravity.BOTTOM or (if (overLeft) Gravity.END else Gravity.START)
        if (params.gravity != gravity) {
            params.gravity = gravity
            linkBubble.layoutParams = params
        }
    }

    /** Ctrl+D and the star: bookmarks the page shown, or removes its bookmark. */
    private fun toggleBookmark() {
        val shown = tab ?: return
        val state = shown.page.value
        if (!VisitFilter.isWeb(state.url)) return
        owner.places.toggleBookmark(state.url, state.title) { bookmarked ->
            if (tab?.page?.value?.url == state.url) showStar(state.url, bookmarked)
        }
    }

    // Filled while the page shown is bookmarked; greyed out on pages that cannot be.
    private fun updateStar() {
        if (!::star.isInitialized) return
        val url = tab?.page?.value?.url.orEmpty()
        if (url == starUrl) return
        starUrl = url
        if (!VisitFilter.isWeb(url)) return showStar(url, bookmarked = false, enabled = false)
        owner.places.isBookmarked(url) { bookmarked -> if (starUrl == url) showStar(url, bookmarked) }
    }

    private fun showStar(url: String, bookmarked: Boolean, enabled: Boolean = true) {
        starUrl = url
        starred = bookmarked
        star.isEnabled = enabled
        star.setImageResource(if (bookmarked) R.drawable.ic_browser_star else R.drawable.ic_browser_star_border)
        star.imageTintList = if (bookmarked) ColorStateList.valueOf(BrowserStyle.ACCENT_COLOR) else iconTint()
        val label = context.getString(if (bookmarked) R.string.bookmark_remove else R.string.bookmark_add)
        star.contentDescription = label
        star.tooltipText = label
    }

    private fun iconTint() = ColorStateList(
        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
        intArrayOf(BrowserStyle.DISABLED_ICON_COLOR, Color.WHITE),
    )

    /** The library button: bookmark this page, the bookmarks, the history. */
    // The toolbar's colour: purple in a private window.
    private val barColor: Int get() = if (owner.isPrivate) BrowserStyle.PRIVATE_BAR_COLOR else BrowserStyle.BAR_COLOR

    /** A right-click on the tab strip's +: a new tab, window or private window. */
    private fun showNewMenu(anchor: View) {
        if (!::contextMenu.isInitialized) return
        closeExtensionPopup()
        val items = listOf(
            ContextMenu.Item(context.getString(R.string.menu_new_tab)) { owner.newTab() },
            ContextMenu.Item(context.getString(R.string.menu_new_window)) { owner.newWindow() },
            ContextMenu.Item(context.getString(R.string.menu_new_private_window)) { owner.newWindow(private = true) },
        )
        val at = IntArray(2)
        anchor.getLocationInWindow(at)
        contextMenu.show(items, at[0].toFloat(), (at[1] + anchor.height).toFloat())
    }

    private fun showLibraryMenu(anchor: View) {
        if (!::contextMenu.isInitialized) return
        closeExtensionPopup()
        val url = tab?.page?.value?.url.orEmpty()
        val ready = BrowserHome.pagesBase != null
        val items = listOf(
            ContextMenu.Item(context.getString(if (starred) R.string.library_unbookmark else R.string.library_bookmark), enabled = VisitFilter.isWeb(url)) { toggleBookmark() },
            null,
            ContextMenu.Item(context.getString(R.string.library_bookmarks), enabled = ready) { owner.openOwnPage(BrowserHome.BOOKMARKS) },
            ContextMenu.Item(context.getString(R.string.library_history), enabled = ready) { owner.openOwnPage(BrowserHome.HISTORY) },
            null,
            ContextMenu.Item(context.getString(R.string.menu_new_window)) { owner.newWindow() },
            ContextMenu.Item(context.getString(R.string.menu_new_private_window)) { owner.newWindow(private = true) },
        )
        val at = IntArray(2)
        anchor.getLocationInWindow(at)
        contextMenu.show(items, at[0].toFloat(), (at[1] + anchor.height).toFloat())
    }

    fun focusAddress() {
        if (tab?.page?.value?.fullScreen == true) tab?.exitFullScreen()
        if (toolbarHidden) {
            toolbarHidden = false
            updateToolbarVisibility()
        }
        address.requestFocus()
        address.selectAll()
    }

    private fun observeTab() {
        tabJob?.cancel()
        extensionsJob?.cancel()
        extensionsJob = scope?.launch {
            combine(owner.extensions.state, tab?.extensionActions ?: flowOf(emptyMap())) { state, tabActions ->
                extensionButtonsFor(state, tabActions)
            }.distinctUntilChanged().collect(::showExtensionButtons)
        }
        val shown = tab ?: return
        tabJob = scope?.launch {
            launch {
                shown.hoverLinks.collect {
                    hoverLinks = it
                    updateLinkBubble()
                }
            }
            shown.page.collect { state ->
                updateToolbarVisibility()
                progress.visibility = if (state.loading) View.VISIBLE else View.INVISIBLE
                progress.progress = state.progress
                zoomLabel.text = context.getString(R.string.browser_zoom_percent, Math.round(state.zoom * 100))
                back.isEnabled = state.canGoBack
                forward.isEnabled = state.canGoForward
                // Never overwrite what the user is typing.
                if (!address.hasFocus()) setAddress(BrowserHome.displayed(state.url))
                updateStar()
            }
        }
    }

    private fun stripLabel(state: PageState) = TabStrip.Label(
        title = state.title.ifBlank { BrowserHome.displayed(state.url).ifBlank { context.getString(R.string.browser_new_tab) } },
        crashed = state.crashed,
    )

    private fun isFunctionKey(keyCode: Int) =
        keyCode == KeyEvent.KEYCODE_ESCAPE || keyCode in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12

    private fun handleShortcut(event: KeyEvent): Boolean {
        val ctrl = event.isCtrlPressed
        val alt = event.isAltPressed
        val shift = event.isShiftPressed
        val key = event.keyCode
        val page = tab?.page?.value
        // A held shortcut acts once (its repeats are still kept from the page), except find-next
        // and switching tabs, which step on like on desktop browsers.
        val once = { action: () -> Unit -> if (event.repeatCount == 0) action() }
        when {
            // Windows; checked before Alt+arrows, which go back and forward.
            ctrl && alt && key == KeyEvent.KEYCODE_DPAD_LEFT -> once { owner.switchWindow(-1) }
            ctrl && alt && key == KeyEvent.KEYCODE_DPAD_RIGHT -> once { owner.switchWindow(1) }
            ctrl && !shift && key == KeyEvent.KEYCODE_N -> once { owner.newWindow() }
            ctrl && shift && key == KeyEvent.KEYCODE_P -> once { owner.newWindow(private = true) }
            ctrl && shift && key == KeyEvent.KEYCODE_W -> once { owner.closeWindow() }
            // Tabs.
            ctrl && !shift && key == KeyEvent.KEYCODE_T -> once { owner.newTab() }
            ctrl && shift && key == KeyEvent.KEYCODE_T -> once { owner.reopenClosedTab() }
            (ctrl && key == KeyEvent.KEYCODE_W) || (ctrl && key == KeyEvent.KEYCODE_F4) -> once { owner.closeTab() }
            ctrl && key == KeyEvent.KEYCODE_TAB -> owner.selectRelative(if (shift) -1 else 1)
            ctrl && key == KeyEvent.KEYCODE_PAGE_DOWN -> owner.selectRelative(1)
            ctrl && key == KeyEvent.KEYCODE_PAGE_UP -> owner.selectRelative(-1)
            ctrl && key in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> once { owner.selectNumber(key - KeyEvent.KEYCODE_0) }
            // Zoom, held to keep zooming.
            ctrl && key in ZOOM_IN_KEYS -> tab?.zoomStep(1)
            ctrl && key in ZOOM_OUT_KEYS -> tab?.zoomStep(-1)
            ctrl && (key == KeyEvent.KEYCODE_0 || key == KeyEvent.KEYCODE_NUMPAD_0) -> once { tab?.resetZoom() }
            // Copy and paste, which Android blocks for LinkDesk while another app is in front.
            ctrl && key == KeyEvent.KEYCODE_V -> {
                if (event.repeatCount == 0 && !paste()) return false
            }
            ctrl && (key == KeyEvent.KEYCODE_C || key == KeyEvent.KEYCODE_X) && focusedField() != null -> once {
                copyFromField(cut = key == KeyEvent.KEYCODE_X)
            }
            // The page.
            (ctrl && key == KeyEvent.KEYCODE_L) || (alt && key == KeyEvent.KEYCODE_D) || key == KeyEvent.KEYCODE_F6 ->
                once { focusAddress() }
            alt && key == KeyEvent.KEYCODE_DPAD_LEFT -> once { tab?.goBack() }
            alt && key == KeyEvent.KEYCODE_DPAD_RIGHT -> once { tab?.goForward() }
            alt && key == KeyEvent.KEYCODE_MOVE_HOME -> once { tab?.goHome() }
            key == KeyEvent.KEYCODE_F5 || (ctrl && key == KeyEvent.KEYCODE_R) -> once { tab?.reload() }
            ctrl && key == KeyEvent.KEYCODE_F -> once { findBar.open() }
            // Bookmarks and history.
            ctrl && !shift && key == KeyEvent.KEYCODE_D -> once { toggleBookmark() }
            ctrl && shift && key == KeyEvent.KEYCODE_O -> once { owner.openOwnPage(BrowserHome.BOOKMARKS) }
            ctrl && !shift && key == KeyEvent.KEYCODE_H -> once { owner.openOwnPage(BrowserHome.HISTORY) }
            key == KeyEvent.KEYCODE_F3 || (ctrl && key == KeyEvent.KEYCODE_G) -> findBar.findNext(backwards = shift)
            key == KeyEvent.KEYCODE_ESCAPE && findBar.isOpen -> once { findBar.close() }
            key == KeyEvent.KEYCODE_ESCAPE && page?.fullScreen == true -> once { tab?.exitFullScreen() }
            key == KeyEvent.KEYCODE_ESCAPE && address.hasFocus() -> once {
                setAddress(BrowserHome.displayed(page?.url.orEmpty()))
                focusPage()
            }
            key == KeyEvent.KEYCODE_F11 -> once {
                toolbarHidden = !toolbarHidden
                updateToolbarVisibility()
            }
            else -> return false
        }
        return true
    }

    /**
     * The right-click menu in [forTab]'s page, at the pointer: for [element] (a link, image or
     * media, as GeckoView reports), or else for the page, with [selection] selected, in a text field
     * if [editable] (as LinkDesk's extension reports).
     */
    fun showContextMenu(
        forTab: BrowserSession,
        element: GeckoSession.ContentDelegate.ContextElement?,
        selection: String? = null,
        editable: Boolean = false,
    ) {
        if (forTab !== tab || !::contextMenu.isInitialized) return
        if (::prompts.isInitialized && prompts.isShowing) return
        val page = forTab.page.value
        val items = mutableListOf<ContextMenu.Item?>()
        val link = element?.linkUri?.takeIf(::isWebAddress)
        if (link != null) {
            items += ContextMenu.Item(context.getString(R.string.menu_open_link_new_tab)) { owner.openInNewTab(forTab, link, foreground = false) }
            // From a private window, links stay private.
            items += ContextMenu.Item(context.getString(R.string.menu_open_link_new_window)) { owner.newWindow(link, private = owner.isPrivate) }
            if (!owner.isPrivate) {
                items += ContextMenu.Item(context.getString(R.string.menu_open_link_private_window)) { owner.newWindow(link, private = true) }
            }
            items += ContextMenu.Item(context.getString(R.string.menu_copy_link)) { owner.clipboard.copy(link) }
            items += ContextMenu.Item(context.getString(R.string.menu_save_link)) { owner.saveUrl(link, page.url) }
            items += null
        }
        val source = element?.srcUri?.takeIf(::isWebAddress)
        if (source != null) {
            val image = element.type == GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE
            if (image) {
                items += ContextMenu.Item(context.getString(R.string.menu_open_image_new_tab)) { owner.openInNewTab(forTab, source, foreground = true) }
            }
            items += ContextMenu.Item(context.getString(if (image) R.string.menu_save_image else R.string.menu_save_media)) {
                owner.saveUrl(source, page.url)
            }
            items += ContextMenu.Item(context.getString(if (image) R.string.menu_copy_image_address else R.string.menu_copy_media_address)) {
                owner.clipboard.copy(source)
            }
            items += null
        }
        if (selection == null) {
            // GeckoView's menus (links, images) do not say what is selected; the page copies it.
            items += ContextMenu.Item(context.getString(R.string.menu_copy)) { sendShortcut(KeyEvent.KEYCODE_C) }
        } else {
            items += ContextMenu.Item(context.getString(R.string.menu_copy), enabled = selection.isNotEmpty()) {
                owner.clipboard.copy(selection)
            }
            if (selection.isNotBlank()) {
                val shown = selection.trim().replace(Regex("\\s+"), " ").let { if (it.length > SEARCH_LABEL_CHARS) it.take(SEARCH_LABEL_CHARS) + "…" else it }
                items += ContextMenu.Item(context.getString(R.string.menu_search_for, shown)) {
                    owner.openInNewTab(forTab, UrlInput.searchUri(selection), foreground = true)
                }
            }
        }
        owner.clipboard.refreshFromPhone()
        val canPaste = owner.clipboard.text != null && (selection == null || editable)
        items += ContextMenu.Item(context.getString(R.string.menu_paste), enabled = canPaste) { paste() }
        items += ContextMenu.Item(context.getString(R.string.menu_select_all)) { sendShortcut(KeyEvent.KEYCODE_A) }
        items += null
        items += ContextMenu.Item(context.getString(R.string.action_back), enabled = page.canGoBack) { forTab.goBack() }
        items += ContextMenu.Item(context.getString(R.string.menu_forward), enabled = page.canGoForward) { forTab.goForward() }
        items += ContextMenu.Item(context.getString(R.string.action_reload)) { forTab.reload() }
        if (isWebAddress(page.url)) {
            items += ContextMenu.Item(context.getString(R.string.menu_view_source)) { owner.newTab("view-source:${page.url}") }
        }
        val (x, y) = owner.pointer()
        contextMenu.show(items, x, y)
    }

    private fun zoomButton(label: String, onClick: () -> Unit) = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(BrowserStyle.SECONDARY_TEXT_COLOR)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, BrowserStyle.TEXT_PX)
        val ripple = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
        setBackgroundResource(ripple.resourceId)
        isFocusable = false
        setOnClickListener { onClick() }
    }

    private fun isWebAddress(url: String): Boolean =
        url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)

    /** Ctrl+[keyCode] straight to the page, e.g. Copy from the menu. */
    private fun sendShortcut(keyCode: Int) {
        val decor = window?.decorView ?: return
        val now = android.os.SystemClock.uptimeMillis()
        val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            decor.dispatchKeyEvent(KeyEvent(now, now, action, keyCode, 0, meta))
        }
    }

    // The browser's own text fields (address, find); Android's paste in them would also be blocked.
    private fun focusedField(): EditText? = window?.currentFocus as? EditText

    /** Pastes LinkDesk's clipboard; false if there is nothing to paste or nowhere to put it. */
    private fun paste(): Boolean {
        owner.clipboard.refreshFromPhone()
        val text = owner.clipboard.text ?: return false
        val field = focusedField()
        if (field != null) {
            val start = minOf(field.selectionStart, field.selectionEnd).coerceAtLeast(0)
            val end = maxOf(field.selectionStart, field.selectionEnd).coerceAtLeast(0)
            field.text.replace(start, end, if (field.maxLines == 1 || field == address) text.replace('\n', ' ') else text)
            return true
        }
        val shown = tab?.takeIf { it.canPaste } ?: return false
        shown.paste(text)
        return true
    }

    private fun copyFromField(cut: Boolean) {
        val field = focusedField() ?: return
        val start = minOf(field.selectionStart, field.selectionEnd)
        val end = maxOf(field.selectionStart, field.selectionEnd)
        if (start < 0 || end <= start) return
        owner.clipboard.copy(field.text.substring(start, end))
        if (cut) field.text.delete(start, end)
    }

    private fun showDownloads(downloads: List<Download>) {
        if (!::downloadBar.isInitialized) return
        downloadBar.removeCallbacks(hideDownloadBar)
        val running = downloads.filter { it.state == Download.State.RUNNING }
        val latest = downloads.firstOrNull()
        downloadBar.text = when {
            running.size > 1 -> context.getString(R.string.download_running_many, running.size)
            running.size == 1 -> running[0].let { download ->
                download.percent?.let { context.getString(R.string.download_running_percent, download.name, it) }
                    ?: context.getString(R.string.download_running, download.name)
            }
            latest?.state == Download.State.DONE -> context.getString(R.string.download_done, latest.name, BrowserDownloads.FOLDER)
            latest?.state == Download.State.FAILED -> context.getString(R.string.download_failed, latest.name)
            else -> ""
        }
        downloadBar.visibility = if (downloadBar.text.isEmpty()) View.GONE else View.VISIBLE
        if (running.isEmpty() && latest != null) downloadBar.postDelayed(hideDownloadBar, DOWNLOAD_BAR_SHOWN_MS)
    }

    /** The page fills the monitor while it shows something fullscreen or after F11. */
    private fun updateToolbarVisibility() {
        val fullScreen = tab?.page?.value?.fullScreen == true
        toolbar.visibility = if (toolbarHidden || fullScreen) View.GONE else View.VISIBLE
    }

    private companion object {
        const val TAG = "BrowserWindow"
        const val PROGRESS_HEIGHT_PX = 3
        const val DOWNLOAD_BAR_SHOWN_MS = 6000L
        const val SEARCH_LABEL_CHARS = 24
        const val ZOOM_LABEL_WIDTH_PX = 56
        const val EXTENSION_ICON_PX = 22
        const val EXTENSION_ICON_BITMAP_PX = 44
        const val DISABLED_ALPHA = 0.4f
        const val BADGE_TEXT_PX = 10f
        val BADGE_COLOR = Color.rgb(0x80, 0x00, 0x00)
        const val POPUP_WIDTH_PX = 380
        const val POPUP_HEIGHT_PX = 560
        const val POPUP_ELEVATION_PX = 12f
        const val POPUP_MARGIN_PX = 8
        const val LINK_MAX_WIDTH_FRACTION = 0.6f
        const val LINK_HIDE_DELAY_MS = 100L
        const val LINK_MARGIN_PX = 4
        const val LINK_PADDING_PX = 3
        const val LINK_CORNER_PX = 6f
        val LINK_BORDER_COLOR = Color.rgb(0x45, 0x46, 0x4A)
        val ZOOM_IN_KEYS = setOf(KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_NUMPAD_ADD)
        val ZOOM_OUT_KEYS = setOf(KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT)
    }
}
