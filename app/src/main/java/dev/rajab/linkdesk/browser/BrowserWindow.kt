package dev.rajab.linkdesk.browser

import android.app.Presentation
import android.content.Context
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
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
import org.mozilla.geckoview.GeckoView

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
    private lateinit var page: GeckoView

    // The tab strip, toolbar row and loading bar; hidden together in fullscreen.
    private lateinit var toolbar: LinearLayout
    private lateinit var tabStrip: TabStrip
    private lateinit var progress: ProgressBar
    private lateinit var findBar: FindBar

    // Where the page's dialogs are shown, above the page.
    private lateinit var dialogLayer: FrameLayout
    private lateinit var prompts: PromptHost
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
        address = EditText(context).apply {
            isSingleLine = true
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setSelectAllOnFocus(true)
            showSoftInputOnFocus = false
            hint = context.getString(R.string.browser_address_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, BrowserStyle.TEXT_PX)
            setOnEditorActionListener { _, _, event ->
                if (event == null || event.action == KeyEvent.ACTION_DOWN) {
                    owner.open(text.toString())
                    focusPage()
                }
                true
            }
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(BrowserStyle.BAR_PADDING_PX, 0, BrowserStyle.BAR_PADDING_PX, 0)
            addView(back)
            addView(forward)
            addView(reload)
            addView(address, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        tabStrip = TabStrip(
            context,
            onSelect = owner::selectTab,
            onClose = { index -> owner.tabs.value.tabs.getOrNull(index)?.let(owner::closeTab) },
            onNewTab = { owner.newTab() },
        )
        progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(BrowserStyle.ACCENT_COLOR)
            progressBackgroundTintList = ColorStateList.valueOf(BrowserStyle.BAR_COLOR)
            // Invisible rather than gone, so the page does not move when loading starts or ends.
            visibility = View.INVISIBLE
        }
        toolbar = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BrowserStyle.BAR_COLOR)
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
            addView(page, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setContentView(
            FrameLayout(context).apply {
                addView(column)
                addView(dialogLayer)
            },
        )
        prompts = PromptHost(
            context,
            dialogLayer,
            currentUrl = { tab?.page?.value?.url.orEmpty() },
            onClosed = ::focusPage,
            onShowing = owner::showDialogFor,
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
        }
        observeTab()
    }

    override fun onStop() {
        scope?.cancel()
        scope = null
        tabJob = null
        owner.tabs.value.tabs.forEach { if (it.session.promptDelegate === prompts) it.session.promptDelegate = null }
        super.onStop()
    }

    /** A tab joined this window: its dialogs show here. */
    fun attach(tab: BrowserSession) {
        tab.session.promptDelegate = prompts
    }

    /** Shows [newTab]'s page, or none. */
    fun showTab(newTab: BrowserSession?) {
        if (newTab === tab) return
        findBar.close()
        tab = newTab
        findBar.finder = newTab?.session?.finder
        if (newTab != null) page.setSession(newTab.session) else page.releaseSession()
        address.setText(BrowserHome.displayed(newTab?.page?.value?.url.orEmpty()))
        observeTab()
        focusPage()
    }

    /** Browser shortcuts as on desktop browsers, handled before the page sees the key. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // An open dialog takes the keyboard; shortcuts and the page wait until it closes.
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
        return "window: toolbar $toolbarState (F11 hidden=$toolbarHidden, page fullscreen=" +
            "${tab?.page?.value?.fullScreen}) | function keys $functionKeysSeen | shortcuts $shortcutsHandled" +
            " | page=${tab?.page?.value}"
    }

    /** Gives keyboard focus back to the page, e.g. after a dialog closes. */
    fun focusPage() {
        page.requestFocus()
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
        val shown = tab ?: return
        tabJob = scope?.launch {
            shown.page.collect { state ->
                updateToolbarVisibility()
                progress.visibility = if (state.loading) View.VISIBLE else View.INVISIBLE
                progress.progress = state.progress
                back.isEnabled = state.canGoBack
                forward.isEnabled = state.canGoForward
                // Never overwrite what the user is typing.
                if (!address.hasFocus()) address.setText(BrowserHome.displayed(state.url))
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
            ctrl && shift && key == KeyEvent.KEYCODE_W -> once { owner.closeWindow() }
            // Tabs.
            ctrl && !shift && key == KeyEvent.KEYCODE_T -> once { owner.newTab() }
            ctrl && shift && key == KeyEvent.KEYCODE_T -> once { owner.reopenClosedTab() }
            (ctrl && key == KeyEvent.KEYCODE_W) || (ctrl && key == KeyEvent.KEYCODE_F4) -> once { owner.closeTab() }
            ctrl && key == KeyEvent.KEYCODE_TAB -> owner.selectRelative(if (shift) -1 else 1)
            ctrl && key == KeyEvent.KEYCODE_PAGE_DOWN -> owner.selectRelative(1)
            ctrl && key == KeyEvent.KEYCODE_PAGE_UP -> owner.selectRelative(-1)
            ctrl && key in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> once { owner.selectNumber(key - KeyEvent.KEYCODE_0) }
            // The page.
            (ctrl && key == KeyEvent.KEYCODE_L) || (alt && key == KeyEvent.KEYCODE_D) || key == KeyEvent.KEYCODE_F6 ->
                once { focusAddress() }
            alt && key == KeyEvent.KEYCODE_DPAD_LEFT -> once { tab?.goBack() }
            alt && key == KeyEvent.KEYCODE_DPAD_RIGHT -> once { tab?.goForward() }
            alt && key == KeyEvent.KEYCODE_MOVE_HOME -> once { tab?.goHome() }
            key == KeyEvent.KEYCODE_F5 || (ctrl && key == KeyEvent.KEYCODE_R) -> once { tab?.reload() }
            ctrl && key == KeyEvent.KEYCODE_F -> once { findBar.open() }
            key == KeyEvent.KEYCODE_F3 || (ctrl && key == KeyEvent.KEYCODE_G) -> findBar.findNext(backwards = shift)
            key == KeyEvent.KEYCODE_ESCAPE && findBar.isOpen -> once { findBar.close() }
            key == KeyEvent.KEYCODE_ESCAPE && page?.fullScreen == true -> once { tab?.exitFullScreen() }
            key == KeyEvent.KEYCODE_ESCAPE && address.hasFocus() -> once {
                address.setText(BrowserHome.displayed(page?.url.orEmpty()))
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

    /** The page fills the monitor while it shows something fullscreen or after F11. */
    private fun updateToolbarVisibility() {
        val fullScreen = tab?.page?.value?.fullScreen == true
        toolbar.visibility = if (toolbarHidden || fullScreen) View.GONE else View.VISIBLE
    }

    private companion object {
        const val PROGRESS_HEIGHT_PX = 3
    }
}
