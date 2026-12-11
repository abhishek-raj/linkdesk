package dev.rajab.linkdesk.display

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.SurfaceHolder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.min
import kotlin.math.roundToInt

/** Counters that show where preview frames go; for diagnosing a blank preview. */
data class PreviewStats(
    val received: Long = 0,
    val shown: Long = 0,
    val droppedNoSurface: Long = 0,
    val droppedLockFailed: Long = 0,
    /** Whether the last sampled frame had more than one colour, i.e. any visible content. */
    val lastFrameHasContent: Boolean? = null,
)

/**
 * Shows frames, scaled to fit, on whichever preview surface is currently attached.
 * Frames arriving while no surface is attached are dropped.
 */
class SurfacePreviewSink : FrameSink, SurfaceHolder.Callback {
    private val lock = Any()
    private var holder: SurfaceHolder? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val destination = Rect()

    private val _stats = MutableStateFlow(PreviewStats())
    val stats: StateFlow<PreviewStats> = _stats.asStateFlow()
    private var lastContentCheckAt = 0L

    /** Invoked when a surface becomes ready, so the owner can push a fresh frame. */
    @Volatile
    var onSurfaceReady: (() -> Unit)? = null

    // The preview is scaled down, so it always redraws the whole frame.
    override fun onFrame(frame: Bitmap, changed: List<Rect>?) = synchronized(lock) {
        var stats = _stats.value.copy(received = _stats.value.received + 1)
        sampleContent(frame)?.let { stats = stats.copy(lastFrameHasContent = it) }
        _stats.value = draw(frame, stats)
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        synchronized(lock) { this.holder = holder }
        onSurfaceReady?.invoke()
    }

    // Holding the lock here guarantees no frame is mid-draw when the surface goes away.
    // A late callback from an old preview must not detach the current one.
    override fun surfaceDestroyed(holder: SurfaceHolder) = synchronized(lock) {
        if (this.holder === holder) this.holder = null
    }

    private fun draw(frame: Bitmap, stats: PreviewStats): PreviewStats {
        val target = holder ?: return stats.copy(droppedNoSurface = stats.droppedNoSurface + 1)
        val canvas = target.lockCanvas() ?: return stats.copy(droppedLockFailed = stats.droppedLockFailed + 1)
        try {
            canvas.drawColor(Color.BLACK)
            fitCenter(frame.width, frame.height, canvas.width, canvas.height)
            canvas.drawBitmap(frame, null, destination, paint)
        } finally {
            target.unlockCanvasAndPost(canvas)
        }
        return stats.copy(shown = stats.shown + 1)
    }

    /** Checks a coarse pixel grid at most twice a second; returns null when skipped. */
    private fun sampleContent(frame: Bitmap): Boolean? {
        val now = SystemClock.uptimeMillis()
        if (now - lastContentCheckAt < CONTENT_CHECK_INTERVAL_MS) return null
        lastContentCheckAt = now
        val first = frame.getPixel(0, 0)
        for (y in 0 until frame.height step CONTENT_SAMPLE_STEP) {
            for (x in 0 until frame.width step CONTENT_SAMPLE_STEP) {
                if (frame.getPixel(x, y) != first) return true
            }
        }
        return false
    }

    private fun fitCenter(sourceWidth: Int, sourceHeight: Int, targetWidth: Int, targetHeight: Int) {
        val scale = min(targetWidth.toFloat() / sourceWidth, targetHeight.toFloat() / sourceHeight)
        val width = (sourceWidth * scale).roundToInt()
        val height = (sourceHeight * scale).roundToInt()
        val left = (targetWidth - width) / 2
        val top = (targetHeight - height) / 2
        destination.set(left, top, left + width, top + height)
    }

    private companion object {
        const val CONTENT_CHECK_INTERVAL_MS = 500L
        const val CONTENT_SAMPLE_STEP = 2
    }
}
