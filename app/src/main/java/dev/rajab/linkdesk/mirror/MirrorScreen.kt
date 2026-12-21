package dev.rajab.linkdesk.mirror

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import dev.rajab.linkdesk.diagnostics.RateMeter
import dev.rajab.linkdesk.display.CursorOverlay
import dev.rajab.linkdesk.display.CursorShape
import dev.rajab.linkdesk.display.FrameRatePolicy
import dev.rajab.linkdesk.display.FrameSink
import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.display.MonitorCard
import dev.rajab.linkdesk.display.PlaneCopier
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The phone's screen on a monitor: a MediaProjection mirrors the phone's display into a virtual
 * display at [MirrorLayout.capture] size, whose frames an [ImageReader] hands to a frame thread.
 * Each is copied into a monitor-sized frame, centred between black bars, the pointer drawn on top,
 * and sent to [sink] as a change of the picture's area only. Before and between captures it shows
 * a message card instead.
 *
 * Frames are taken at most [maxFps] times a second, always ending with the latest one; the monitor
 * output itself skips the parts of a frame that did not change.
 *
 * Threading: start, relayout, stop, messages and the pointer on the main thread.
 */
class MirrorScreen(private val sink: FrameSink) : Closeable {
    private val frameThread = HandlerThread("mirror-frames").apply { start() }
    private val frameHandler = Handler(frameThread.looper)

    /** At most this many frames a second are taken. Any thread. */
    @Volatile
    var maxFps: Int = FrameRatePolicy.NORMAL_FPS

    // Main thread.
    private var display: VirtualDisplay? = null

    // Written on the main thread, read on the frame thread.
    @Volatile private var reader: ImageReader? = null
    @Volatile private var cursorX = 0f
    @Volatile private var cursorY = 0f
    @Volatile private var pointerVisible = false
    private val cursorRepaintPending = AtomicBoolean(false)

    // Frame thread: the frame, where the phone's picture goes in it (null while a message shows),
    // and the pointer over it.
    private var frame: Bitmap? = null
    private var canvas: Canvas? = null
    private var frameLayout: MirrorLayout? = null
    private var content: Bitmap? = null
    private val planes = PlaneCopier()
    private val cursor = CursorOverlay()
    private val copyExactly = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }

    // Frame thread: a line across the bottom of the picture, e.g. why clicks do nothing now.
    private var notice: String? = null
    private val noticeBackground = Paint().apply { color = NOTICE_COLOR }
    private val noticeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
    }

    // Frame thread: frame pacing.
    private var lastTakenAt = 0L
    private var catchUpScheduled = false
    private val catchUp = Runnable {
        catchUpScheduled = false
        takeLatestFrame()
    }
    private val frameRate = RateMeter()

    /** Mirrors [projection]'s display, laid out as [layout]; false if Android refused. */
    fun start(projection: MediaProjection, layout: MirrorLayout, densityDpi: Int): Boolean {
        stop()
        val newReader = newReader(layout.capture)
        val created = try {
            projection.createVirtualDisplay(
                NAME, layout.capture.width, layout.capture.height, densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, newReader.surface, null, null,
            )
        } catch (e: RuntimeException) {
            null
        }
        if (created == null) {
            newReader.close()
            return false
        }
        display = created
        reader = newReader
        frameHandler.post { prepareFrame(layout) }
        return true
    }

    /** The phone turned or the monitor changed: captures at [layout]'s size from now on. */
    fun relayout(layout: MirrorLayout, densityDpi: Int) {
        val current = display ?: return
        val oldReader = reader
        val newReader = newReader(layout.capture)
        reader = newReader
        current.resize(layout.capture.width, layout.capture.height, densityDpi)
        current.surface = newReader.surface
        // Closed on the frame thread so it cannot disappear mid-copy.
        frameHandler.post {
            oldReader?.close()
            prepareFrame(layout)
        }
    }

    /** Stops capturing; the last picture stays until a message or a new capture replaces it. */
    fun stop() {
        display?.release()
        display = null
        val oldReader = reader
        reader = null
        frameHandler.post {
            oldReader?.close()
            frameLayout = null
        }
    }

    /** Shows a card with [title] and [caption] at [size] instead of the phone's screen. */
    fun showMessage(size: FrameSize, title: String, caption: String) {
        frameHandler.post {
            frameLayout = null
            val target = ensureFrame(size)
            val card = MonitorCard.drawMessage(size.width, size.height, title, caption)
            canvas?.drawBitmap(card, 0f, 0f, copyExactly)
            card.recycle()
            cursor.forget()
            drawCursor(target)
            deliver(target, null)
        }
    }

    /** Shows [text] in a strip across the bottom of the phone's picture, or none (null). */
    fun setNotice(text: String?) {
        frameHandler.post {
            if (text == notice) return@post
            notice = text
            recompose()
        }
    }

    /** Shows the pointer at ([x], [y]) in monitor pixels. */
    fun moveCursor(x: Float, y: Float) {
        cursorX = x
        cursorY = y
        pointerVisible = true
        if (cursorRepaintPending.compareAndSet(false, true)) frameHandler.post(::repaintCursor)
    }

    fun hideCursor() {
        if (!pointerVisible) return
        pointerVisible = false
        if (cursorRepaintPending.compareAndSet(false, true)) frameHandler.post(::repaintCursor)
    }

    /** Draws the pointer [heightPx] tall from now on, leaving no trail of the old one. */
    fun setCursorHeight(heightPx: Int) {
        frameHandler.post {
            if (heightPx == cursor.heightPx) return@post
            val target = frame
            val changed = mutableListOf<Rect>()
            canvas?.let { cursor.erase(it) }?.let { changed += it }
            cursor.setHeight(heightPx)
            if (target == null) return@post
            drawCursor(target)?.let { changed += it }
            if (changed.isNotEmpty()) deliver(target, changed)
        }
    }

    /** Delivers the current frame whole, e.g. when a monitor starts showing it. */
    fun requestRedraw() {
        frameHandler.post { frame?.let { deliver(it, null) } }
    }

    fun debugSummary(): String =
        "mirror ${frameLayout?.let { "${it.capture.width}x${it.capture.height} in ${it.monitor.width}x${it.monitor.height}" } ?: "not capturing"}, " +
            "limit $maxFps fps: ${frameRate.perSecond()} frames/s"

    override fun close() {
        stop()
        frameThread.quitSafely()
    }

    private fun newReader(size: FrameSize) = ImageReader.newInstance(
        size.width,
        size.height,
        PixelFormat.RGBA_8888,
        MAX_IMAGES,
        HardwareBuffer.USAGE_CPU_READ_OFTEN or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
    ).apply { setOnImageAvailableListener({ onImageAvailable() }, frameHandler) }

    // Frame thread: a black frame of the monitor's size, ready for the phone's picture.
    private fun prepareFrame(layout: MirrorLayout) {
        frameLayout = layout
        val target = ensureFrame(layout.monitor)
        canvas?.drawColor(Color.BLACK, PorterDuff.Mode.SRC)
        cursor.forget()
        drawCursor(target)
        deliver(target, null)
    }

    // Frame thread. Frames arriving faster than the limit wait in the reader; the latest is taken
    // when the limit allows, so the last frame of a burst is never lost.
    private fun onImageAvailable() {
        val nextAllowed = lastTakenAt + 1000L / maxFps.coerceAtLeast(1)
        if (SystemClock.uptimeMillis() >= nextAllowed) {
            takeLatestFrame()
        } else if (!catchUpScheduled) {
            catchUpScheduled = true
            frameHandler.postAtTime(catchUp, nextAllowed)
        }
    }

    // Frame thread.
    private fun takeLatestFrame() {
        val image = try {
            reader?.acquireLatestImage()
        } catch (_: IllegalStateException) {
            null // The reader was closed after a relayout.
        } ?: return
        lastTakenAt = SystemClock.uptimeMillis()
        frameRate.mark(lastTakenAt)
        image.use {
            val layout = frameLayout ?: return
            val target = frame ?: return
            val canvas = canvas ?: return
            // A frame from before a relayout, at the old size.
            if (it.width != layout.capture.width || it.height != layout.capture.height) return
            val changed = mutableListOf<Rect>()
            // The pointer may be over a bar, which the copy does not cover.
            cursor.erase(canvas)?.let(changed::add)
            val picture = content?.takeIf { bitmap -> bitmap.width == it.width && bitmap.height == it.height }
                ?: Bitmap.createBitmap(it.width, it.height, Bitmap.Config.ARGB_8888).also { bitmap ->
                    content?.recycle()
                    content = bitmap
                }
            val plane = it.planes[0]
            planes.copy(plane.buffer, plane.rowStride, it.width, it.height, picture)
            canvas.drawBitmap(picture, layout.left.toFloat(), layout.top.toFloat(), copyExactly)
            changed += Rect(layout.left, layout.top, layout.left + it.width, layout.top + it.height)
            drawNotice(canvas, layout)?.let(changed::add)
            drawCursor(target)?.let(changed::add)
            deliver(target, changed)
        }
    }

    // Frame thread: the whole frame again from the last picture, e.g. when the notice changes.
    private fun recompose() {
        val layout = frameLayout ?: return
        val target = frame ?: return
        val canvas = canvas ?: return
        canvas.drawColor(Color.BLACK, PorterDuff.Mode.SRC)
        content?.takeIf { it.width == layout.capture.width && it.height == layout.capture.height }?.let {
            canvas.drawBitmap(it, layout.left.toFloat(), layout.top.toFloat(), copyExactly)
        }
        drawNotice(canvas, layout)
        cursor.forget()
        drawCursor(target)
        deliver(target, null)
    }

    // The notice's strip across the monitor's bottom, if there is a notice; returns where.
    private fun drawNotice(canvas: Canvas, layout: MirrorLayout): Rect? {
        val text = notice ?: return null
        val height = layout.monitor.height / NOTICE_HEIGHT_DIVISOR
        val strip = Rect(0, layout.monitor.height - height, layout.monitor.width, layout.monitor.height)
        canvas.drawRect(strip, noticeBackground)
        noticeText.textSize = height * 0.42f
        // Narrow monitors: smaller text rather than cut off.
        val width = noticeText.measureText(text)
        if (width > layout.monitor.width * 0.96f) noticeText.textSize *= layout.monitor.width * 0.96f / width
        val baseline = strip.exactCenterY() - (noticeText.descent() + noticeText.ascent()) / 2
        canvas.drawText(text, strip.exactCenterX(), baseline, noticeText)
        return strip
    }

    private fun ensureFrame(size: FrameSize): Bitmap {
        val current = frame
        if (current != null && current.width == size.width && current.height == size.height) return current
        return Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).also {
            frame = it
            canvas = Canvas(it)
            cursor.forget()
        }
    }

    // Frame thread. Repaints only the pointer's old and new spots.
    private fun repaintCursor() {
        cursorRepaintPending.set(false)
        val target = frame ?: return
        val changed = mutableListOf<Rect>()
        canvas?.let { cursor.erase(it) }?.let { changed += it }
        drawCursor(target)?.let { changed += it }
        if (changed.isNotEmpty()) deliver(target, changed)
    }

    private fun drawCursor(target: Bitmap): Rect? {
        if (!pointerVisible) return null
        return canvas?.let { cursor.draw(target, it, cursorX, cursorY, CursorShape.ARROW) }
    }

    private fun deliver(target: Bitmap, changed: List<Rect>?) = sink.onFrame(target, changed)

    private companion object {
        const val NAME = "LinkDesk phone mirror"
        const val MAX_IMAGES = 3
        const val NOTICE_HEIGHT_DIVISOR = 16
        val NOTICE_COLOR = Color.rgb(0x8C, 0x1D, 0x18)
    }
}
