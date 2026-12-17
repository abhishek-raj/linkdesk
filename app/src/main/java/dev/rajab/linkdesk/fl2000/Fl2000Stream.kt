package dev.rajab.linkdesk.fl2000

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbRequest
import java.nio.ByteBuffer
import java.util.concurrent.TimeoutException

/**
 * Streams a monitor's frames for as long as it is on, as the chip has no frame buffer: each
 * frame is [frames]' latest, or the previous one again, sent in chunks of whole 1024-byte
 * packets with several requests in flight, then a zero-length packet to end it. The chip paces
 * the pipe to its scan-out by NAKing. Like [Fl2000Streamer], which the adapter test uses.
 */
class Fl2000Stream(
    private val connection: UsbDeviceConnection,
    private val endpoint: UsbEndpoint,
    private val frames: WireFrames,
) {
    @Volatile
    private var stopRequested = false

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

    // What a queued request carries: a chunk (with its own view of the frame), or a frame's end,
    // which gives back the frame it ends.
    private class Piece(val length: Int, val buffer: ByteBuffer?, val ends: WireFrames.Slot?)

    /** Streams until [requestStop]; returns null then, else what went wrong. Blocking. */
    fun run(): String? {
        val frameSize = frames.frameBytes
        // About one and a half frames in flight: enough to keep the pipe busy, few frames held.
        val inFlight = ((frameSize * 3L / 2 + CHUNK_BYTES - 1) / CHUNK_BYTES).toInt().coerceIn(MIN_IN_FLIGHT, MAX_IN_FLIGHT)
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
            var offset = 0
            var asyncZlp = true
            loop@ while (!stopRequested) {
                while (free.isNotEmpty()) {
                    val request = free.removeFirst()
                    if (offset < frameSize) {
                        val length = minOf(CHUNK_BYTES, frameSize - offset)
                        val view = current.bytes.duplicate()
                        view.limit(offset + length).position(offset)
                        request.clientData = Piece(length, view, null)
                        if (!request.queue(view)) {
                            free.addFirst(request)
                            error = "queueing a $length-byte chunk failed"
                            break@loop
                        }
                        offset += length
                        continue
                    }
                    val ended = current
                    current = frames.next(current)
                    offset = 0
                    if (asyncZlp) {
                        request.clientData = Piece(0, null, ended)
                        if (request.queue(null)) continue
                        asyncZlp = false
                        zlpMethod = "bulkTransfer(length 0) (queue(null) failed)"
                    }
                    free.addFirst(request)
                    // Goes out after the chunks already queued, so the frame is sent by now.
                    val n = connection.bulkTransfer(endpoint, EMPTY, 0, TIMEOUT_MS)
                    frames.release(ended)
                    if (n < 0) {
                        error = "zero-length bulkTransfer failed ($n)"
                        break@loop
                    }
                    framesSent++
                }
                val done = try {
                    connection.requestWait(TIMEOUT_MS.toLong())
                } catch (e: TimeoutException) {
                    error = "no transfer finished for $TIMEOUT_MS ms (pipe stalled?)"
                    break
                }
                if (done == null) {
                    error = "requestWait failed (adapter unplugged?)"
                    break
                }
                val piece = done.clientData as? Piece
                done.clientData = null
                free.addLast(done)
                if (piece == null) continue
                if (piece.buffer == null) {
                    piece.ends?.let(frames::release)
                    framesSent++
                } else {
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
        const val MIN_IN_FLIGHT = 4
        // With CHUNK_BYTES, far below usbfs' 16 MiB limit for all adapters together.
        const val MAX_IN_FLIGHT = 16
        const val TIMEOUT_MS = 2000
        const val DRAIN_TIMEOUT_NS = 2_000_000_000L
        val EMPTY = ByteArray(0)
    }
}
