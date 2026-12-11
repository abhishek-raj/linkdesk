package dev.rajab.linkdesk.display

import android.graphics.Bitmap

/** Sends every frame to each sink in order. */
class CompositeFrameSink(private val sinks: List<FrameSink>) : FrameSink {
    override fun onFrame(frame: Bitmap) = sinks.forEach { it.onFrame(frame) }
}
