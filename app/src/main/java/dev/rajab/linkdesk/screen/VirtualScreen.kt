package dev.rajab.linkdesk.screen

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Display
import dev.rajab.linkdesk.diagnostics.RateMeter
import dev.rajab.linkdesk.diagnostics.StageTimer
import dev.rajab.linkdesk.display.CursorShape
import dev.rajab.linkdesk.display.FrameRatePolicy
import dev.rajab.linkdesk.display.FrameSink
import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.display.PointerCursor
import dev.rajab.linkdesk.display.PointerSize
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A private Android display the size of the monitor. Android renders the windows shown on it
 * (see [android.app.Presentation]) with the GPU into an [ImageReader]; each finished frame is
 * copied once into a bitmap on a frame thread, the mouse pointer is drawn on top in the shape the
 * window asks for (see [setCursorShape]), and the result goes to [sink]. Private means only this app can show windows on it.
 *
 * Frames are taken at most [maxFps] times a second, always ending with the latest one. While
 * [setPaused], Android stops compositing the display at all.
 *
 * Threading: create, resize, pause, move the pointer and close on the main thread.
 */
class VirtualScreen(context: Context, private val sink: FrameSink, initialSize: FrameSize) : Closeable {
    private val frameThread = HandlerThread("screen-frames").apply { start() }
    private val frameHandler = Handler(frameThread.looper)

    // Main thread.
    var size = initialSize
        private set

    // Written on the main thread, read on the frame thread: a paused screen delivers nothing, not
    // even frames it took just before, so another screen can own the sink meanwhile.
    @Volatile private var paused = false

    // Written on the main thread, read on the frame thread.
    @Volatile private var reader = newReader(initialSize)
    // No flags (PRIVATE) is valid but not one of the named flags lint expects.
    @SuppressLint("WrongConstant")
    private val virtualDisplay: VirtualDisplay = context.getSystemService(DisplayManager::class.java)
        .createVirtualDisplay(NAME, initialSize.width, initialSize.height, DENSITY_DPI, reader.surface, PRIVATE)

    val display: Display get() = virtualDisplay.display

    /** At most this many frames a second are taken; see [FrameRatePolicy]. Any thread. */
    @Volatile
    var maxFps: Int = FrameRatePolicy.NORMAL_FPS

    // Written on the main thread, read on the frame thread.
    @Volatile private var cursorX = initialSize.width / 2f
    @Volatile private var cursorY = initialSize.height / 2f
    @Volatile private var pointerVisible = false
    @Volatile private var cursorShape = CursorShape.ARROW
    @Volatile private var lastFrameAt = 0L
    private val cursorRepaintPending = AtomicBoolean(false)

    // Frame thread: the frame sinks get, with the pointer drawn in, and the pixels under the pointer.
    private var frame: Bitmap? = null
    private var canvas: Canvas? = null
    private var tightRows: ByteBuffer? = null
    private var cursorHeightPx = PointerSize.NORMAL.heightPx
    private var cursor = PointerCursor(cursorHeightPx)
    private var underCursor = patchFor(cursor)
    private var underCursorCanvas = Canvas(underCursor)
    private var drawnCursorBounds: Rect? = null
    private val copyExactly = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
    private val patchRect = Rect()

    // Frame thread: frame pacing.
    private var lastTakenAt = 0L
    private var catchUpScheduled = false
    private val catchUp = Runnable {
        catchUpScheduled = false
        takeLatestFrame()
    }

    private val copyTimer = StageTimer()
    private val outputTimer = StageTimer()
    private val frameCpuTimer = StageTimer()
    private val frameRate = RateMeter()

    fun resize(newSize: FrameSize) {
        if (newSize == size) return
        size = newSize
        val oldReader = reader
        reader = newReader(newSize)
        virtualDisplay.resize(newSize.width, newSize.height, DENSITY_DPI)
        if (!paused) virtualDisplay.surface = reader.surface
        cursorX = cursorX.coerceAtMost(newSize.width - 1f)
        cursorY = cursorY.coerceAtMost(newSize.height - 1f)
        // Closed on the frame thread so it cannot disappear mid-copy.
        frameHandler.post { oldReader.close() }
    }

    /**
     * Stops (or resumes) rendering while nobody can see the display. Android does not composite
     * a virtual display without a surface, so no frames are produced or copied meanwhile.
     */
    fun setPaused(pause: Boolean) {
        if (pause == paused) return
        paused = pause
        virtualDisplay.surface = if (pause) null else reader.surface
        if (!pause) requestRedraw()
    }

    /** Shows the pointer at ([x], [y]) in screen pixels. */
    fun moveCursor(x: Float, y: Float) {
        cursorX = x
        cursorY = y
        pointerVisible = true
        if (cursorRepaintPending.compareAndSet(false, true)) frameHandler.post(::repaintCursor)
    }

    /**
     * Draws the pointer [heightPx] tall from now on (see [PointerSize]); every shape scales
     * around its hotspot. Main thread.
     */
    fun setCursorHeight(heightPx: Int) {
        frameHandler.post {
            if (heightPx == cursorHeightPx) return@post
            // Puts back what the old pointer covered before the patch is replaced, so no trail stays.
            val target = frame
            val changed = mutableListOf<Rect>()
            drawnCursorBounds?.let { old ->
                patchRect.set(0, 0, old.width(), old.height())
                canvas?.drawBitmap(underCursor, patchRect, old, copyExactly)
                changed += old
            }
            drawnCursorBounds = null
            cursorHeightPx = heightPx
            cursor = PointerCursor(heightPx)
            underCursor.recycle()
            underCursor = patchFor(cursor)
            underCursorCanvas = Canvas(underCursor)
            if (target == null) return@post
            drawCursor(target)?.let { changed += it }
            if (changed.isNotEmpty()) deliver(target, changed)
        }
    }

    /** Draws the pointer in [shape] from now on, e.g. a hand over a link. */
    fun setCursorShape(shape: CursorShape) {
        if (shape == cursorShape) return
        cursorShape = shape
        if (pointerVisible && cursorRepaintPending.compareAndSet(false, true)) frameHandler.post(::repaintCursor)
    }

    /** Hides the pointer until it moves again. */
    fun hideCursor() {
        if (!pointerVisible) return
        pointerVisible = false
        if (cursorRepaintPending.compareAndSet(false, true)) frameHandler.post(::repaintCursor)
    }

    /** Delivers the current frame whole, e.g. when this screen becomes what the monitor shows. */
    fun requestRedraw() {
        frameHandler.post {
            val current = frame ?: return@post
            deliver(current, null)
        }
    }

    fun debugSummary(): String =
        "screen ${size.width}x${size.height}${if (paused) " (paused)" else ""}, limit $maxFps fps: " +
            "${frameRate.perSecond()} frames/s | copy ${copyTimer.summary()} | " +
            "frame CPU ${frameCpuTimer.summary()} | outputs ${outputTimer.summary()} | last frame ${lastFrameAge()}"

    override fun close() {
        virtualDisplay.release()
        val oldReader = reader
        frameHandler.post { oldReader.close() }
        frameThread.quitSafely()
    }

    private fun newReader(size: FrameSize) = ImageReader.newInstance(
        size.width,
        size.height,
        PixelFormat.RGBA_8888,
        MAX_IMAGES,
        HardwareBuffer.USAGE_CPU_READ_OFTEN or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
    ).apply { setOnImageAvailableListener({ onImageAvailable() }, frameHandler) }

    private fun lastFrameAge(): String {
        val at = lastFrameAt
        return if (at == 0L) "never" else "${SystemClock.uptimeMillis() - at}ms ago"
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
            reader.acquireLatestImage()
        } catch (_: IllegalStateException) {
            null // The reader was closed after a resize.
        } ?: return
        val cpuStart = Debug.threadCpuTimeNanos()
        lastTakenAt = SystemClock.uptimeMillis()
        lastFrameAt = lastTakenAt
        frameRate.mark(lastTakenAt)
        val target = image.use {
            copyTimer.time {
                val plane = it.planes[0]
                ensureFrame(it.width, it.height).also { target ->
                    copyPlane(plane.buffer, plane.rowStride, it.width, it.height, target)
                }
            }
        }
        // The copy replaced the whole frame, pointer included.
        drawnCursorBounds = null
        drawCursor(target)
        deliver(target, null)
        frameCpuTimer.record(Debug.threadCpuTimeNanos() - cpuStart)
    }

    private fun ensureFrame(width: Int, height: Int): Bitmap {
        val current = frame
        if (current != null && current.width == width && current.height == height) return current
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            frame = it
            canvas = Canvas(it)
            drawnCursorBounds = null
        }
    }

    /** Copies RGBA rows into [target], whose ARGB_8888 memory layout is also R, G, B, A. */
    private fun copyPlane(buffer: ByteBuffer, rowStride: Int, width: Int, height: Int, target: Bitmap) {
        val rowBytes = width * 4
        if (rowStride == rowBytes) {
            buffer.rewind()
            target.copyPixelsFromBuffer(buffer)
            return
        }
        val tight = tightRows?.takeIf { it.capacity() == rowBytes * height }
            ?: ByteBuffer.allocateDirect(rowBytes * height).also { tightRows = it }
        tight.clear()
        for (row in 0 until height) {
            buffer.limit(row * rowStride + rowBytes)
            buffer.position(row * rowStride)
            tight.put(buffer)
        }
        tight.rewind()
        target.copyPixelsFromBuffer(tight)
    }

    // Frame thread. Repaints only the pointer's old and new spots.
    private fun repaintCursor() {
        cursorRepaintPending.set(false)
        val target = frame ?: return
        val changed = mutableListOf<Rect>()
        drawnCursorBounds?.let { old ->
            // Put back what the pointer covered.
            patchRect.set(0, 0, old.width(), old.height())
            canvas?.drawBitmap(underCursor, patchRect, old, copyExactly)
            changed += old
        }
        drawnCursorBounds = null
        drawCursor(target)?.let { changed += it }
        if (changed.isNotEmpty()) deliver(target, changed)
    }

    /** Saves the pixels the pointer will cover, then draws it. */
    private fun drawCursor(target: Bitmap): Rect? {
        if (!pointerVisible) return null
        val x = cursorX
        val y = cursorY
        val shape = cursorShape
        val bounds = cursor.bounds(x, y, target.width, target.height, shape)
        if (bounds.isEmpty) return null
        patchRect.set(0, 0, bounds.width(), bounds.height())
        underCursorCanvas.drawBitmap(target, bounds, patchRect, copyExactly)
        canvas?.let { cursor.draw(it, x, y, shape) }
        drawnCursorBounds = bounds
        return bounds
    }

    // Room for the pixels under the largest shape away from the frame's edges, where its bounds
    // are clipped, with a pixel for rounding.
    private fun patchFor(cursor: PointerCursor): Bitmap {
        val (width, height) = cursor.largestSize()
        return Bitmap.createBitmap(width + 1, height + 1, Bitmap.Config.ARGB_8888)
    }

    private fun deliver(target: Bitmap, changed: List<Rect>?) {
        if (paused) return
        outputTimer.time { sink.onFrame(target, changed) }
    }

    private companion object {
        const val NAME = "LinkDesk"

        /** Android's baseline density: one density-independent pixel is one monitor pixel. */
        const val DENSITY_DPI = 160

        /** No flags: a private display that shows only this app's windows. */
        const val PRIVATE = 0
        const val MAX_IMAGES = 3
    }
}
