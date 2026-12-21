package dev.rajab.linkdesk.browser

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.util.TypedValue
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout

// Colours and sizes shared by the browser's own controls on the monitor, in monitor pixels.
internal object BrowserStyle {
    val BAR_COLOR = Color.rgb(0x20, 0x21, 0x24)

    // A private window's toolbar and tab strip: dark purple, as in desktop Firefox.
    val PRIVATE_BAR_COLOR = Color.rgb(0x2E, 0x1A, 0x47)
    val PRIVATE_STRIP_COLOR = Color.rgb(0x1C, 0x0D, 0x2E)
    val PRIVATE_ACCENT_COLOR = Color.rgb(0xC6, 0x9C, 0xFF)
    val DISABLED_ICON_COLOR = Color.rgb(0x6E, 0x6E, 0x73)
    val SECONDARY_TEXT_COLOR = Color.rgb(0xBD, 0xC1, 0xC6)
    val ACCENT_COLOR = Color.rgb(0x8A, 0xB4, 0xF8)
    const val BAR_HEIGHT_PX = 44
    const val BAR_PADDING_PX = 6
    const val BUTTON_SIZE_PX = 36
    const val TEXT_PX = 15f
    const val SMALL_TEXT_PX = 13f
}

/** An icon button that is greyed out while disabled and never takes keyboard focus. */
internal fun iconButton(context: Context, icon: Int, onClick: () -> Unit) = ImageButton(context).apply {
    setImageResource(icon)
    imageTintList = ColorStateList(
        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
        intArrayOf(BrowserStyle.DISABLED_ICON_COLOR, Color.WHITE),
    )
    scaleType = ImageView.ScaleType.CENTER
    val ripple = TypedValue()
    context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
    setBackgroundResource(ripple.resourceId)
    layoutParams = LinearLayout.LayoutParams(BrowserStyle.BUTTON_SIZE_PX, BrowserStyle.BUTTON_SIZE_PX)
    setOnClickListener { onClick() }
    // Keyboard focus stays on the page or a text field.
    isFocusable = false
}

/**
 * A text field of the browser's own (address, find, dialogs), typed into only with key events
 * from WindowInput (the captured keyboard, or the phone's keyboard on the touchpad screen). It
 * offers no input connection, so no input method can also put the typed text in, which would
 * type every key twice.
 */
internal class BrowserEditText(context: Context) : EditText(context) {
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? = null
}
