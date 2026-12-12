package dev.rajab.linkdesk.screen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Display
import dev.rajab.linkdesk.diagnostics.StageTimer
import dev.rajab.linkdesk.display.FrameSink
import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.display.PointerCursor
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A private Android display the size of the monitor. Android renders the windows shown on it
 * (see [android.app.Presentation]) with the GPU into an [ImageReader]; each finished frame is
 * copied into a bitmap on a frame thread, the mouse pointer is drawn on top, and the result goes
 * to [sink]. Private means only this app can show windows on it.
 *
 * Threading: create, resize, move the pointer and close on the main thread.
 */
class VirtualScreen(context: Context, private val sink: FrameSink, initialSize: FrameSize) : Closeable {
    private val frameThread = HandlerThread("screen-frames").apply { start() }
    private val frameHandler = Handler(frameThread.looper)

    // Main thread.
    var size = initialSize
        private set
    private var reader = newReader(initialSize)
    private val virtualDisplay: VirtualDisplay = context.getSystemService(DisplayManager::class.java)
        .createVirtualDisplay(NAME, initialSize.width, initialSize.height, DENSITY_DPI, reader.surface, PRIVATE)

    val display: Display get() = virtualDisplay.display

    // Written on the main thread, read on the frame thread.
    @Volatile private var cursorX = initialSize.width / 2f
    @Volatile private var cursorY = initialSize.height / 2f
    @Volatile private var pointerVisible = false
    @Volatile private var lastFrameAt = 0L
    private val cursorRepaintPending = AtomicBoolean(false)

    // Frame thread: the screen as Android rendered it, and what sinks get (screen plus pointer).
    private var screenFrame: Bitmap? = null
    private var frame: Bitmap? = null
    private var canvas: Canvas? = null
    private var tightRows: ByteBuffer? = null
    private var drawnCursorBounds: Rect? = null
    private val cursor = PointerCursor(CURSOR_HEIGHT_PX)

    private val copyTimer = StageTimer()
    private val outputTimer = StageTimer()

    fun resize(newSize: FrameSize) {
        if (newSize == size) return
        size = newSize
        val oldReader = reader
        reader = newReader(newSize)
        virtualDisplay.resize(newSize.width, newSize.height, DENSITY_DPI)
        virtualDisplay.surface = reader.surface
        cursorX = cursorX.coerceAtMost(newSize.width - 1f)
        cursorY = cursorY.coerceAtMost(newSize.height - 1f)
        // Closed on the frame thread so it cannot disappear mid-copy.
        frameHandler.post { oldReader.close() }
    }

    /** Shows the pointer at ([x], [y]) in screen pixels. */
    fun moveCursor(x: Float, y: Float) {
        cursorX = x
        cursorY = y
        pointerVisible = true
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
        "screen ${size.width}x${size.height}: copy ${copyTimer.summary()} | outputs ${outputTimer.summary()} | " +
            "last frame ${lastFrameAge()}"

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
    ).apply { setOnImageAvailableListener(::onImageAvailable, frameHandler) }

    private fun lastFrameAge(): String {
        val at = lastFrameAt
        return if (at == 0L) "never" else "${SystemClock.uptimeMillis() - at}ms ago"
    }

    // Frame thread.
    private fun onImageAvailable(source: ImageReader) {
        val image = try {
            source.acquireLatestImage()
        } catch (_: IllegalStateException) {
            null // The reader was closed after a resize.
        } ?: return
        lastFrameAt = SystemClock.uptimeMillis()
        val screen = image.use {
            copyTimer.time {
                val plane = it.planes[0]
                ensureBitmaps(it.width, it.height).also { screen ->
                    copyPlane(plane.buffer, plane.rowStride, it.width, it.height, screen)
                }
            }
        }
        val target = frame ?: return
        canvas?.drawBitmap(screen, 0f, 0f, null)
        drawnCursorBounds = null
        drawCursor(target)
        deliver(target, null)
    }

    private fun ensureBitmaps(width: Int, height: Int): Bitmap {
        val current = screenFrame
        if (current != null && current.width == width && current.height == height) return current
        val screen = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        screenFrame = screen
        frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { canvas = Canvas(it) }
        drawnCursorBounds = null
        return screen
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
        val screen = screenFrame ?: return
        val target = frame ?: return
        val changed = mutableListOf<Rect>()
        drawnCursorBounds?.let {
            canvas?.drawBitmap(screen, it, it, null)
            changed += it
        }
        drawnCursorBounds = null
        drawCursor(target)?.let { changed += it }
        if (changed.isNotEmpty()) deliver(target, changed)
    }

    private fun drawCursor(target: Bitmap): Rect? {
        if (!pointerVisible) return null
        val x = cursorX
        val y = cursorY
        canvas?.let { cursor.draw(it, x, y) }
        return cursor.bounds(x, y, target.width, target.height).also { drawnCursorBounds = it }
    }

    private fun deliver(target: Bitmap, changed: List<Rect>?) = outputTimer.time { sink.onFrame(target, changed) }

    private companion object {
        const val NAME = "LinkDesk"

        /** Android's baseline density: one density-independent pixel is one monitor pixel. */
        const val DENSITY_DPI = 160

        /** No flags: a private display that shows only this app's windows. */
        const val PRIVATE = 0
        const val MAX_IMAGES = 3
        const val CURSOR_HEIGHT_PX = 28
    }
}
