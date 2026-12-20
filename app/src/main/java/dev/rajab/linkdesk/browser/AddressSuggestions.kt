package dev.rajab.linkdesk.browser

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Bookmarks and history matching what is typed in the address bar, in a list under it, as on
 * desktop browsers: ↓ and ↑ pick one, Enter opens it, Esc or a click elsewhere closes the list.
 * Drawn in its own [layer] above the page. Main thread.
 */
internal class AddressSuggestions(
    private val context: Context,
    private val layer: FrameLayout,
    private val onChoose: (String) -> Unit,
) {
    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(CARD_COLOR)
            cornerRadius = CORNER_RADIUS_PX
            setStroke(1, BORDER_COLOR)
        }
        setPadding(0, PADDING_PX, 0, PADDING_PX)
        // Clicks on the list must not reach the layer, which closes it.
        isClickable = true
    }
    private var entries: List<PlaceEntry> = emptyList()
    private val rows = mutableListOf<View>()
    private var highlighted = -1

    val isShowing: Boolean get() = layer.visibility == View.VISIBLE

    init {
        layer.visibility = View.GONE
        layer.setOnClickListener { hide() }
        layer.addView(card, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
    }

    /** Shows [found] under [anchor] (the address field), or nothing if there are none. */
    fun show(found: List<PlaceEntry>, anchor: View) {
        if (found.isEmpty()) return hide()
        entries = found
        highlighted = -1
        rows.clear()
        card.removeAllViews()
        for ((index, entry) in found.withIndex()) {
            val row = row(entry).apply { setOnClickListener { choose(index) } }
            rows += row
            card.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val at = IntArray(2)
        val origin = IntArray(2)
        anchor.getLocationInWindow(at)
        (layer.parent as? View)?.getLocationInWindow(origin)
        // The layer starts under the address, so the toolbar above it stays usable.
        (layer.layoutParams as FrameLayout.LayoutParams).topMargin = at[1] - origin[1] + anchor.height
        card.layoutParams = (card.layoutParams as FrameLayout.LayoutParams).apply {
            leftMargin = at[0] - origin[0]
            width = maxOf(anchor.width, MIN_WIDTH_PX)
        }
        layer.requestLayout()
        layer.visibility = View.VISIBLE
    }

    fun hide() {
        if (!isShowing) return
        layer.visibility = View.GONE
        card.removeAllViews()
        rows.clear()
        entries = emptyList()
        highlighted = -1
    }

    /** ↓, ↑, Enter and Esc while the list shows; false for other keys, which go to the address. */
    fun onKey(event: KeyEvent): Boolean {
        if (!isShowing) return false
        val down = event.action == KeyEvent.ACTION_DOWN
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN -> if (down) highlight((highlighted + 1).coerceAtMost(entries.lastIndex))
            KeyEvent.KEYCODE_DPAD_UP -> if (down) highlight(highlighted - 1)
            KeyEvent.KEYCODE_ESCAPE -> if (down) hide()
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (highlighted < 0) return false
                if (down && event.repeatCount == 0) choose(highlighted)
            }
            else -> return false
        }
        return true
    }

    private fun choose(index: Int) {
        val url = entries.getOrNull(index)?.url ?: return
        hide()
        onChoose(url)
    }

    private fun highlight(index: Int) {
        rows.getOrNull(highlighted)?.setBackgroundColor(Color.TRANSPARENT)
        highlighted = index.coerceAtLeast(-1)
        rows.getOrNull(highlighted)?.setBackgroundColor(HIGHLIGHT_COLOR)
    }

    private fun row(entry: PlaceEntry) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(ROW_PADDING_PX * 2, ROW_PADDING_PX, ROW_PADDING_PX * 2, ROW_PADDING_PX)
        val ripple = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
        foreground = context.getDrawable(ripple.resourceId)
        addView(line((if (entry.bookmarked) "★ " else "") + entry.title.ifBlank { Suggestions.bare(entry.url) }, Color.WHITE, BrowserStyle.TEXT_PX))
        addView(line(entry.url, BrowserStyle.SECONDARY_TEXT_COLOR, BrowserStyle.SMALL_TEXT_PX))
    }

    private fun line(text: String, color: Int, size: Float) = TextView(context).apply {
        this.text = text
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }

    private companion object {
        const val MIN_WIDTH_PX = 480
        const val PADDING_PX = 4
        const val ROW_PADDING_PX = 6
        const val CORNER_RADIUS_PX = 8f
        val CARD_COLOR = Color.rgb(0x2B, 0x2C, 0x30)
        val BORDER_COLOR = Color.rgb(0x45, 0x46, 0x4A)
        val HIGHLIGHT_COLOR = Color.rgb(0x3C, 0x40, 0x43)
    }
}
