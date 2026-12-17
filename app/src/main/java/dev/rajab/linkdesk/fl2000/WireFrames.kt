package dev.rajab.linkdesk.fl2000

import android.graphics.Bitmap
import android.graphics.Rect
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A monitor's frames in wire format, ready to stream: a few whole-frame buffers, one of which is
 * the latest complete frame. [update] converts a new picture into a buffer the stream is not
 * using and publishes it; the stream sends [latest][next] again and again, never a buffer that
 * is being written. Each buffer remembers what changed since it was last written, so only
 * changed regions are converted, read from the picture, which always holds the whole frame.
 */
class WireFrames(val width: Int, val height: Int, val format: PixelFormat) {
    /** One whole frame in wire format, and what it lacks. */
    class Slot(frameBytes: Int) {
        val bytes: ByteBuffer = ByteBuffer.allocateDirect(frameBytes).order(ByteOrder.LITTLE_ENDIAN)
        internal val ints = bytes.asIntBuffer()

        // Held by the stream: while it sends the frame or may send it again. Guarded by the lock.
        internal var refs = 0

        // What changed since this was last written; whole if null. Guarded by the lock.
        internal var stale: MutableList<Span>? = null
    }

    val frameBytes: Int = width * height * format.bytesPerPixel
    private val slots = List(SLOTS) { Slot(frameBytes) }
    private val lock = Object()

    // The frame to send next; all zeros (black) to start with. Null only while it is rewritten.
    private var latest: Slot? = slots[0]
    private var closed = false

    // Scratch space, used by one update at a time.
    private val band = BAND_PIXELS + 2 * width
    private val pixels = IntArray(band)
    private val wire = IntArray(FrameConversion.wireInts(band, format))

    /** Pictures converted, and how long that took in total and at most. */
    @Volatile
    var converted = 0L
        private set

    @Volatile
    var convertNanos = 0L
        private set

    @Volatile
    var maxConvertNanos = 0L
        private set

    @Volatile
    var convertedPixels = 0L
        private set

    // Whether the next picture is converted whole, e.g. after one of another size was ignored.
    @Volatile
    private var wholeNext = true

    /** The next picture is converted whole, as when it does not follow the last one. */
    fun convertWholeNext() {
        wholeNext = true
    }

    /**
     * Converts [frame] (an ARGB_8888 picture of this size; [changed] its changed regions, or null
     * for all of it) and makes it the latest frame. Pictures of another size are ignored. Waits,
     * at most briefly, while the stream holds every buffer. Called by one thread at a time.
     * Returns false if the picture could not be written; its changes are then kept for the next
     * one, which the caller must ask for, as sources only send changes.
     */
    fun update(frame: Bitmap, changed: List<Rect>?): Boolean {
        if (frame.width != width || frame.height != height) {
            wholeNext = true
            return true
        }
        val spans = if (wholeNext) null else changed?.mapNotNull { r ->
            FrameConversion.widen(r.left, r.top, r.right, r.bottom, width, height, format)
        }
        val slot = acquire() ?: run {
            // Nothing could be written: every buffer must take this picture's changes later.
            synchronized(lock) { slots.forEach { addStale(it, spans) } }
            return false
        }
        wholeNext = false
        val started = System.nanoTime()
        val todo = synchronized(lock) {
            val pending = slot.stale
            if (pending == null || spans == null) null else simplify(pending + spans)
        }
        try {
            if (todo == null) convertSpan(frame, slot, Span(0, 0, width, height)) else todo.forEach { convertSpan(frame, slot, it) }
        } catch (e: RuntimeException) {
            // E.g. a recycled bitmap: this buffer is not up to date with anything now.
            synchronized(lock) {
                slot.stale = null
                lock.notifyAll()
            }
            throw e
        }
        val nanos = System.nanoTime() - started
        synchronized(lock) {
            for (other in slots) if (other !== slot) addStale(other, spans)
            slot.stale = mutableListOf()
            if (!closed) latest = slot
            lock.notifyAll()
        }
        converted++
        convertNanos += nanos
        convertedPixels += todo?.sumOf { it.pixels } ?: (width.toLong() * height)
        if (nanos > maxConvertNanos) maxConvertNanos = nanos
        return true
    }

    // A buffer the stream does not hold and will not pick meanwhile, or null after a timeout.
    private fun acquire(): Slot? = synchronized(lock) {
        val deadline = System.nanoTime() + ACQUIRE_TIMEOUT_NS
        while (!closed) {
            slots.firstOrNull { it.refs == 0 && it !== latest }?.let { return it }
            // The latest frame, not yet picked by the stream, is replaced instead.
            latest?.takeIf { it.refs == 0 }?.let {
                latest = null
                return it
            }
            val left = deadline - System.nanoTime()
            if (left <= 0) return null
            lock.wait(left / 1_000_000 + 1)
        }
        null
    }

    // With the lock held.
    private fun addStale(slot: Slot, spans: List<Span>?) {
        val stale = slot.stale ?: return
        if (spans == null || stale.size + spans.size > MAX_SPANS) slot.stale = null else stale += spans
    }

    // Null (convert everything) once the regions add up to most of the frame.
    private fun simplify(spans: List<Span>): List<Span>? {
        if (spans.size > MAX_SPANS) return null
        val pixels = spans.sumOf { it.pixels }
        return if (pixels * 2 > width.toLong() * height) null else spans
    }

    private fun convertSpan(frame: Bitmap, slot: Slot, span: Span) {
        if (span.left == 0 && span.right == width) {
            convertRun(frame, slot, FrameConversion.linearRun(span, width, format))
            return
        }
        // Rows start on a unit boundary here (see FrameConversion.widen).
        val spanWidth = span.right - span.left
        val rowsPerBand = (BAND_PIXELS / spanWidth).coerceAtLeast(1)
        var top = span.top
        while (top < span.bottom) {
            val rows = minOf(rowsPerBand, span.bottom - top)
            frame.getPixels(pixels, 0, spanWidth, span.left, top, spanWidth, rows)
            for (row in 0 until rows) {
                val ints = FrameConversion.wireInts(spanWidth, format)
                FrameConversion.convert(pixels, row * spanWidth, spanWidth, format, wire, 0)
                put(slot, (top + row) * width + span.left, ints)
            }
            top += rows
        }
    }

    // Pixels [run] of the frame, counted from its start, in bands of whole rows.
    private fun convertRun(frame: Bitmap, slot: Slot, run: IntRange) {
        val unit = FrameConversion.unitPixels(format)
        val step = BAND_PIXELS / unit * unit
        var start = run.first
        val end = run.last + 1
        while (start < end) {
            val stop = minOf(end, start + step)
            val firstRow = start / width
            val rows = (stop - 1) / width - firstRow + 1
            frame.getPixels(pixels, 0, width, 0, firstRow, width, rows)
            FrameConversion.convert(pixels, start - firstRow * width, stop - start, format, wire, 0)
            put(slot, start, FrameConversion.wireInts(stop - start, format))
            start = stop
        }
    }

    private fun put(slot: Slot, firstPixel: Int, ints: Int) {
        slot.ints.position(FrameConversion.wireInts(firstPixel, format))
        slot.ints.put(wire, 0, ints)
    }

    /**
     * For the stream, at the start of each frame: the latest frame, else [current] again. The
     * result is held until [release]d; [current] stays held too until the caller releases it.
     */
    fun next(current: Slot?): Slot = synchronized(lock) {
        val slot = latest ?: current ?: slots[0]
        slot.refs++
        slot
    }

    /** The stream no longer needs [slot] for one frame it took with [next]. */
    fun release(slot: Slot) = synchronized(lock) {
        if (slot.refs > 0) slot.refs--
        lock.notifyAll()
    }

    /** The stream stopped: it holds nothing now. */
    fun streamStopped() = synchronized(lock) {
        slots.forEach { it.refs = 0 }
        lock.notifyAll()
    }

    /** No more pictures are taken; a waiting [update] gives up. */
    fun close() = synchronized(lock) {
        closed = true
        lock.notifyAll()
    }

    private companion object {
        const val SLOTS = 3
        // Pixels converted per getPixels() call, to keep scratch space small.
        const val BAND_PIXELS = 64 * 1024
        const val MAX_SPANS = 64
        const val ACQUIRE_TIMEOUT_NS = 200_000_000L
    }
}
