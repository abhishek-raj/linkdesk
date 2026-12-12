package dev.rajab.linkdesk.display

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import kotlin.math.ceil

/** The mouse cursor drawn into frames; the external display has no cursor of its own. */
class PointerCursor(heightPx: Int) {
    private val scale = heightPx / ARROW_HEIGHT
    private val arrow = Path().apply {
        moveTo(0f, 0f)
        lineTo(0f, 16f)
        lineTo(4f, 12f)
        lineTo(7f, 19f)
        lineTo(9.5f, 18f)
        lineTo(6.5f, 11f)
        lineTo(11.5f, 11f)
        close()
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }

    /** The pixels [draw] can touch at ([x], [y]), clipped to the frame. */
    fun bounds(x: Float, y: Float, frameWidth: Int, frameHeight: Int): Rect {
        val margin = OUTLINE_MARGIN
        return Rect(
            (x - margin).toInt().coerceAtLeast(0),
            (y - margin).toInt().coerceAtLeast(0),
            ceil(x + ARROW_WIDTH * scale + margin).toInt().coerceAtMost(frameWidth),
            ceil(y + ARROW_HEIGHT * scale + margin).toInt().coerceAtMost(frameHeight),
        )
    }

    fun draw(canvas: Canvas, x: Float, y: Float) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(scale, scale)
        canvas.drawPath(arrow, fill)
        canvas.drawPath(arrow, outline)
        canvas.restore()
    }

    private companion object {
        const val ARROW_WIDTH = 11.5f
        const val ARROW_HEIGHT = 19f
        // Covers the outline stroke and antialiasing.
        const val OUTLINE_MARGIN = 2f
    }
}
