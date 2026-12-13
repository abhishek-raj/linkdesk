package dev.rajab.linkdesk.browser

import android.app.Presentation
import android.content.Context
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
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
import android.widget.TextView
import dev.rajab.linkdesk.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoView

/**
 * The browser as shown on the monitor: a toolbar and find bar above the page, and a layer on
 * top for the page's dialogs. It is a window on LinkDesk's virtual screen, so Android lays it
 * out, draws it and routes the injected mouse and keyboard to whichever of its views is under
 * the pointer or focused. Dialogs must be views inside this window, not separate windows, or
 * the injected input would not reach them.
 *
 * Threading: main thread.
 */
class BrowserWindow(
    context: Context,
    display: Display,
    private val browser: BrowserSession,
    private val onOpen: (String) -> Unit,
) : Presentation(context, display, android.R.style.Theme_Material_NoActionBar) {
    private lateinit var back: ImageButton
    private lateinit var forward: ImageButton
    private lateinit var address: EditText
    private lateinit var page: GeckoView

    // The toolbar row and the loading bar under it; hidden together in fullscreen.
    private lateinit var toolbar: LinearLayout
    private lateinit var title: TextView
    private lateinit var progress: ProgressBar
    private lateinit var findBar: FindBar

    // Where the page's dialogs are shown, above the page.
    private lateinit var dialogLayer: FrameLayout
    private lateinit var prompts: PromptHost
    private var scope: CoroutineScope? = null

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

        back = iconButton(context, R.drawable.ic_browser_back) { browser.goBack() }
        forward = iconButton(context, R.drawable.ic_browser_forward) { browser.goForward() }
        val reload = iconButton(context, R.drawable.ic_browser_reload) { browser.reload() }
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
                    onOpen(text.toString())
                    focusPage()
                }
                true
            }
        }
        title = TextView(context).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = TITLE_MAX_WIDTH_PX
            setTextColor(BrowserStyle.SECONDARY_TEXT_COLOR)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, BrowserStyle.SMALL_TEXT_PX)
            setPadding(BrowserStyle.BAR_PADDING_PX * 2, 0, BrowserStyle.BAR_PADDING_PX, 0)
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(BrowserStyle.BAR_PADDING_PX, 0, BrowserStyle.BAR_PADDING_PX, 0)
            addView(back)
            addView(forward)
            addView(reload)
            addView(address, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(title)
        }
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
            addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, BrowserStyle.BAR_HEIGHT_PX))
            addView(progress, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, PROGRESS_HEIGHT_PX))
        }
        findBar = FindBar(context, browser.session.finder, onClosed = ::focusPage)
        page = GeckoView(context).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            setSession(browser.session)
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
        prompts = PromptHost(context, dialogLayer, currentUrl = { browser.page.value.url }, onClosed = ::focusPage)
        browser.session.promptDelegate = prompts
        focusPage()
    }

    override fun onStart() {
        super.onStart()
        scope = MainScope().apply {
            launch {
                browser.page.collect { state ->
                    updateToolbarVisibility()
                    title.text = state.title
                    progress.visibility = if (state.loading) View.VISIBLE else View.INVISIBLE
                    progress.progress = state.progress
                    back.isEnabled = state.canGoBack
                    forward.isEnabled = state.canGoForward
                    // Never overwrite what the user is typing.
                    if (!address.hasFocus()) address.setText(BrowserHome.displayed(state.url))
                }
            }
        }
    }

    override fun onStop() {
        scope?.cancel()
        scope = null
        if (browser.session.promptDelegate === prompts) browser.session.promptDelegate = null
        super.onStop()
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
            "${browser.page.value.fullScreen}) | function keys $functionKeysSeen | shortcuts $shortcutsHandled"
    }

    /** Gives keyboard focus back to the page, e.g. after a dialog closes. */
    fun focusPage() {
        page.requestFocus()
    }

    private fun isFunctionKey(keyCode: Int) =
        keyCode == KeyEvent.KEYCODE_ESCAPE || keyCode in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12

    private fun handleShortcut(event: KeyEvent): Boolean {
        val ctrl = event.isCtrlPressed
        val alt = event.isAltPressed
        val key = event.keyCode
        // A held shortcut acts once (its repeats are still kept from the page), except find-next,
        // which steps through the matches like on desktop browsers.
        val once = { action: () -> Unit -> if (event.repeatCount == 0) action() }
        when {
            (ctrl && key == KeyEvent.KEYCODE_L) || (alt && key == KeyEvent.KEYCODE_D) || key == KeyEvent.KEYCODE_F6 ->
                once { focusAddress() }
            alt && key == KeyEvent.KEYCODE_DPAD_LEFT -> once { browser.goBack() }
            alt && key == KeyEvent.KEYCODE_DPAD_RIGHT -> once { browser.goForward() }
            alt && key == KeyEvent.KEYCODE_MOVE_HOME -> once { browser.goHome() }
            key == KeyEvent.KEYCODE_F5 || (ctrl && key == KeyEvent.KEYCODE_R) -> once { browser.reload() }
            ctrl && key == KeyEvent.KEYCODE_F -> once { findBar.open() }
            key == KeyEvent.KEYCODE_F3 || (ctrl && key == KeyEvent.KEYCODE_G) ->
                findBar.findNext(backwards = event.isShiftPressed)
            key == KeyEvent.KEYCODE_ESCAPE && findBar.isOpen -> once { findBar.close() }
            key == KeyEvent.KEYCODE_ESCAPE && browser.page.value.fullScreen -> once { browser.exitFullScreen() }
            key == KeyEvent.KEYCODE_ESCAPE && address.hasFocus() -> once {
                address.setText(BrowserHome.displayed(browser.page.value.url))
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
        toolbar.visibility = if (toolbarHidden || browser.page.value.fullScreen) View.GONE else View.VISIBLE
    }

    private fun focusAddress() {
        if (browser.page.value.fullScreen) browser.exitFullScreen()
        if (toolbarHidden) {
            toolbarHidden = false
            updateToolbarVisibility()
        }
        address.requestFocus()
        address.selectAll()
    }

    private companion object {
        const val TITLE_MAX_WIDTH_PX = 360
        const val PROGRESS_HEIGHT_PX = 3
    }
}
