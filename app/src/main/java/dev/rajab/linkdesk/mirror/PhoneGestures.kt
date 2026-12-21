package dev.rajab.linkdesk.mirror

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.sign

/**
 * Performs [GesturePlanner] steps on the phone's screen through the input capture service
 * (dispatchGesture and global actions), while it runs.
 *
 * Android cancels a gesture still in progress when another is sent, so gestures go one at a time:
 * each is sent once the one before it is done ([GestureQueue]). A finger that stays down is one
 * stroke continued piece by piece; moves made while a piece is under way become the next piece,
 * as long as the mouse took for them, so the phone sees the same speed (flings included). Wheel
 * notches made while a swipe is under way lengthen the next swipe.
 *
 * Threading: main thread.
 */
class PhoneGestures {
    private var service: AccessibilityService? = null
    private val handler = Handler(Looper.getMainLooper())

    private val _available = MutableStateFlow(false)

    /** Whether gestures can be performed: the input capture service runs. */
    val available: StateFlow<Boolean> = _available.asStateFlow()

    /** How tall the phone's screen is now, in its pixels, to keep merged swipes on it. */
    var screenHeight: Int = 0

    /**
     * Set while one of LinkDesk's own screens is in front on the phone ([ResumedActivities]):
     * no touches are sent then ([GestureGate]), and a finger that is down lifts.
     */
    var blocked: Boolean = false
        set(value) {
            if (value == field) return
            field = value
            if (!value) return
            queue.clear()
            val now = SystemClock.uptimeMillis()
            GestureGate.onBlocked(stroke?.let { strokeEnd }).forEach { queue.add(it, now, screenHeight) }
            pump()
        }

    private val queue = GestureQueue()

    // The finger that is down: its last piece (which continues), and where and when that ends.
    private var stroke: GestureDescription.StrokeDescription? = null
    private var strokeEnd = PhonePoint(0f, 0f)
    private var strokeEndAt = 0L

    // The gesture under way, by number: answers about older ones are ignored.
    private var inFlight = false
    private var current = 0

    /** Counts, for diagnostics. */
    var dispatched = 0
        private set
    var failed = 0
        private set

    fun attach(service: AccessibilityService) {
        this.service = service
        _available.value = true
    }

    fun detach(service: AccessibilityService) {
        if (this.service !== service) return
        this.service = null
        queue.clear()
        stroke = null
        inFlight = false
        _available.value = false
    }

    fun perform(steps: List<GesturePlanner.Step>) {
        val service = service ?: return
        val now = SystemClock.uptimeMillis()
        for (step in GestureGate.allowed(steps, blocked)) {
            if (step is GesturePlanner.Step.Global) {
                service.performGlobalAction(
                    when (step.action) {
                        GesturePlanner.GlobalAction.BACK -> AccessibilityService.GLOBAL_ACTION_BACK
                        GesturePlanner.GlobalAction.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
                    },
                )
            } else {
                queue.add(step, now, screenHeight)
            }
        }
        pump()
    }

    // Sends the next gesture, once the one before it is done.
    private fun pump() {
        while (!inFlight) {
            val (step, atMs) = queue.next() ?: return
            when (step) {
                is GesturePlanner.Step.Tap -> {
                    stroke = null
                    send(GestureDescription.StrokeDescription(line(step.at, step.at), 0, TAP_MS))
                }
                is GesturePlanner.Step.Swipe -> {
                    stroke = null
                    send(GestureDescription.StrokeDescription(line(step.from, step.to), 0, step.durationMs))
                }
                is GesturePlanner.Step.StrokeStart -> {
                    val piece = GestureDescription.StrokeDescription(line(step.at, step.at), 0, MIN_PIECE_MS, true)
                    stroke = piece
                    strokeEnd = step.at
                    strokeEndAt = atMs
                    send(piece)
                }
                is GesturePlanner.Step.StrokeMove -> continueStroke(step.to, atMs, lifts = false)
                is GesturePlanner.Step.StrokeEnd -> continueStroke(step.to, atMs, lifts = true)
                is GesturePlanner.Step.Global -> Unit
            }
        }
    }

    // The finger moves on to [to], reached by the mouse at [atMs], and lifts there if [lifts].
    // Nothing if the finger is gone (Android cancelled it, e.g. the user touched the screen).
    private fun continueStroke(to: PhonePoint, atMs: Long, lifts: Boolean) {
        val previous = stroke ?: return
        val duration = (atMs - strokeEndAt).coerceIn(MIN_PIECE_MS, MAX_PIECE_MS)
        val piece = try {
            previous.continueStroke(line(strokeEnd, to), 0, duration, !lifts)
        } catch (e: IllegalStateException) {
            stroke = null
            return
        }
        stroke = if (lifts) null else piece
        strokeEnd = to
        strokeEndAt = atMs
        send(piece)
    }

    private fun send(piece: GestureDescription.StrokeDescription) {
        val service = service ?: return
        val number = ++current
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription) = done(number, cancelled = false)

            override fun onCancelled(gestureDescription: GestureDescription) = done(number, cancelled = true)
        }
        val sent = try {
            service.dispatchGesture(GestureDescription.Builder().addStroke(piece).build(), callback, handler)
        } catch (e: IllegalArgumentException) {
            false
        }
        if (sent) {
            dispatched++
            inFlight = true
        } else {
            failed++
            stroke = null
        }
    }

    private fun done(number: Int, cancelled: Boolean) {
        if (number != current) return
        inFlight = false
        if (cancelled) {
            // The finger is gone: its remaining moves are dropped.
            failed++
            stroke = null
        }
        pump()
    }

    private fun line(from: PhonePoint, to: PhonePoint) = Path().apply {
        moveTo(from.x, from.y)
        lineTo(to.x, to.y)
    }

    fun debugSummary(): String = "gestures ${if (service != null) "ready" else "unavailable"}: sent $dispatched, failed or cancelled $failed"

    private companion object {
        const val TAP_MS = 50L
        const val MIN_PIECE_MS = 10L
        const val MAX_PIECE_MS = 150L
    }
}

/**
 * The gestures waiting to be sent, in order, each with when it was asked for: a move after a
 * move replaces it, a lift after a move takes its place, and a swipe after a swipe the same way
 * becomes one longer swipe, up to [GesturePlanner.MAX_SWIPE_FRACTION] of the screen. Pure logic.
 */
internal class GestureQueue {
    private val steps = ArrayDeque<Pair<GesturePlanner.Step, Long>>()

    val size: Int get() = steps.size

    fun add(step: GesturePlanner.Step, atMs: Long, screenHeight: Int) {
        val last = steps.lastOrNull()?.first
        when {
            step is GesturePlanner.Step.StrokeMove && last is GesturePlanner.Step.StrokeMove -> steps[steps.lastIndex] = step to atMs
            step is GesturePlanner.Step.StrokeEnd && last is GesturePlanner.Step.StrokeMove -> steps[steps.lastIndex] = step to atMs
            step is GesturePlanner.Step.Swipe && last is GesturePlanner.Step.Swipe -> {
                val merged = merge(last, step, screenHeight)
                if (merged != null) steps[steps.lastIndex] = merged to atMs else steps.addLast(step to atMs)
            }
            else -> steps.addLast(step to atMs)
        }
    }

    fun next(): Pair<GesturePlanner.Step, Long>? = steps.removeFirstOrNull()

    fun clear() = steps.clear()

    // One swipe as long as both, if they go the same way and the sum stays on the screen.
    private fun merge(first: GesturePlanner.Step.Swipe, second: GesturePlanner.Step.Swipe, screenHeight: Int): GesturePlanner.Step.Swipe? {
        val dy1 = first.to.y - first.from.y
        val dy2 = second.to.y - second.from.y
        if (screenHeight <= 0 || dy1.sign != dy2.sign) return null
        val total = dy1 + dy2
        if (abs(total) > screenHeight * GesturePlanner.MAX_SWIPE_FRACTION) return null
        val bottom = screenHeight - 1f
        val startY = if (total > 0) first.from.y.coerceAtMost(bottom - total) else first.from.y.coerceAtLeast(-total)
        val from = PhonePoint(first.from.x, startY.coerceIn(0f, bottom))
        return GesturePlanner.Step.Swipe(from, PhonePoint(from.x, (from.y + total).coerceIn(0f, bottom)), first.durationMs)
    }
}
