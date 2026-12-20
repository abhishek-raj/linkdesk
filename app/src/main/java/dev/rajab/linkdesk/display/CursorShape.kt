package dev.rajab.linkdesk.display

import android.view.PointerIcon

/**
 * The shapes the drawn pointer takes: what a page asks for with CSS `cursor`, as Gecko reports
 * it in Android's pointer icon types. Gecko reports `wait` and `progress` alike.
 */
enum class CursorShape {
    /** `cursor: none`. */
    HIDDEN,
    ARROW,
    HAND,
    TEXT,
    VERTICAL_TEXT,
    PROGRESS,
    CROSSHAIR,
    HELP,
    CONTEXT_MENU,
    COPY,
    ALIAS,
    NOT_ALLOWED,
    CELL,
    MOVE,
    RESIZE_HORIZONTAL,
    RESIZE_VERTICAL,

    /** Top-left to bottom-right, `nwse-resize`. */
    RESIZE_DIAGONAL_DOWN,

    /** Bottom-left to top-right, `nesw-resize`. */
    RESIZE_DIAGONAL_UP,
    GRAB,
    GRABBING,
    ZOOM_IN,
    ZOOM_OUT,
    ;

    companion object {
        /** Android's pointer icon type for each shape but the arrow, with "none" first. */
        val ANDROID_TYPES: Map<Int, CursorShape> = linkedMapOf(
            PointerIcon.TYPE_NULL to HIDDEN,
            PointerIcon.TYPE_HAND to HAND,
            PointerIcon.TYPE_TEXT to TEXT,
            PointerIcon.TYPE_VERTICAL_TEXT to VERTICAL_TEXT,
            PointerIcon.TYPE_WAIT to PROGRESS,
            PointerIcon.TYPE_CROSSHAIR to CROSSHAIR,
            PointerIcon.TYPE_HELP to HELP,
            PointerIcon.TYPE_CONTEXT_MENU to CONTEXT_MENU,
            PointerIcon.TYPE_COPY to COPY,
            PointerIcon.TYPE_ALIAS to ALIAS,
            PointerIcon.TYPE_NO_DROP to NOT_ALLOWED,
            PointerIcon.TYPE_CELL to CELL,
            PointerIcon.TYPE_ALL_SCROLL to MOVE,
            PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW to RESIZE_HORIZONTAL,
            PointerIcon.TYPE_VERTICAL_DOUBLE_ARROW to RESIZE_VERTICAL,
            PointerIcon.TYPE_TOP_LEFT_DIAGONAL_DOUBLE_ARROW to RESIZE_DIAGONAL_DOWN,
            PointerIcon.TYPE_TOP_RIGHT_DIAGONAL_DOUBLE_ARROW to RESIZE_DIAGONAL_UP,
            PointerIcon.TYPE_GRAB to GRAB,
            PointerIcon.TYPE_GRABBING to GRABBING,
            PointerIcon.TYPE_ZOOM_IN to ZOOM_IN,
            PointerIcon.TYPE_ZOOM_OUT to ZOOM_OUT,
        )

        /** The shape for an Android pointer icon [type]; the arrow for others, custom images or none (null). */
        fun forAndroidType(type: Int?): CursorShape = ANDROID_TYPES[type] ?: ARROW
    }
}
