package dev.rajab.linkdesk.fl2000

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbRequest
import java.nio.ByteBuffer
import java.util.concurrent.TimeoutException

/**
 * Streams precomputed frames (already in wire format) to the bulk OUT endpoint with several
 * asynchronous requests in flight: each frame in chunks of whole 1024-byte packets, then a
 * zero-length packet to end it. The chip paces the pipe to its scan-out by NAKing.
 */
class Fl2000Streamer(
    private val connection: UsbDeviceConnection,
    private val endpoint: UsbEndpoint,
    private val frames: List<ByteBuffer>,
    /** How many times each frame is sent before the next, so the test picture moves visibly. */
    private val repeatsPerFrame: Int,
) {
    data class Second(val frames: Int, val bytes: Long)

    data class Result(
        val seconds: Double,
        val bytes: Long,
        val frames: Long,
        val perSecond: List<Second>,
        val zlpMethod: String,
        val shortWrites: Int,
        val error: String?,
    ) {
        val bytesPerSecond: Double get() = if (seconds > 0) bytes / seconds else 0.0
        val framesPerSecond: Double get() = if (seconds > 0) frames / seconds else 0.0
    }

    // What a queued request carries; data chunks keep their own view of the frame buffer.
    private class Piece(val length: Int, val buffer: ByteBuffer?)

    @Volatile
    private var stopRequested = false

    fun requestStop() {
        stopRequested = true
    }

    /** Streams for [durationMs] or until stopped or failed; [onSecond] is called once a second. */
    fun run(durationMs: Long, onSecond: (Int, Second) -> Unit): Result {
        val requests = List(IN_FLIGHT) {
            UsbRequest().also { if (!it.initialize(connection, endpoint)) throw Fl2000Exception("UsbRequest.initialize failed") }
        }
        val free = ArrayDeque(requests)
        val frameSize = frames.first().capacity()
        var frameIndex = 0
        var sent = 0L
        var offset = 0
        var asyncZlp = true
        var zlpMethod = "UsbRequest.queue(null)"
        var shortWrites = 0
        var error: String? = null
        var bytes = 0L
        var completedFrames = 0L
        val perSecond = mutableListOf<Second>()
        var secondFrames = 0
        var secondBytes = 0L
        val start = System.nanoTime()
        var nextSecond = start + 1_000_000_000L
        val end = start + durationMs * 1_000_000L

        fun frameDone() {
            completedFrames++
            secondFrames++
        }

        try {
            loop@ while (true) {
                if (stopRequested || System.nanoTime() >= end) break
                while (free.isNotEmpty()) {
                    val request = free.removeFirst()
                    if (offset < frameSize) {
                        val length = minOf(CHUNK_BYTES, frameSize - offset)
                        val view = frames[frameIndex].duplicate()
                        view.limit(offset + length).position(offset)
                        request.clientData = Piece(length, view)
                        if (!request.queue(view)) {
                            error = "queueing a ${length}-byte chunk failed"
                            free.addFirst(request)
                            break@loop
                        }
                        offset += length
                        continue
                    }
                    if (asyncZlp) {
                        request.clientData = Piece(0, null)
                        if (!request.queue(null)) {
                            asyncZlp = false
                            zlpMethod = "bulkTransfer(length 0) (queue(null) failed)"
                        }
                    }
                    if (!asyncZlp) {
                        free.addFirst(request)
                        // Goes out after the chunks already queued on this endpoint.
                        val n = connection.bulkTransfer(endpoint, EMPTY, 0, TIMEOUT_MS)
                        if (n < 0) {
                            error = "zero-length bulkTransfer failed ($n)"
                            break@loop
                        }
                        frameDone()
                    }
                    offset = 0
                    sent++
                    frameIndex = ((sent / repeatsPerFrame) % frames.size).toInt()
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
                val piece = done.clientData as Piece
                done.clientData = null
                free.addLast(done)
                if (piece.buffer == null) {
                    frameDone()
                } else {
                    val written = piece.length - piece.buffer.remaining()
                    bytes += written
                    secondBytes += written
                    // Android does not report a transfer's status; on a healthy bulk pipe every
                    // chunk goes out whole, so a short one means it failed (e.g. a halted pipe,
                    // after which every transfer fails, zero-length ones too).
                    if (written != piece.length) {
                        shortWrites++
                        error = "a ${piece.length}-byte chunk went out short ($written bytes): the transfer failed"
                        break
                    }
                }
                val now = System.nanoTime()
                if (now >= nextSecond) {
                    val second = Second(secondFrames, secondBytes)
                    perSecond += second
                    onSecond(perSecond.size, second)
                    secondFrames = 0
                    secondBytes = 0
                    nextSecond += 1_000_000_000L
                }
            }
        } finally {
            drain(requests, free)
        }
        val seconds = (System.nanoTime() - start) / 1e9
        return Result(seconds, bytes, completedFrames, perSecond, zlpMethod, shortWrites, error)
    }

    // Cancels what is still queued and waits for it, so no request is freed while the kernel has it.
    private fun drain(requests: List<UsbRequest>, free: ArrayDeque<UsbRequest>) {
        val queued = requests.filter { it !in free }.toMutableSet()
        queued.forEach { it.cancel() }
        val deadline = System.nanoTime() + 2_000_000_000L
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

    companion object {
        /** Bytes per data request: whole 1024-byte packets, so no short packet ends a frame early. */
        const val CHUNK_BYTES = 256 * 1024

        /** Requests in flight; with [CHUNK_BYTES] this stays far below usbfs' 16 MiB limit. */
        const val IN_FLIGHT = 16

        private const val TIMEOUT_MS = 2000
        private val EMPTY = ByteArray(0)
    }
}
