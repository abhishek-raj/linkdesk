package dev.rajab.linkdesk.browser

import android.content.Context
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.widget.ScrollView
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ChoicePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse

/**
 * The choosable rows of a dropdown list, with one highlighted as on desktop: the arrow keys and
 * the mouse pointer move the highlight, and Enter or a click chooses. Tracked here instead of with
 * Android's focus, which the injected input cannot use outside touch mode.
 */
internal class ChoiceList(
    private val scroll: ScrollView,
    private val respond: (ChoicePrompt.Choice) -> PromptResponse,
    private val done: (PromptResponse) -> Unit,
) {
    private val rows = mutableListOf<Pair<View, ChoicePrompt.Choice>>()
    private var highlighted = -1

    fun add(row: View, choice: ChoicePrompt.Choice) {
        val index = rows.size
        rows += row to choice
        row.isClickable = true
        row.setOnClickListener { done(respond(choice)) }
        row.setOnHoverListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_HOVER_ENTER || event.actionMasked == MotionEvent.ACTION_HOVER_MOVE) {
                highlight(index, scrollIntoView = false)
            }
            false
        }
    }

    /** Highlights the currently selected choice, or the first one. */
    fun highlightInitial() {
        val selected = rows.indexOfFirst { (_, choice) -> choice.selected }
        // After layout, so the row can be scrolled into view.
        if (rows.isNotEmpty()) scroll.post { highlight(selected.coerceAtLeast(0), scrollIntoView = true) }
    }

    fun move(step: Int) {
        if (rows.isEmpty()) return
        highlight((highlighted + step).coerceIn(0, rows.lastIndex), scrollIntoView = true)
    }

    /** The response for the highlighted choice, or null if nothing is highlighted. */
    fun chosen(): (() -> PromptResponse)? {
        val choice = rows.getOrNull(highlighted)?.second ?: return null
        return { respond(choice) }
    }

    private fun highlight(index: Int, scrollIntoView: Boolean) {
        rows.getOrNull(highlighted)?.first?.setBackgroundColor(Color.TRANSPARENT)
        highlighted = index
        val row = rows[index].first
        row.setBackgroundColor(HIGHLIGHT_COLOR)
        if (!scrollIntoView) return
        when {
            row.top < scroll.scrollY -> scroll.scrollTo(0, row.top)
            row.bottom > scroll.scrollY + scroll.height -> scroll.scrollTo(0, row.bottom - scroll.height)
        }
    }

    private companion object {
        val HIGHLIGHT_COLOR = Color.rgb(0x3C, 0x4A, 0x61)
    }
}

/** A scroll view no taller than [maxHeight] pixels (when positive), so long lists scroll. */
internal class BoundedScrollView(context: Context, private val maxHeight: Int) : ScrollView(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (maxHeight <= 0) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val available = MeasureSpec.getSize(heightMeasureSpec)
        val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) maxHeight else minOf(maxHeight, available)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
    }
}
