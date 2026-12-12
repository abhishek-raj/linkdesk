package dev.rajab.linkdesk.browser

import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoView

/**
 * The browser as shown on the monitor: a toolbar above the page. It is a window on LinkDesk's
 * virtual screen, so Android lays it out, draws it and routes the injected mouse and keyboard
 * to whichever of its views is under the pointer or focused.
 *
 * Threading: main thread.
 */
class BrowserWindow(
    context: Context,
    display: Display,
    private val browser: BrowserSession,
    private val onOpen: (String) -> Unit,
) : Presentation(context, display, android.R.style.Theme_Material_NoActionBar) {
    private lateinit var back: TextView
    private lateinit var forward: TextView
    private lateinit var reload: TextView
    private lateinit var address: EditText
    private lateinit var page: GeckoView
    private var scope: CoroutineScope? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Esc and Back must reach the page, not close the browser.
        setCancelable(false)
        // Input arrives only through WindowInput; never take the phone's keyboard focus.
        window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)

        back = toolbarButton("←") { browser.goBack() }
        forward = toolbarButton("→") { browser.goForward() }
        reload = toolbarButton("⟳") { browser.reload() }
        address = EditText(context).apply {
            isSingleLine = true
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setSelectAllOnFocus(true)
            showSoftInputOnFocus = false
            setTextSize(TypedValue.COMPLEX_UNIT_PX, ADDRESS_TEXT_PX)
            setOnEditorActionListener { _, _, event ->
                if (event == null || event.action == KeyEvent.ACTION_DOWN) {
                    onOpen(text.toString())
                    focusPage()
                }
                true
            }
        }
        val toolbar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(TOOLBAR_COLOR)
            setPadding(TOOLBAR_PADDING_PX, 0, TOOLBAR_PADDING_PX, 0)
            addView(back)
            addView(forward)
            addView(reload)
            addView(address, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        page = GeckoView(context).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            setSession(browser.session)
        }
        setContentView(
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(toolbar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, TOOLBAR_HEIGHT_PX))
                addView(page, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            },
        )
        focusPage()
    }

    override fun onStart() {
        super.onStart()
        scope = MainScope().apply {
            launch {
                browser.page.collect { state ->
                    back.isEnabled = state.canGoBack
                    forward.isEnabled = state.canGoForward
                    // Never overwrite what the user is typing.
                    if (!address.hasFocus()) address.setText(state.url)
                }
            }
        }
    }

    override fun onStop() {
        scope?.cancel()
        scope = null
        super.onStop()
    }

    /** Browser shortcuts as on desktop browsers, handled before the page sees the key. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && handleShortcut(event)) return true
        return super.dispatchKeyEvent(event)
    }

    private fun handleShortcut(event: KeyEvent): Boolean {
        val ctrl = event.isCtrlPressed
        val alt = event.isAltPressed
        when {
            (ctrl && event.keyCode == KeyEvent.KEYCODE_L) || (alt && event.keyCode == KeyEvent.KEYCODE_D) ||
                event.keyCode == KeyEvent.KEYCODE_F6 -> focusAddress()
            alt && event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT -> browser.goBack()
            alt && event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> browser.goForward()
            event.keyCode == KeyEvent.KEYCODE_F5 || (ctrl && event.keyCode == KeyEvent.KEYCODE_R) -> browser.reload()
            event.keyCode == KeyEvent.KEYCODE_ESCAPE && address.hasFocus() -> {
                address.setText(browser.page.value.url)
                focusPage()
            }
            else -> return false
        }
        return true
    }

    private fun focusAddress() {
        address.requestFocus()
        address.selectAll()
    }

    private fun focusPage() {
        page.requestFocus()
    }

    private fun toolbarButton(label: String, onClick: () -> Unit) = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, BUTTON_TEXT_PX)
        val ripple = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
        setBackgroundResource(ripple.resourceId)
        layoutParams = LinearLayout.LayoutParams(BUTTON_SIZE_PX, BUTTON_SIZE_PX)
        setOnClickListener { onClick() }
        // Keyboard focus stays on the page or the address bar.
        isFocusable = false
    }

    private companion object {
        const val TOOLBAR_HEIGHT_PX = 44
        const val TOOLBAR_PADDING_PX = 6
        const val BUTTON_SIZE_PX = 36
        const val BUTTON_TEXT_PX = 20f
        const val ADDRESS_TEXT_PX = 15f
        val TOOLBAR_COLOR = Color.rgb(0x20, 0x21, 0x24)
    }
}
