package dev.rajab.linkdesk.display

import android.view.PointerIcon
import org.junit.Assert.assertEquals
import org.junit.Test

class CursorShapeTest {
    @Test
    fun `page cursors map to their shapes`() {
        assertEquals(CursorShape.HAND, CursorShape.forAndroidType(PointerIcon.TYPE_HAND))
        assertEquals(CursorShape.TEXT, CursorShape.forAndroidType(PointerIcon.TYPE_TEXT))
        assertEquals(CursorShape.PROGRESS, CursorShape.forAndroidType(PointerIcon.TYPE_WAIT))
        assertEquals(CursorShape.RESIZE_DIAGONAL_DOWN, CursorShape.forAndroidType(PointerIcon.TYPE_TOP_LEFT_DIAGONAL_DOUBLE_ARROW))
        assertEquals(CursorShape.HIDDEN, CursorShape.forAndroidType(PointerIcon.TYPE_NULL))
    }

    @Test
    fun `custom images, unknown types and no icon fall back to the arrow`() {
        assertEquals(CursorShape.ARROW, CursorShape.forAndroidType(null))
        assertEquals(CursorShape.ARROW, CursorShape.forAndroidType(PointerIcon.TYPE_ARROW))
        assertEquals(CursorShape.ARROW, CursorShape.forAndroidType(PointerIcon.TYPE_HANDWRITING))
        assertEquals(CursorShape.ARROW, CursorShape.forAndroidType(-1))
    }

    @Test
    fun `every shape but the arrow has exactly one Android type`() {
        val mapped = CursorShape.ANDROID_TYPES.values
        assertEquals(mapped.size, mapped.toSet().size)
        assertEquals(CursorShape.entries.toSet() - CursorShape.ARROW, mapped.toSet())
    }
}
