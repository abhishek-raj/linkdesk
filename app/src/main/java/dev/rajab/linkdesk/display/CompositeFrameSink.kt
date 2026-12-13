package dev.rajab.linkdesk.display

import android.graphics.Bitmap
import android.graphics.Rect
import dev.rajab.linkdesk.diagnostics.RateMeter
import dev.rajab.linkdesk.diagnostics.StageTimer

/** Sends every frame to each named sink in order, timing each for diagnostics. */
class CompositeFrameSink(private val sinks: List<Pair<String, FrameSink>>) : FrameSink {
    private val timers = sinks.map { StageTimer() }
    private val frameRate = RateMeter()

    override fun onFrame(frame: Bitmap, changed: List<Rect>?) {
        frameRate.mark()
        sinks.forEachIndexed { index, (_, sink) -> timers[index].time { sink.onFrame(frame, changed) } }
    }

    fun timingSummary(): String = "${frameRate.perSecond()} frames/s | " +
        sinks.indices.joinToString(" | ") { "${sinks[it].first}: ${timers[it].summary()}" }
}
