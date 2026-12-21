package dev.rajab.linkdesk.display

import android.graphics.Bitmap
import java.nio.ByteBuffer

/**
 * Copies an RGBA_8888 image plane into an ARGB_8888 bitmap, whose memory layout is also R, G, B,
 * A, dropping the padding Android may put at the end of each row. Keeps a scratch buffer between
 * copies. Threading: one thread at a time.
 */
class PlaneCopier {
    private var tightRows: ByteBuffer? = null

    fun copy(buffer: ByteBuffer, rowStride: Int, width: Int, height: Int, target: Bitmap) {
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
}
