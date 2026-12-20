package dev.rajab.linkdesk.browser

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import dev.rajab.linkdesk.R
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.SessionFinder

/**
 * Ctrl+F's bar: finds text in the page as it is typed, highlighting every match. Enter goes to
 * the next match and Shift+Enter to the previous one.
 *
 * Threading: main thread.
 */
internal class FindBar(context: Context, private val onClosed: () -> Unit) : LinearLayout(context) {
    /** The selected tab's finder; switching tabs closes the bar first, clearing the old tab's highlights. */
    var finder: SessionFinder? = null
        set(value) {
            field = value
            value?.displayFlags = GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL or GeckoSession.FINDER_DISPLAY_DRAW_LINK_OUTLINE
        }

    private val field = BrowserEditText(context)
    private val matches = TextView(context)

    // Results of earlier searches can arrive after newer ones; only the latest is shown.
    private var searchNumber = 0

    val isOpen: Boolean get() = visibility == View.VISIBLE

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(BrowserStyle.BAR_COLOR)
        setPadding(BrowserStyle.BAR_PADDING_PX, 0, BrowserStyle.BAR_PADDING_PX, 0)
        visibility = View.GONE

        field.apply {
            isSingleLine = true
            hint = context.getString(R.string.find_hint)
            showSoftInputOnFocus = false
            setSelectAllOnFocus(true)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, BrowserStyle.TEXT_PX)
            addTextChangedListener(
                object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

                    override fun afterTextChanged(s: Editable?) = find(s.toString(), backwards = false)
                },
            )
            setOnEditorActionListener { _, _, event ->
                if (event == null || event.action == KeyEvent.ACTION_DOWN) findNext(backwards = event?.isShiftPressed == true)
                true
            }
        }
        matches.apply {
            setTextColor(BrowserStyle.SECONDARY_TEXT_COLOR)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, BrowserStyle.SMALL_TEXT_PX)
            setPadding(BrowserStyle.BAR_PADDING_PX * 2, 0, BrowserStyle.BAR_PADDING_PX * 2, 0)
        }
        addView(field, LayoutParams(FIELD_WIDTH_PX, LayoutParams.WRAP_CONTENT))
        addView(matches)
        addView(iconButton(context, R.drawable.ic_browser_previous) { findNext(backwards = true) })
        addView(iconButton(context, R.drawable.ic_browser_next) { findNext(backwards = false) })
        addView(View(context), LayoutParams(0, 0, 1f))
        addView(iconButton(context, R.drawable.ic_browser_close) { close() })
    }

    fun open() {
        visibility = View.VISIBLE
        field.requestFocus()
        field.selectAll()
        if (field.text.isNotEmpty()) find(field.text.toString(), backwards = false)
    }

    fun close() {
        if (!isOpen) return
        searchNumber++
        finder?.clear()
        matches.text = ""
        visibility = View.GONE
        onClosed()
    }

    fun findNext(backwards: Boolean) {
        if (!isOpen) open()
        if (field.text.isNotEmpty()) find(null, backwards)
    }

    /** Searches for [text], or for the next match of the current text when null. */
    private fun find(text: String?, backwards: Boolean) {
        val number = ++searchNumber
        val finder = finder ?: return
        if (text != null && text.isEmpty()) {
            finder.clear()
            matches.text = ""
            return
        }
        val flags = if (backwards) GeckoSession.FINDER_FIND_BACKWARDS else GeckoSession.FINDER_FIND_FORWARD
        finder.find(text, flags).accept { result ->
            if (number != searchNumber || result == null) return@accept
            matches.text = if (result.found) {
                context.getString(R.string.find_matches, result.current, result.total)
            } else {
                context.getString(R.string.find_no_matches)
            }
        }
    }

    private companion object {
        const val FIELD_WIDTH_PX = 320
    }
}
