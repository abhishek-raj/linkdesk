package dev.rajab.linkdesk.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import dev.rajab.linkdesk.diagnostics.StageTimer
import dev.rajab.linkdesk.display.FrameSink
import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.display.PointerCursor
import dev.rajab.linkdesk.input.MouseSample
import dev.rajab.linkdesk.input.PointerAction
import dev.rajab.linkdesk.input.PointerTracker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.mozilla.geckoview.GeckoDisplay
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class PageState(
    val url: String = "",
    val title: String = "",
    val loading: Boolean = false,
    val canGoBack: Boolean = false,
    val crashed: Boolean = false,
)

/**
 * One GeckoView page rendered off-screen at a fixed size and delivered as frames.
 *
 * GeckoView renders with the GPU into an [ImageReader] surface; finished frames are copied into
 * a bitmap on a frame thread, the mouse cursor is drawn on top, and the result goes to [sink].
 * Input arrives as captured mouse samples and key events and is replayed into the page.
 *
 * Threading: public methods must be called on the main thread, as GeckoView requires.
 */
class BrowserSession(
    context: Context,
    runtime: GeckoRuntime,
    private val sink: FrameSink,
    initialSize: FrameSize,
) : Closeable {
    private val _page = MutableStateFlow(PageState())
    val page: StateFlow<PageState> = _page.asStateFlow()

    private val session = GeckoSession(
        GeckoSessionSettings.Builder()
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_DESKTOP)
            .build(),
    )
    private val display: GeckoDisplay
    private val frameThread = HandlerThread("browser-frames").apply { start() }
    private val frameHandler = Handler(frameThread.looper)

    // Main thread.
    private var reader: ImageReader? = null
    private var size = initialSize
    private var pointer = PointerTracker(initialSize.width, initialSize.height)
    private var heldButtons = 0
    private var downTime = 0L
    private var keyPresses = 0
    private var keyPressesHandled = 0
    private val imeRestarts = ConcurrentHashMap<Int, Int>()
    private var imeSelectionUpdates = 0

    @Volatile private var lastFrameAt = 0L

    // Written on the main thread, read on the frame thread.
    @Volatile private var cursorX = initialSize.width / 2f
    @Volatile private var cursorY = initialSize.height / 2f
    @Volatile private var pointerVisible = false
    private val cursorRepaintPending = AtomicBoolean(false)

    // Frame thread: the page as GeckoView rendered it, and what sinks get (page plus cursor).
    private var pageFrame: Bitmap? = null
    private var frame: Bitmap? = null
    private var canvas: Canvas? = null
    private var tightRows: ByteBuffer? = null
    private var drawnCursorBounds: Rect? = null
    private val cursor = PointerCursor(CURSOR_HEIGHT_PX)

    private val copyTimer = StageTimer()
    private val outputTimer = StageTimer()

    init {
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) =
                _page.update { it.copy(title = title.orEmpty()) }

            override fun onCrash(session: GeckoSession) = _page.update { it.copy(crashed = true, loading = false) }

            override fun onKill(session: GeckoSession) = _page.update { it.copy(crashed = true, loading = false) }
        }
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) = _page.update { it.copy(loading = true) }

            override fun onPageStop(session: GeckoSession, success: Boolean) = _page.update { it.copy(loading = false) }
        }
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) = _page.update { it.copy(url = url.orEmpty()) }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) =
                _page.update { it.copy(canGoBack = canGoBack) }
        }
        // The page's text fields only receive typed text once the session's text input has a
        // View; without one GeckoView applies the keys to its shadow copy and drops them. The
        // empty delegate keeps the phone's on-screen keyboard out of it.
        session.textInput.setDelegate(object : GeckoSession.TextInputDelegate {
            // Counted for diagnostics: shows whether GeckoView reports focused text fields.
            override fun restartInput(session: GeckoSession, reason: Int) {
                imeRestarts.merge(reason, 1, Int::plus)
            }

            override fun updateSelection(session: GeckoSession, selStart: Int, selEnd: Int, compositionStart: Int, compositionEnd: Int) {
                imeSelectionUpdates++
            }
        })
        session.textInput.setView(KeyTarget(context))
        session.open(runtime)
        display = session.acquireDisplay()
        attachSurface(initialSize)
        session.setActive(true)
        session.setFocused(true)
        // The monitor keeps showing the page while LinkDesk is in the background.
        session.setPriorityHint(GeckoSession.PRIORITY_HIGH)
    }

    fun load(url: String) = session.loadUri(url)

    fun goBack() = session.goBack()

    fun reload() = session.reload()

    /** Renders at a new size from now on, e.g. a monitor's resolution. */
    fun resize(newSize: FrameSize) {
        if (newSize == size) return
        releaseButtons()
        size = newSize
        pointer = PointerTracker(newSize.width, newSize.height)
        attachSurface(newSize)
    }

    fun sendKey(original: KeyEvent) {
        // GeckoView reads the event later, but the accessibility service recycles it on return.
        val event = KeyEvent(original)
        val input = session.textInput
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                keyPresses++
                if (input.onKeyDown(event.keyCode, event)) keyPressesHandled++
            }
            KeyEvent.ACTION_UP -> input.onKeyUp(event.keyCode, event)
        }
    }

    fun sendMouse(sample: MouseSample) {
        for (action in pointer.process(sample)) {
            when (action) {
                is PointerAction.Moved -> {
                    moveCursor(action.x, action.y)
                    if (heldButtons == 0) dispatchHover() else dispatchButtons(MotionEvent.ACTION_MOVE)
                }
                is PointerAction.Pressed -> {
                    val first = heldButtons == 0
                    heldButtons = heldButtons or action.button.androidMask
                    if (first) {
                        downTime = SystemClock.uptimeMillis()
                        dispatchButtons(MotionEvent.ACTION_DOWN)
                    }
                }
                is PointerAction.Released -> {
                    heldButtons = heldButtons and action.button.androidMask.inv()
                    if (heldButtons == 0) dispatchButtons(MotionEvent.ACTION_UP)
                }
                is PointerAction.Scrolled -> dispatchScroll(action.steps)
            }
        }
    }

    /** Releases held mouse buttons, e.g. when input capture stops mid-drag. */
    fun releasePointer() = releaseButtons()

    /** Delivers the current frame whole, e.g. when this page becomes what the monitor shows. */
    fun requestRedraw() {
        frameHandler.post {
            val current = frame ?: return@post
            deliver(current, null)
        }
    }

    fun debugSummary(): String =
        "browser: copy ${copyTimer.summary()} | outputs ${outputTimer.summary()} | " +
            "keys=$keyPresses handled=$keyPressesHandled ime restarts=$imeRestarts selections=$imeSelectionUpdates | " +
            "last frame ${lastFrameAge()} | page=${_page.value}"

    private fun lastFrameAge(): String {
        val at = lastFrameAt
        return if (at == 0L) "never" else "${SystemClock.uptimeMillis() - at}ms ago"
    }

    override fun close() {
        display.surfaceDestroyed()
        session.releaseDisplay(display)
        session.textInput.setView(null)
        session.close()
        val oldReader = reader
        reader = null
        frameHandler.post { oldReader?.close() }
        frameThread.quitSafely()
    }

    private fun attachSurface(newSize: FrameSize) {
        val newReader = ImageReader.newInstance(
            newSize.width,
            newSize.height,
            PixelFormat.RGBA_8888,
            MAX_IMAGES,
            HardwareBuffer.USAGE_CPU_READ_OFTEN or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        newReader.setOnImageAvailableListener(::onImageAvailable, frameHandler)
        display.surfaceChanged(
            GeckoDisplay.SurfaceInfo.Builder(newReader.surface).size(newSize.width, newSize.height).build(),
        )
        val oldReader = reader
        reader = newReader
        // Closed on the frame thread so it cannot disappear mid-copy.
        frameHandler.post { oldReader?.close() }
    }

    // Frame thread.
    private fun onImageAvailable(source: ImageReader) {
        val image = try {
            source.acquireLatestImage()
        } catch (_: IllegalStateException) {
            null // The reader was closed after a resize.
        } ?: return
        lastFrameAt = SystemClock.uptimeMillis()
        val page = image.use {
            copyTimer.time {
                val plane = it.planes[0]
                ensureBitmaps(it.width, it.height).also { page ->
                    copyPlane(plane.buffer, plane.rowStride, it.width, it.height, page)
                }
            }
        }
        val target = frame ?: return
        canvas?.drawBitmap(page, 0f, 0f, null)
        drawnCursorBounds = null
        drawCursor(target)
        deliver(target, null)
    }

    private fun ensureBitmaps(width: Int, height: Int): Bitmap {
        val current = pageFrame
        if (current != null && current.width == width && current.height == height) return current
        val page = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        pageFrame = page
        frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { canvas = Canvas(it) }
        drawnCursorBounds = null
        return page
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

    private fun moveCursor(x: Float, y: Float) {
        cursorX = x
        cursorY = y
        pointerVisible = true
        if (cursorRepaintPending.compareAndSet(false, true)) frameHandler.post(::repaintCursor)
    }

    // Frame thread. Repaints only the cursor's old and new spots.
    private fun repaintCursor() {
        cursorRepaintPending.set(false)
        val page = pageFrame ?: return
        val target = frame ?: return
        val changed = mutableListOf<Rect>()
        drawnCursorBounds?.let {
            canvas?.drawBitmap(page, it, it, null)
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

    private fun releaseButtons() {
        if (heldButtons == 0) return
        heldButtons = 0
        dispatchButtons(MotionEvent.ACTION_UP)
        pointer.releaseAll()
    }

    private fun dispatchHover() =
        session.panZoomController.onMotionEvent(mouseEvent(MotionEvent.ACTION_HOVER_MOVE, verticalScroll = 0f))

    private fun dispatchButtons(action: Int) =
        session.panZoomController.onTouchEvent(mouseEvent(action, verticalScroll = 0f))

    private fun dispatchScroll(steps: Int) =
        session.panZoomController.onMotionEvent(mouseEvent(MotionEvent.ACTION_SCROLL, steps.toFloat()))

    /** A mouse event at the cursor, in surface pixels, as GeckoView expects from a real mouse. */
    private fun mouseEvent(action: Int, verticalScroll: Float): MotionEvent {
        val now = SystemClock.uptimeMillis()
        val properties = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        }
        val coords = MotionEvent.PointerCoords().apply {
            x = cursorX
            y = cursorY
            pressure = if (heldButtons != 0) 1f else 0f
            setAxisValue(MotionEvent.AXIS_VSCROLL, verticalScroll)
        }
        val gestureStart = if (heldButtons != 0 || action == MotionEvent.ACTION_UP) downTime else now
        return MotionEvent.obtain(
            gestureStart, now, action, 1, arrayOf(properties), arrayOf(coords),
            0, heldButtons, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0,
        )
    }

    private companion object {
        const val MAX_IMAGES = 3
        const val CURSOR_HEIGHT_PX = 28
    }
}

/** Never attached to a window, so [post] has to bypass the View's queue, which would hold tasks forever. */
private class KeyTarget(context: Context) : View(context) {
    private val main = Handler(Looper.getMainLooper())

    override fun post(action: Runnable): Boolean = main.post(action)
}
