package dev.rajab.linkdesk.fl2000

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbRequest
import java.nio.ByteBuffer
import java.util.concurrent.TimeoutException
import java.util.concurrent.locks.LockSupport

/**
 * Streams a monitor's frames for as long as it is on, as the chip has no frame buffer: each
 * frame is [frames]' latest, or the previous one again, sent in chunks of whole 1024-byte
 * packets with several requests in flight, then a zero-length packet to end it.
 *
 * Unpaced, the next frame follows at once and the chip paces the pipe to its scan-out by NAKing.
 * [paced], each frame starts at its deadline from a [FramePacer] (docs/fl2000-protocol.md §10.4),
 * which starts from [nominalHz] and follows [setMeasuredRefresh]. Like [Fl2000Streamer], which
 * the adapter test uses.
 */
class Fl2000Stream(
    private val connection: UsbDeviceConnection,
    private val endpoint: UsbEndpoint,
    private val frames: WireFrames,
    nominalHz: Double,
    paced: Boolean,
) {
    @Volatile
    private var stopRequested = false

    private val pacer = if (paced) FramePacer(nominalHz, frames.frameBytes) else null

    /** Frames sent completely so far. */
    @Volatile
    var framesSent = 0L
        private set

    /** How the end of each frame is marked: asynchronously, or with a blocking transfer. */
    @Volatile
    var zlpMethod = "UsbRequest.queue(null)"
        private set

    fun requestStop() {
        stopRequested = true
    }

    /** The scan-out rate the frame counter gives, for pacing. Any thread. */
    fun setMeasuredRefresh(hz: Double) {
        pacer?.setMeasuredRefresh(hz)
    }

    /** How frames are paced, for diagnostics. */
    fun describePacing(): String = pacer?.describe() ?: "not paced"

    // What a queued request carries: a chunk (with its own view of the frame), or a frame's end,
    // which gives back the frame it ends. [frame] counts the frames taken, from 0.
    private class Piece(val length: Int, val buffer: ByteBuffer?, val ends: WireFrames.Slot?, val frame: Long)

    /** Streams until [requestStop]; returns null then, else what went wrong. Blocking. */
    fun run(): String? {
        val frameSize = frames.frameBytes
        val chunkBytes = chunkBytes(frameSize, pacer != null)
        // About one and a half frames in flight: enough to keep the pipe busy, few frames held.
        val inFlight = ((frameSize * 3L / 2 + chunkBytes - 1) / chunkBytes).toInt()
            .coerceIn(MIN_IN_FLIGHT, MAX_IN_FLIGHT_BYTES / chunkBytes)
        val requests = mutableListOf<UsbRequest>()
        val free = ArrayDeque<UsbRequest>()
        var error: String? = null
        try {
            repeat(inFlight) {
                val request = UsbRequest()
                if (!request.initialize(connection, endpoint)) return "UsbRequest.initialize failed"
                requests += request
                free.addLast(request)
            }
            var current = frames.next(null)
            var frame = 0L
            var offset = 0
            // Whether [current]'s end is queued, and whether it has finished while [current] is
            // still held, as what to send again if no newer frame is there when the next is due.
            var ended = false
            var endDone = false
            // Bytes in chunks queued and not finished yet: what the adapter has not taken.
            var queuedBytes = 0L
            var lastProgress = System.nanoTime()
            var deadline = lastProgress + (pacer?.periodNs?.toLong() ?: 0L)
            var asyncZlp = true
            loop@ while (!stopRequested) {
                val now = System.nanoTime()
                if (ended && (pacer == null || now >= deadline)) {
                    // The backlog is sampled before the next frame adds to it.
                    if (pacer != null) deadline = pacer.next(deadline, queuedBytes, now)
                    val previous = current
                    current = frames.next(previous)
                    if (endDone) frames.release(previous)
                    frame++
                    offset = 0
                    ended = false
                    endDone = false
                }
                if (!ended && free.isNotEmpty()) {
                    if (free.size == requests.size) lastProgress = now
                    val request = free.removeFirst()
                    if (offset < frameSize) {
                        val length = minOf(chunkBytes, frameSize - offset)
                        val view = current.bytes.duplicate()
                        view.limit(offset + length).position(offset)
                        request.clientData = Piece(length, view, null, frame)
                        if (!request.queue(view)) {
                            request.clientData = null
                            free.addFirst(request)
                            error = "queueing a $length-byte chunk failed"
                            break@loop
                        }
                        offset += length
                        queuedBytes += length
                        continue
                    }
                    if (asyncZlp) {
                        request.clientData = Piece(0, null, current, frame)
                        if (request.queue(null)) {
                            ended = true
                            continue
                        }
                        asyncZlp = false
                        zlpMethod = "bulkTransfer(length 0) (queue(null) failed)"
                    }
                    request.clientData = null
                    free.addFirst(request)
                    // Goes out after the chunks already queued, so the frame is sent by now.
                    val n = connection.bulkTransfer(endpoint, EMPTY, 0, TIMEOUT_MS)
                    if (n < 0) {
                        error = "zero-length bulkTransfer failed ($n)"
                        break@loop
                    }
                    framesSent++
                    ended = true
                    endDone = true
                    continue
                }
                // Only a paced stream waiting for its deadline gets here with nothing in flight.
                if (free.size == requests.size) {
                    LockSupport.parkNanos(deadline - now)
                    continue
                }
                val waitMs = if (ended) {
                    ((deadline - now + 999_999) / 1_000_000).coerceIn(1, TIMEOUT_MS.toLong())
                } else {
                    TIMEOUT_MS.toLong()
                }
                val done = try {
                    connection.requestWait(waitMs)
                } catch (e: TimeoutException) {
                    if (System.nanoTime() - lastProgress < TIMEOUT_MS * 1_000_000L) continue
                    error = "no transfer finished for $TIMEOUT_MS ms (pipe stalled?)"
                    break
                }
                if (done == null) {
                    error = "requestWait failed (adapter unplugged?)"
                    break
                }
                lastProgress = System.nanoTime()
                val piece = done.clientData as? Piece
                done.clientData = null
                free.addLast(done)
                if (piece == null) continue
                if (piece.buffer == null) {
                    framesSent++
                    if (piece.frame == frame) endDone = true else piece.ends?.let(frames::release)
                } else {
                    queuedBytes -= piece.length
                    val written = piece.length - piece.buffer.remaining()
                    // Android does not report a transfer's status; on a healthy bulk pipe every
                    // chunk goes out whole, so a short one means it failed.
                    if (written != piece.length) {
                        error = "a ${piece.length}-byte chunk went out short ($written bytes): the transfer failed"
                        break
                    }
                }
            }
        } finally {
            drain(requests, free)
            frames.streamStopped()
        }
        return if (stopRequested) null else error
    }

    // Cancels what is still queued and waits for it, so no request is freed while the kernel has it.
    private fun drain(requests: List<UsbRequest>, free: ArrayDeque<UsbRequest>) {
        val queued = requests.filter { it !in free }.toMutableSet()
        queued.forEach { it.cancel() }
        val deadline = System.nanoTime() + DRAIN_TIMEOUT_NS
        while (queued.isNotEmpty() && System.nanoTime() < deadline) {
            val done = try {
                connection.requestWait(500)
            } catch (e: TimeoutException) {
                continue
            } ?: break
            queued.remove(done)
            free.addLast(done)
        }
        free.forEach { it.close() }
    }

    private companion object {
        // Whole 1024-byte packets, so no short packet ends a frame early.
        const val CHUNK_BYTES = 256 * 1024
        const val MIN_PACED_CHUNK_BYTES = 64 * 1024
        const val PACED_CHUNKS_PER_FRAME = 16
        const val MIN_IN_FLIGHT = 4
        // Far below usbfs' 16 MiB limit for all adapters together.
        const val MAX_IN_FLIGHT_BYTES = 16 * CHUNK_BYTES
        const val TIMEOUT_MS = 2000
        const val DRAIN_TIMEOUT_NS = 2_000_000_000L
        val EMPTY = ByteArray(0)

        // Paced, smaller chunks for small frames, so the backlog is known to within a 16th of one.
        fun chunkBytes(frameSize: Int, paced: Boolean): Int {
            if (!paced) return CHUNK_BYTES
            val packets = (frameSize / PACED_CHUNKS_PER_FRAME + 1023) / 1024
            return (packets * 1024).coerceIn(MIN_PACED_CHUNK_BYTES, CHUNK_BYTES)
        }
    }
}
