package dev.rajab.linkdesk.browser

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The browser's right-click menu, drawn in its own layer above the page at the pointer, as on
 * desktop browsers. The mouse or the arrow keys and Enter choose; Esc or a click elsewhere closes.
 * Main thread.
 */
internal class ContextMenu(private val context: Context, private val layer: FrameLayout, private val onClosed: () -> Unit) {
    /** A menu entry; [action] runs after the menu closes. */
    data class Item(val label: String, val enabled: Boolean = true, val action: () -> Unit)

    private val rows = mutableListOf<Pair<View, Item>>()
    private var highlighted = -1

    val isShowing: Boolean get() = layer.visibility == View.VISIBLE

    init {
        layer.visibility = View.GONE
        layer.setOnClickListener { close() }
    }

    /** Shows [items] (null for a separator) with the menu's corner at ([x], [y]) in window pixels. */
    fun show(items: List<Item?>, x: Float, y: Float) {
        layer.removeAllViews()
        rows.clear()
        highlighted = -1
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(MENU_COLOR)
                cornerRadius = CORNER_RADIUS_PX
                setStroke(1, BORDER_COLOR)
            }
            setPadding(0, PADDING_PX, 0, PADDING_PX)
            isClickable = true
            minimumWidth = MIN_WIDTH_PX
        }
        // No separators at the ends or twice in a row, whatever was left out.
        val cleaned = items.filterIndexed { index, item -> item != null || (index > 0 && items[index - 1] != null) }
            .dropWhile { it == null }.dropLastWhile { it == null }
        for (item in cleaned) {
            if (item == null) {
                card.addView(
                    Separator(context).apply { setBackgroundColor(BORDER_COLOR) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { setMargins(0, PADDING_PX, 0, PADDING_PX) },
                )
                continue
            }
            val index = rows.size
            val row = TextView(context).apply {
                text = item.label
                setTextColor(if (item.enabled) Color.WHITE else BrowserStyle.DISABLED_ICON_COLOR)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, BrowserStyle.TEXT_PX)
                setPadding(ROW_PADDING_H_PX, ROW_PADDING_V_PX, ROW_PADDING_H_PX * 2, ROW_PADDING_V_PX)
                isEnabled = item.enabled
                if (item.enabled) {
                    setOnClickListener { choose(item) }
                    setOnHoverListener { _, event ->
                        if (event.actionMasked == MotionEvent.ACTION_HOVER_ENTER || event.actionMasked == MotionEvent.ACTION_HOVER_MOVE) {
                            highlight(index)
                        }
                        false
                    }
                }
            }
            rows += row to item
            card.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        if (rows.isEmpty()) return
        layer.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.visibility = View.INVISIBLE
        layer.visibility = View.VISIBLE
        // Once measured: open down and right of the pointer, or up and left where it would not fit.
        card.post {
            val left = if (x + card.width <= layer.width) x else (x - card.width).coerceAtLeast(0f)
            val top = if (y + card.height <= layer.height) y else (y - card.height).coerceAtLeast(0f)
            card.translationX = left
            card.translationY = top
            card.visibility = View.VISIBLE
        }
    }

    fun close() {
        if (!isShowing) return
        layer.removeAllViews()
        layer.visibility = View.GONE
        rows.clear()
        onClosed()
    }

    /** Keys while the menu is open: it takes them all, so the page does not see them. */
    fun onKey(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return true
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN -> move(1)
            KeyEvent.KEYCODE_DPAD_UP -> move(-1)
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE ->
                rows.getOrNull(highlighted)?.second?.let(::choose)
            KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BACK -> close()
        }
        return true
    }

    private fun choose(item: Item) {
        close()
        item.action()
    }

    private fun move(step: Int) {
        val enabled = rows.indices.filter { rows[it].second.enabled }
        if (enabled.isEmpty()) return
        val position = enabled.indexOf(highlighted)
        val next = if (position < 0) {
            if (step > 0) enabled.first() else enabled.last()
        } else {
            enabled[(position + step).coerceIn(0, enabled.lastIndex)]
        }
        highlight(next)
    }

    private fun highlight(index: Int) {
        rows.getOrNull(highlighted)?.first?.setBackgroundColor(Color.TRANSPARENT)
        highlighted = index
        rows.getOrNull(index)?.first?.setBackgroundColor(HIGHLIGHT_COLOR)
    }

    /**
     * A line as wide as the menu. A plain View takes all the width it is offered, which would
     * stretch the menu to the whole window; this one takes none until the menu sizes it.
     */
    private class Separator(context: Context) : View(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(widthMeasureSpec) else 0
            setMeasuredDimension(width, 1)
        }
    }

    private companion object {
        val MENU_COLOR = Color.rgb(0x2B, 0x2C, 0x30)
        val BORDER_COLOR = Color.rgb(0x44, 0x46, 0x4C)
        val HIGHLIGHT_COLOR = Color.rgb(0x3C, 0x4A, 0x61)
        const val CORNER_RADIUS_PX = 8f
        const val PADDING_PX = 4
        const val ROW_PADDING_H_PX = 14
        const val ROW_PADDING_V_PX = 7
        const val MIN_WIDTH_PX = 220
    }
}
