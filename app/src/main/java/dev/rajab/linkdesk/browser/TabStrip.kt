package dev.rajab.linkdesk.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The row of tabs above the toolbar, as in desktop browsers: click a tab to show it, click its ×
 * or middle-click it to close it, + opens a new tab. Tabs share the width and shrink as more
 * open; past their smallest width the row scrolls. Shows which window this is while there are
 * several.
 */
@SuppressLint("ViewConstructor")
internal class TabStrip(
    context: Context,
    private val onSelect: (Int) -> Unit,
    private val onClose: (Int) -> Unit,
    onNewTab: () -> Unit,
) : LinearLayout(context) {
    data class Label(val title: String, val crashed: Boolean)

    private val row = LinearLayout(context).apply { orientation = HORIZONTAL }
    private val scroller = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }
    private val windowLabel = TextView(context).apply {
        // Centred like the tab titles and +, as it is as tall as the strip.
        gravity = Gravity.CENTER_VERTICAL
        setTextColor(BrowserStyle.SECONDARY_TEXT_COLOR)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, BrowserStyle.SMALL_TEXT_PX)
        setPadding(BrowserStyle.BAR_PADDING_PX * 2, 0, BrowserStyle.BAR_PADDING_PX * 2, 0)
        visibility = GONE
    }
    private var labels: List<Label> = emptyList()
    private var selected = -1

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(STRIP_COLOR)
        addView(scroller, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(
            textButton("+", BrowserStyle.TEXT_PX * 1.4f, onNewTab),
            LayoutParams(BrowserStyle.BUTTON_SIZE_PX, LayoutParams.MATCH_PARENT),
        )
        addView(windowLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    fun update(labels: List<Label>, selected: Int, window: String?) {
        this.labels = labels
        this.selected = selected
        windowLabel.text = window.orEmpty()
        windowLabel.visibility = if (window == null) GONE else VISIBLE
        rebuild()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Tab widths depend on the room available.
        if (w != oldw) post(::rebuild)
    }

    private fun rebuild() {
        row.removeAllViews()
        if (labels.isEmpty()) return
        val room = scroller.width.takeIf { it > 0 } ?: (MAX_TAB_WIDTH_PX * labels.size)
        val tabWidth = (room / labels.size).coerceIn(MIN_TAB_WIDTH_PX, MAX_TAB_WIDTH_PX)
        labels.forEachIndexed { index, label ->
            row.addView(tabView(label, index, index == selected), LayoutParams(tabWidth, LayoutParams.MATCH_PARENT))
        }
        val selectedView = row.getChildAt(selected) ?: return
        scroller.post { scroller.requestChildRectangleOnScreen(selectedView, android.graphics.Rect(0, 0, selectedView.width, selectedView.height), false) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun tabView(label: Label, index: Int, isSelected: Boolean) = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(BrowserStyle.BAR_PADDING_PX * 2, 0, 0, 0)
        setBackgroundColor(if (isSelected) BrowserStyle.BAR_COLOR else STRIP_COLOR)
        addView(
            TextView(context).apply {
                text = if (label.crashed) "⚠ ${label.title}" else label.title
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(if (isSelected) Color.WHITE else BrowserStyle.SECONDARY_TEXT_COLOR)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, BrowserStyle.SMALL_TEXT_PX)
            },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        addView(
            textButton("×", BrowserStyle.TEXT_PX) { onClose(index) },
            LayoutParams(CLOSE_WIDTH_PX, LayoutParams.MATCH_PARENT),
        )
        isFocusable = false
        setOnClickListener { onSelect(index) }
        // Middle-click closes a tab, as on desktop browsers.
        setOnTouchListener { _, event ->
            val middle = event.actionMasked == MotionEvent.ACTION_DOWN &&
                event.buttonState and MotionEvent.BUTTON_TERTIARY != 0
            if (middle) onClose(index)
            middle
        }
    }

    private fun textButton(label: String, sizePx: Float, onClick: () -> Unit) = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(BrowserStyle.SECONDARY_TEXT_COLOR)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, sizePx)
        val ripple = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
        setBackgroundResource(ripple.resourceId)
        isFocusable = false
        setOnClickListener { onClick() }
    }

    companion object {
        const val HEIGHT_PX = 34
        private val STRIP_COLOR = Color.rgb(0x12, 0x13, 0x15)
        private const val MAX_TAB_WIDTH_PX = 240
        private const val MIN_TAB_WIDTH_PX = 96
        private const val CLOSE_WIDTH_PX = 28
    }
}
