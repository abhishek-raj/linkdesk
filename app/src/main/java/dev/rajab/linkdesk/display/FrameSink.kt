package dev.rajab.linkdesk.display

import android.graphics.Bitmap

/**
 * Receives rendered terminal frames.
 *
 * Called on the terminal's render thread. [frame] is reused for the next frame, so it must
 * not be kept or read after [onFrame] returns.
 */
fun interface FrameSink {
    fun onFrame(frame: Bitmap)
}
