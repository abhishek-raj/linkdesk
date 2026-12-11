package dev.rajab.linkdesk.display

import android.graphics.Bitmap
import android.graphics.Rect

/**
 * Receives rendered terminal frames.
 *
 * Called on the terminal's render thread. [frame] is reused for the next frame, so it must
 * not be kept or read after [onFrame] returns.
 */
fun interface FrameSink {
    /**
     * @param changed the regions that differ from the previous frame, or null if the whole
     * frame should be treated as new. Never empty: unchanged frames are not delivered.
     */
    fun onFrame(frame: Bitmap, changed: List<Rect>?)
}
