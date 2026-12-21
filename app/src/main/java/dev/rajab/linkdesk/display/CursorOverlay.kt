package dev.rajab.linkdesk.display

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect

/**
 * The pointer drawn into a frame, with the pixels it covers saved, so it can move, change shape
 * or size, or go away by repainting only its old and new spots, without redrawing the frame.
 *
 * Threading: the thread that draws the frame.
 */
class CursorOverlay(heightPx: Int = PointerSize.NORMAL.heightPx) {
    var heightPx = heightPx
        private set
    private var cursor = PointerCursor(heightPx)
    private var underCursor = patchFor(cursor)
    private var underCursorCanvas = Canvas(underCursor)
    private var drawnBounds: Rect? = null
    private val copyExactly = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
    private val patchRect = Rect()

    /** Puts back what the pointer covered on [canvas]; returns where that was, or null if it was not drawn. */
    fun erase(canvas: Canvas): Rect? {
        val old = drawnBounds ?: return null
        patchRect.set(0, 0, old.width(), old.height())
        canvas.drawBitmap(underCursor, patchRect, old, copyExactly)
        drawnBounds = null
        return old
    }

    /** The frame was replaced, pointer and all: nothing to put back. */
    fun forget() {
        drawnBounds = null
    }

    /** Saves the pixels of [target] the pointer will cover, then draws it on [canvas] (drawing into [target]); returns where. */
    fun draw(target: Bitmap, canvas: Canvas, x: Float, y: Float, shape: CursorShape): Rect? {
        val bounds = cursor.bounds(x, y, target.width, target.height, shape)
        if (bounds.isEmpty) return null
        patchRect.set(0, 0, bounds.width(), bounds.height())
        underCursorCanvas.drawBitmap(target, bounds, patchRect, copyExactly)
        cursor.draw(canvas, x, y, shape)
        drawnBounds = bounds
        return bounds
    }

    /** Draws the pointer [heightPx] tall from now on; [erase] the old one first. */
    fun setHeight(heightPx: Int) {
        if (heightPx == this.heightPx) return
        check(drawnBounds == null) { "Erase the pointer before resizing it" }
        this.heightPx = heightPx
        cursor = PointerCursor(heightPx)
        underCursor.recycle()
        underCursor = patchFor(cursor)
        underCursorCanvas = Canvas(underCursor)
    }

    // Room for the pixels under the largest shape away from the frame's edges, where its bounds
    // are clipped, with a pixel for rounding.
    private fun patchFor(cursor: PointerCursor): Bitmap {
        val (width, height) = cursor.largestSize()
        return Bitmap.createBitmap(width + 1, height + 1, Bitmap.Config.ARGB_8888)
    }
}
