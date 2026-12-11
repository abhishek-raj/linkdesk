package dev.rajab.linkdesk.terminal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.KeyEvent
import com.termux.terminal.KeyHandler
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TextStyle
import com.termux.view.TerminalRenderer
import dev.rajab.linkdesk.diagnostics.StageTimer
import dev.rajab.linkdesk.display.FrameSink
import dev.rajab.linkdesk.input.MouseBatcher
import dev.rajab.linkdesk.input.MouseSample
import dev.rajab.linkdesk.input.PointerAction
import dev.rajab.linkdesk.input.PointerTracker
import dev.rajab.linkdesk.ssh.PtySize
import dev.rajab.linkdesk.ssh.ShellChannel
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Runs a terminal emulator against a remote shell and renders it into fixed-size frames.
 *
 * Threading: the emulator, renderer and frame are confined to one terminal thread. A reader
 * thread feeds remote output to it, and a writer thread sends input, so slow network I/O
 * never stalls rendering. Public methods may be called from any thread.
 */
class RemoteTerminal(
    private val channel: ShellChannel,
    initialRenderer: TerminalRenderer,
    initialLayout: TerminalLayout,
    private val sink: FrameSink,
    private val listener: Listener,
) : Closeable {

    interface Listener {
        /** Called on the terminal thread. */
        fun onTitleChanged(title: String?)

        /** Called on the terminal thread when the character grid is first set up and when it changes. */
        fun onGridChanged(columns: Int, rows: Int)

        /** Called once, on the terminal thread, when the remote side ends the session; not after [close]. */
        fun onClosed(error: Throwable?)
    }

    private val closed = AtomicBoolean(false)

    // The emulator calls back into ChannelOutput from its own constructor, before this object's
    // later fields exist; callbacks are ignored until start(), which renders the first frame anyway.
    @Volatile
    private var started = false

    // Pipeline counters, reported by debugSummary() for diagnosing a stalled terminal.
    private val bytesRead = AtomicLong()
    private val postsDropped = AtomicLong()
    private val renderRequests = AtomicLong()
    private val renders = AtomicLong()
    private val mouseQueueTimer = StageTimer()
    private val drawTimer = StageTimer()
    private val outputTimer = StageTimer()
    private val mouseToFrameTimer = StageTimer()

    // Terminal thread only: when the oldest pointer move not yet shown arrived, or 0.
    private var pendingMoveSinceNanos = 0L
    private val terminalThread = HandlerThread("terminal").apply { start() }
    private val handler = Handler(terminalThread.looper)
    private val writer: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "terminal-writer") }
    private val reader = Thread(::readLoop, "terminal-reader")

    private val emulator = TerminalEmulator(
        ChannelOutput(),
        initialLayout.columns,
        initialLayout.rows,
        initialLayout.cellWidthPx.roundToInt(),
        initialLayout.cellHeightPx,
        TRANSCRIPT_ROWS,
        EmulatorClient,
    )
    // Replaced on resize and text size changes; confined to the terminal thread afterwards.
    private var renderer = initialRenderer
    private var layout = initialLayout
    // The rendered text alone, kept so the mouse cursor can move without re-rendering text.
    private var textFrame = createFrame(initialLayout)
    private var textCanvas = Canvas(textFrame)
    // What sinks receive: the text with the mouse cursor on top.
    private var frame = createFrame(initialLayout)
    private var canvas = Canvas(frame)
    private var pointer = PointerTracker(initialLayout.widthPx, initialLayout.heightPx)
    private val mouse = MouseReporter()
    private var cursor = PointerCursor(initialLayout.cellHeightPx)

    private var pointerVisible = false

    // Terminal thread only. What the next render must update.
    private var textChanged = true
    private var fullFrameNeeded = true
    private var previousRowSignatures: LongArray? = null
    private var drawnCursorBounds: Rect? = null

    private val mouseBatcher = MouseBatcher()

    // Troubleshooting fallback: re-render everything and send whole frames, as before
    // change tracking existed. Terminal thread only.
    private var fullRedraw = false

    /** Scrollback position: 0 shows the live screen, negative values show older output. */
    private var topRow = 0
    private var renderScheduled = false
    private var lastRenderAt = 0L
    private val renderRunnable = Runnable(::render)

    fun start() {
        started = true
        reader.start()
        post { listener.onGridChanged(layout.columns, layout.rows) }
        requestRedraw()
    }

    fun sendKey(key: KeyInput) = post {
        val bytes = TerminalKeyEncoder.encode(key, keyModes()) ?: return@post
        scrollTo(0)
        send(bytes)
    }

    /** Mice report hundreds of times a second; samples are merged until the terminal thread is free. */
    fun sendMouse(sample: MouseSample) {
        if (mouseBatcher.add(sample)) post(::processMouse)
    }

    /** Releases held mouse buttons, e.g. when input capture stops mid-drag. */
    fun releasePointer() = post {
        pointer.releaseAll().forEach(::handlePointerAction)
    }

    /** Re-renders and sends the whole frame every time if [enabled], bypassing change tracking. */
    fun setFullRedraw(enabled: Boolean) = post {
        fullRedraw = enabled
        markFullFrame()
    }

    /** Delivers a complete frame to the sinks, e.g. for a newly attached display. */
    fun requestRedraw() = post(::markFullFrame)

    /** Renders at a new frame size from now on, e.g. a monitor's resolution; the grid follows. */
    fun resize(widthPx: Int, heightPx: Int) = post {
        applyLayout(TerminalLayout(widthPx, heightPx, layout.cellWidthPx, layout.cellHeightPx))
    }

    /** Switches to a new font size in pixels; the grid gains or loses rows and columns to fit. */
    fun setTextSize(textSizePx: Int) = post {
        val newRenderer = TerminalRenderer(textSizePx, Typeface.MONOSPACE)
        renderer = newRenderer
        cursor = PointerCursor(newRenderer.fontLineSpacing)
        applyLayout(TerminalLayout(layout.widthPx, layout.heightPx, newRenderer.fontWidth, newRenderer.fontLineSpacing))
        // The grid may be unchanged while the glyphs still need redrawing.
        markFullFrame()
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) releaseResources()
    }

    private fun readLoop() {
        val buffer = ByteArray(READ_BUFFER_BYTES)
        val error = try {
            while (true) {
                val count = channel.input.read(buffer)
                if (count < 0) break
                bytesRead.addAndGet(count.toLong())
                val chunk = buffer.copyOf(count)
                post {
                    emulator.append(chunk, chunk.size)
                    markTextChanged()
                }
            }
            null
        } catch (e: IOException) {
            e
        }
        post { finish(error) }
    }

    private fun finish(error: Throwable?) {
        if (closed.compareAndSet(false, true)) {
            releaseResources()
            listener.onClosed(error)
        }
    }

    private fun releaseResources() {
        // Closing talks to the server, and close() may be called from the main thread.
        Thread({ runCatching { channel.close() } }, "terminal-close").start()
        writer.shutdownNow()
        terminalThread.quitSafely()
    }

    private fun send(bytes: ByteArray) = onWriter {
        channel.output.write(bytes)
        channel.output.flush()
    }

    /** Runs network I/O off the terminal thread, in submission order. */
    private fun onWriter(block: () -> Unit) {
        if (closed.get()) return
        try {
            writer.execute {
                try {
                    block()
                } catch (e: IOException) {
                    post { finish(e) }
                }
            }
        } catch (_: RejectedExecutionException) {
            // Closed concurrently; the work is no longer wanted.
        }
    }

    private fun processMouse() {
        val now = SystemClock.uptimeMillis()
        for (sample in mouseBatcher.drain()) {
            if (sample.eventTimeMs > 0) mouseQueueTimer.record((now - sample.eventTimeMs) * 1_000_000)
            pointer.process(sample).forEach(::handlePointerAction)
        }
    }

    private fun handlePointerAction(action: PointerAction) {
        if (action is PointerAction.Moved) {
            if (pendingMoveSinceNanos == 0L) pendingMoveSinceNanos = System.nanoTime()
            pointerVisible = true
            scheduleRender()
        }
        val cell = layout.cellAt(pointer.x, pointer.y)
        val modes = MouseModes(emulator.isMouseTrackingActive, emulator.isAlternateBufferActive)
        for (command in mouse.translate(action, cell, modes)) {
            when (command) {
                is MouseCommand.Report ->
                    emulator.sendMouseEvent(command.button, command.cell.column, command.cell.row, command.pressed)
                is MouseCommand.ArrowKeys -> {
                    val keyCode = if (command.up) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN
                    val keys = keyModes()
                    val code = KeyHandler.getCode(keyCode, 0, keys.cursorKeysApplication, keys.keypadApplication)
                    send(code.repeat(command.count).toByteArray(Charsets.UTF_8))
                }
                is MouseCommand.ScrollTranscript -> scrollTo(topRow - command.rows)
            }
        }
    }

    private fun applyLayout(newLayout: TerminalLayout) {
        if (newLayout == layout) return
        if (newLayout.widthPx != layout.widthPx || newLayout.heightPx != layout.heightPx) {
            pointer.releaseAll().forEach(::handlePointerAction)
            textFrame = createFrame(newLayout)
            textCanvas = Canvas(textFrame)
            frame = createFrame(newLayout)
            canvas = Canvas(frame)
            pointer = PointerTracker(newLayout.widthPx, newLayout.heightPx)
        }
        layout = newLayout
        emulator.resize(layout.columns, layout.rows, layout.cellWidthPx.roundToInt(), layout.cellHeightPx)
        scrollTo(topRow)
        val size = PtySize(layout.columns, layout.rows, layout.widthPx, layout.heightPx)
        onWriter { channel.resize(size) }
        listener.onGridChanged(layout.columns, layout.rows)
        markFullFrame()
    }

    private fun scrollTo(row: Int) {
        val clamped = row.coerceIn(-emulator.screen.activeTranscriptRows, 0)
        if (clamped == topRow) return
        topRow = clamped
        markTextChanged()
    }

    private fun markTextChanged() {
        textChanged = true
        scheduleRender()
    }

    private fun markFullFrame() {
        fullFrameNeeded = true
        markTextChanged()
    }

    private fun keyModes() = KeyModes(emulator.isCursorKeysApplicationMode, emulator.isKeypadApplicationMode)

    /** Coalesces redraws to at most one per frame interval. */
    private fun scheduleRender() {
        renderRequests.incrementAndGet()
        if (renderScheduled) return
        renderScheduled = true
        val delay = (lastRenderAt + FRAME_INTERVAL_MS - SystemClock.uptimeMillis()).coerceAtLeast(0L)
        handler.postDelayed(renderRunnable, delay)
    }

    private fun render() {
        renders.incrementAndGet()
        renderScheduled = false
        lastRenderAt = SystemClock.uptimeMillis()
        val full = drawTimer.time(::composeFrame)
        val changed = if (full) null else pendingChanges.toList()
        pendingChanges.clear()
        if (changed == null || changed.isNotEmpty()) outputTimer.time { sink.onFrame(frame, changed) }
        if (pendingMoveSinceNanos != 0L) {
            mouseToFrameTimer.record(System.nanoTime() - pendingMoveSinceNanos)
            pendingMoveSinceNanos = 0L
        }
    }

    // Reused by composeFrame to avoid allocating on every frame.
    private val pendingChanges = mutableListOf<Rect>()

    /**
     * Brings [frame] up to date and records what changed in [pendingChanges].
     * Returns true if the whole frame should be treated as changed.
     */
    private fun composeFrame(): Boolean {
        var full = fullFrameNeeded || fullRedraw
        fullFrameNeeded = false
        if (textChanged || fullRedraw) {
            textChanged = false
            textCanvas.drawColor(emulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND])
            renderer.render(emulator, textCanvas, topRow, NO_SELECTION, NO_SELECTION, NO_SELECTION, NO_SELECTION)
            val signatures = rowSignatures()
            val bands = RowDamage.changedBands(previousRowSignatures, signatures)
            previousRowSignatures = signatures
            if (bands == null) full = true else bands.forEach { pendingChanges += rowBounds(it) }
        }
        if (full) {
            canvas.drawBitmap(textFrame, 0f, 0f, null)
        } else {
            drawnCursorBounds?.let { pendingChanges += it }
            // Copying the clean text also erases the cursor wherever it was drawn.
            for (region in pendingChanges) canvas.drawBitmap(textFrame, region, region, null)
        }
        drawnCursorBounds = null
        if (pointerVisible) {
            cursor.draw(canvas, pointer.x, pointer.y)
            val bounds = cursor.bounds(pointer.x, pointer.y, frame.width, frame.height)
            drawnCursorBounds = bounds
            if (!full) pendingChanges += bounds
        }
        if (full) pendingChanges.clear()
        return full
    }

    /** One value per visible row that changes whenever the row's rendering would. */
    private fun rowSignatures(): LongArray {
        val screen = emulator.screen
        val cursorRow = if (emulator.shouldCursorBeVisible()) emulator.cursorRow else -1
        // Screen-wide reverse video recolours every row without changing its text.
        val seed = if (emulator.isReverseVideo) 2L else 1L
        return LongArray(layout.rows) { index ->
            val row = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(topRow + index))
            var hash = seed
            val used = row.spaceUsed
            for (i in 0 until used) hash = hash * 31 + row.mText[i].code
            for (column in 0 until layout.columns) hash = hash * 31 + row.getStyle(column)
            if (topRow + index == cursorRow) hash = hash * 31 + emulator.cursorCol + 1 + emulator.cursorStyle * 1_000_003L
            hash
        }
    }

    /** Pixel bounds of a band of rows, padded because glyphs sit slightly below their row slot. */
    private fun rowBounds(rows: IntRange): Rect {
        val cell = layout.cellHeightPx
        val top = (rows.first * cell - cell / 2).coerceAtLeast(0)
        val bottom = ((rows.last + 1) * cell + cell / 2).coerceAtMost(frame.height)
        return Rect(0, top, frame.width, bottom)
    }

    private fun post(block: () -> Unit) {
        if (closed.get() || !handler.post(block)) postsDropped.incrementAndGet()
    }

    fun debugSummary(): String =
        "closed=${closed.get()} bytesRead=${bytesRead.get()} renderRequests=${renderRequests.get()} " +
            "renders=${renders.get()} postsDropped=${postsDropped.get()} " +
            "terminalThreadAlive=${terminalThread.isAlive} readerAlive=${reader.isAlive}\n" +
            "  mouseEventToTerminalThread: ${mouseQueueTimer.summary()}\n" +
            "  draw: ${drawTimer.summary()}\n" +
            "  outputs: ${outputTimer.summary()}\n" +
            "  mouseMoveToFrameShown: ${mouseToFrameTimer.summary()}"

    /** Bytes the emulator itself sends (replies to queries, mouse reports) go to the shell too. */
    private inner class ChannelOutput : TerminalOutput() {
        override fun write(data: ByteArray, offset: Int, count: Int) = send(data.copyOfRange(offset, offset + count))

        override fun titleChanged(oldTitle: String?, newTitle: String?) = listener.onTitleChanged(newTitle)

        // OSC 52 clipboard access is not supported yet.
        override fun onCopyTextToClipboard(text: String?) = Unit

        override fun onPasteTextFromClipboard() = Unit

        override fun onBell() = Unit

        override fun onColorsChanged() {
            if (started) markFullFrame()
        }
    }

    private fun createFrame(layout: TerminalLayout): Bitmap =
        Bitmap.createBitmap(layout.widthPx, layout.heightPx, Bitmap.Config.ARGB_8888)

    private companion object {
        const val TRANSCRIPT_ROWS = 2000
        const val READ_BUFFER_BYTES = 8192
        const val FRAME_INTERVAL_MS = 16L
        const val NO_SELECTION = -1
    }
}

/** The mouse cursor drawn into frames; the external display has no cursor of its own. */
private class PointerCursor(cellHeightPx: Int) {
    private val scale = cellHeightPx / ARROW_HEIGHT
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
