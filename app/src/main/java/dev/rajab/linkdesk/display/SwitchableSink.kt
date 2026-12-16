package dev.rajab.linkdesk.display

import android.graphics.Bitmap
import android.graphics.Rect

/** Passes frames on to whichever sink is set now, and drops them while none is. */
class SwitchableSink : FrameSink {
    @Volatile
    var target: FrameSink? = null

    override fun onFrame(frame: Bitmap, changed: List<Rect>?) {
        target?.onFrame(frame, changed)
    }
}
