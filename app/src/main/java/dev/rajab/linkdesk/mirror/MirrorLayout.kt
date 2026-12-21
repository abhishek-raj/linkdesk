package dev.rajab.linkdesk.mirror

import dev.rajab.linkdesk.display.FrameSize
import kotlin.math.min
import kotlin.math.roundToInt

/** A point on the phone's screen, in its real pixels (the coordinates gestures use). */
data class PhonePoint(val x: Float, val y: Float)

/**
 * Where the phone's screen ([phone], in its current orientation) goes on a monitor of [monitor]
 * pixels: captured at [capture] size (the phone's own size, scaled down to fit, never up), its
 * aspect kept, centred with black bars around it.
 */
data class MirrorLayout(val phone: FrameSize, val monitor: FrameSize) {
    val capture: FrameSize
    val left: Int
    val top: Int

    init {
        val scale = min(1f, min(monitor.width.toFloat() / phone.width, monitor.height.toFloat() / phone.height))
        capture = FrameSize(
            (phone.width * scale).roundToInt().coerceIn(1, monitor.width),
            (phone.height * scale).roundToInt().coerceIn(1, monitor.height),
        )
        left = (monitor.width - capture.width) / 2
        top = (monitor.height - capture.height) / 2
    }

    /** Whether the monitor point ([x], [y]) is on the phone's picture rather than a bar. */
    fun contains(x: Float, y: Float): Boolean =
        x >= left && x < left + capture.width && y >= top && y < top + capture.height

    /** The phone point under the monitor point ([x], [y]); on a bar, the nearest point of the picture's edge. */
    fun toPhone(x: Float, y: Float): PhonePoint {
        val px = (x - left) * phone.width / capture.width
        val py = (y - top) * phone.height / capture.height
        return PhonePoint(px.coerceIn(0f, phone.width - 1f), py.coerceIn(0f, phone.height - 1f))
    }

    /** Where the phone point [point] shows on the monitor. */
    fun toMonitor(point: PhonePoint): Pair<Float, Float> =
        (left + point.x * capture.width / phone.width) to (top + point.y * capture.height / phone.height)
}
