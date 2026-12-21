package dev.rajab.linkdesk.display

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface

/**
 * The picture on a monitor that shows nothing else: its number, large, so the user can tell the
 * monitors apart, and a line of explanation.
 */
object MonitorCard {
    fun draw(width: Int, height: Int, number: Int, caption: String): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(BACKGROUND)
        val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = FOREGROUND
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = height / 3f
        }
        val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = MUTED
            textAlign = Paint.Align.CENTER
            textSize = height / 32f
        }
        val centreX = width / 2f
        canvas.drawText(number.toString(), centreX, height / 2f + numberPaint.textSize / 3f, numberPaint)
        canvas.drawText(caption, centreX, height * 0.75f, captionPaint)
        return bitmap
    }

    /** A card with [title] and, under it, [caption], e.g. while a monitor waits for something on the phone. */
    fun drawMessage(width: Int, height: Int, title: String, caption: String): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(BACKGROUND)
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = FOREGROUND
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = height / 18f
        }
        val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = MUTED
            textAlign = Paint.Align.CENTER
            textSize = height / 32f
        }
        val centreX = width / 2f
        canvas.drawText(title, centreX, height * 0.45f, titlePaint)
        canvas.drawText(caption, centreX, height * 0.56f, captionPaint)
        return bitmap
    }

    private val BACKGROUND = Color.rgb(0x1E, 0x1F, 0x24)
    private val FOREGROUND = Color.rgb(0xE6, 0xE6, 0xEA)
    private val MUTED = Color.rgb(0x9A, 0x9C, 0xA6)
}
