package dev.rajab.linkdesk.mirror

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import dev.rajab.linkdesk.R
import dev.rajab.linkdesk.display.FrameRatePolicy
import dev.rajab.linkdesk.display.FrameSink
import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.display.SwitchableSink
import dev.rajab.linkdesk.input.MouseButton
import dev.rajab.linkdesk.input.MouseSample
import dev.rajab.linkdesk.input.PointerAction
import dev.rajab.linkdesk.input.PointerTracker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The phone's own screen as a desk item. While the desk puts it on a monitor ([place]), LinkDesk
 * asks Android for permission to capture the screen (a prompt on the phone, every time: each
 * permission is good for one session), then runs [MirrorService] in the foreground and shows the
 * capture on that monitor. It ends when the item leaves its monitor, when the user stops it (on the
 * phone, from the notification or Android's own controls), or if permission is refused; then
 * [onEnded] says why, for the monitor's card.
 *
 * The mouse on the mirror becomes touch gestures on the phone ([GesturePlanner], [PhoneGestures])
 * when [controlsPhone]; otherwise (the build without the input capture service) a mouse connected
 * to the phone controls it directly, with Android's own pointer, and LinkDesk draws none here.
 *
 * Threading: main thread.
 */
class PhoneMirror(
    private val context: Context,
    private val gestures: PhoneGestures,
    /** Whether LinkDesk turns the mouse into gestures here: the build has the input capture service. */
    val controlsPhone: Boolean,
) {
    enum class Phase { OFF, ASKING, MIRRORING }

    data class State(
        val phase: Phase = Phase.OFF,
        /** The monitor it is on, while not [Phase.OFF]. */
        val screen: String? = null,
        /** False while what is captured is hidden (Android 14+ reports it). */
        val contentVisible: Boolean = true,
        /** One of LinkDesk's own screens is in front on the phone, so the mouse sends no touches. */
        val linkDeskInFront: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Called when mirroring ends by itself or by the user, with the monitor it was on and a note saying why. */
    var onEnded: ((screen: String, note: String) -> Unit)? = null

    private val output = SwitchableSink()
    val screen = MirrorScreen(output)

    private val handler = Handler(Looper.getMainLooper())
    private val projectionManager = context.getSystemService(MediaProjectionManager::class.java)
    private val displayManager = context.getSystemService(DisplayManager::class.java)

    // Each request for permission has its number; answers to an older one are ignored.
    private var request = 0
    private var permission: Pair<Int, Intent>? = null

    // Service starts asked for that have not reached onStartCommand yet: stopping the service
    // before it goes into the foreground would crash the app, so it stops itself then.
    private var serviceStartsPending = 0
    private var projection: MediaProjection? = null
    private var monitorSize: FrameSize? = null
    private var phoneSize: FrameSize? = null
    private var densityDpi = DisplayMetrics.DENSITY_DEFAULT
    private var layout: MirrorLayout? = null

    // The pointer on the mirror, in monitor pixels, and what it does on the phone.
    private var pointer: PointerTracker? = null
    private val planner = GesturePlanner(slopPx = ViewConfiguration.get(context).scaledTouchSlop.toFloat())
    private val longPress = Runnable { gestures.perform(planner.longPressDue(SystemClock.uptimeMillis())) }

    private val consentTimeout = Runnable { end(context.getString(R.string.mirror_note_not_asked)) }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() = end(context.getString(R.string.mirror_note_stopped))

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (width > 0 && height > 0) {
                phoneSize = FrameSize(width, height)
                relayout()
            }
        }

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            _state.value = _state.value.copy(contentVisible = isVisible)
        }
    }

    // The phone turned: the capture follows (before Android 14, which says so through the projection).
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY || projection == null) return
            readPhoneDisplay()
            relayout()
        }
    }

    /** At most this many frames a second, e.g. lower while the phone is hot; see [place] for the monitor's own limit. */
    var frameRateLimit: Int = FrameRatePolicy.NORMAL_FPS
        set(value) {
            field = value
            applyFrameRate()
        }

    private var refreshHz: Int? = null

    /**
     * Where the desk puts the item: on [screenId], [size] pixels refreshed [refreshHz] times a
     * second, its frames to [sink]; or nowhere (null), which ends mirroring. Called on every
     * change of the desk.
     */
    fun place(screenId: String?, size: FrameSize?, sink: FrameSink?, refreshHz: Int? = null) {
        if (screenId == null || size == null) {
            if (_state.value.phase != Phase.OFF) end(null)
            return
        }
        output.target = sink
        this.refreshHz = refreshHz
        applyFrameRate()
        val sizeChanged = size != monitorSize
        monitorSize = size
        if (sizeChanged) resizePointer(size)
        when (_state.value.phase) {
            Phase.OFF -> ask(screenId, size)
            Phase.ASKING -> {
                _state.value = _state.value.copy(screen = screenId)
                if (sizeChanged) showAsking(size)
            }
            Phase.MIRRORING -> {
                _state.value = _state.value.copy(screen = screenId)
                relayout()
            }
        }
    }

    // Whether one of LinkDesk's own screens is in front on the phone.
    private var linkDeskInFront = false

    /**
     * One of LinkDesk's own screens came in front on the phone ([inFront]) or left. While it is,
     * the mirror shows LinkDesk itself (the touchpad, say), where a tap would click the mirror
     * again, for ever: no touches are sent, and the monitor and the phone say so.
     */
    fun setLinkDeskInFront(inFront: Boolean) {
        linkDeskInFront = inFront
        gestures.blocked = inFront
        applyLinkDeskNotice()
    }

    // Only where LinkDesk would send touches: not in the build without them, nor before mirroring.
    private fun applyLinkDeskNotice() {
        val shown = linkDeskInFront && controlsPhone && _state.value.phase == Phase.MIRRORING
        screen.setNotice(if (shown) context.getString(R.string.mirror_linkdesk_in_front) else null)
        if (_state.value.linkDeskInFront != shown) _state.value = _state.value.copy(linkDeskInFront = shown)
    }

    /** Ends mirroring, e.g. from the phone or the notification; the monitor shows its card. */
    fun stop() {
        if (_state.value.phase != Phase.OFF) end(context.getString(R.string.mirror_note_stopped))
    }

    /** The prompt for request [id] is on the phone. */
    internal fun onConsentShown(id: Int) {
        if (id == request) handler.removeCallbacks(consentTimeout)
    }

    /** The user answered request [id]: [resultCode] and [data] as Android gave them. */
    internal fun onConsentResult(id: Int, resultCode: Int, data: Intent?) {
        if (id != request || _state.value.phase != Phase.ASKING) return
        if (resultCode != Activity.RESULT_OK || data == null) {
            end(context.getString(R.string.mirror_note_refused))
            return
        }
        permission = resultCode to data
        // Android 14+ lets the projection start only from a foreground service of that type.
        try {
            ContextCompat.startForegroundService(context, MirrorService.startIntent(context, id))
            serviceStartsPending++
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not start the mirroring service", e)
            end(context.getString(R.string.mirror_note_failed))
        }
    }

    /** [MirrorService] is in the foreground for request [id]: the capture can start. */
    internal fun onServiceStarted(id: Int) {
        serviceStartsPending = (serviceStartsPending - 1).coerceAtLeast(0)
        val granted = permission
        if (id != request || _state.value.phase != Phase.ASKING || granted == null) {
            // Ended meanwhile: the service is in the foreground now, so it may stop.
            if (_state.value.phase != Phase.MIRRORING && serviceStartsPending == 0) {
                context.stopService(Intent(context, MirrorService::class.java))
            }
            return
        }
        permission = null
        val started = try {
            projectionManager.getMediaProjection(granted.first, granted.second)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not start the projection", e)
            null
        }
        if (started == null) {
            end(context.getString(R.string.mirror_note_failed))
            return
        }
        projection = started
        // Required before capturing from Android 14.
        started.registerCallback(projectionCallback, handler)
        readPhoneDisplay()
        val size = monitorSize ?: return end(null)
        val phone = phoneSize ?: return end(context.getString(R.string.mirror_note_failed))
        val newLayout = MirrorLayout(phone, size)
        if (!screen.start(started, newLayout, densityDpi)) {
            end(context.getString(R.string.mirror_note_failed))
            return
        }
        layout = newLayout
        gestures.screenHeight = phone.height
        displayManager.registerDisplayListener(displayListener, handler)
        _state.value = _state.value.copy(phase = Phase.MIRRORING, contentVisible = true)
        applyLinkDeskNotice()
    }

    /** [MirrorService] could not go into the foreground for request [id]. */
    internal fun onServiceFailed(id: Int) {
        serviceStartsPending = (serviceStartsPending - 1).coerceAtLeast(0)
        if (id == request) end(context.getString(R.string.mirror_note_failed))
    }

    // Input from the desk, in monitor pixels.

    fun onMouse(sample: MouseSample) {
        val tracker = pointer ?: return
        if (!controlsPhone) return
        val now = SystemClock.uptimeMillis()
        for (action in tracker.process(sample)) {
            val current = layout
            when (action) {
                is PointerAction.Moved -> {
                    screen.moveCursor(action.x, action.y)
                    if (current != null) gestures.perform(planner.move(current.toPhone(action.x, action.y)))
                }
                is PointerAction.Pressed -> {
                    if (current == null || !mirroring()) continue
                    // A press on a bar is not on the phone.
                    if (action.button == MouseButton.PRIMARY && !current.contains(tracker.x, tracker.y)) continue
                    gestures.perform(planner.press(action.button, current.toPhone(tracker.x, tracker.y), now))
                    planner.longPressAt?.let { at ->
                        handler.removeCallbacks(longPress)
                        handler.postAtTime(longPress, at)
                    }
                }
                is PointerAction.Released -> {
                    handler.removeCallbacks(longPress)
                    if (current != null) gestures.perform(planner.release(action.button, current.toPhone(tracker.x, tracker.y)))
                }
                is PointerAction.Scrolled -> if (current != null && mirroring() && current.contains(tracker.x, tracker.y)) {
                    gestures.perform(planner.wheel(action.steps, current.toPhone(tracker.x, tracker.y), current.phone.height))
                }
            }
        }
    }

    /** Puts the pointer at ([x], [y]), e.g. as it comes over from another monitor. */
    fun warpTo(x: Float, y: Float) {
        val tracker = pointer ?: return
        if (!controlsPhone) return
        tracker.moveTo(x, y)
        screen.moveCursor(tracker.x, tracker.y)
    }

    fun hidePointer() = screen.hideCursor()

    /** Lets go of everything held, e.g. when the pointer leaves: a finger down lifts. */
    fun release() {
        handler.removeCallbacks(longPress)
        val tracker = pointer ?: return
        val at = layout?.toPhone(tracker.x, tracker.y)
        tracker.releaseAll()
        if (at != null) gestures.perform(planner.cancel(at)) else planner.cancel(PhonePoint(0f, 0f))
    }

    fun debugSummary(): String = "phone mirror ${_state.value} | ${screen.debugSummary()} | ${gestures.debugSummary()}"

    private fun mirroring() = _state.value.phase == Phase.MIRRORING

    // Never faster than the monitor shows them.
    private fun applyFrameRate() {
        screen.maxFps = refreshHz?.takeIf { it > 0 }?.let { minOf(it, frameRateLimit) } ?: frameRateLimit
    }

    private fun ask(screenId: String, size: FrameSize) {
        request++
        _state.value = State(Phase.ASKING, screenId)
        showAsking(size)
        // Shown by an activity, which Android may not let LinkDesk open from the background.
        handler.postDelayed(consentTimeout, CONSENT_TIMEOUT_MS)
        try {
            context.startActivity(MirrorConsentActivity.intent(context, request))
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not ask to capture the screen", e)
            end(context.getString(R.string.mirror_note_not_asked))
        }
    }

    private fun showAsking(size: FrameSize) {
        screen.showMessage(size, context.getString(R.string.mirror_asking_title), context.getString(R.string.mirror_asking_caption))
    }

    private fun end(note: String?) {
        val ending = _state.value
        handler.removeCallbacks(consentTimeout)
        release()
        request++
        permission = null
        projection?.let {
            it.unregisterCallback(projectionCallback)
            runCatching { it.stop() }
            displayManager.unregisterDisplayListener(displayListener)
        }
        projection = null
        layout = null
        screen.stop()
        if (serviceStartsPending == 0) context.stopService(Intent(context, MirrorService::class.java))
        _state.value = State()
        screen.setNotice(null)
        monitorSize = null
        output.target = null
        if (note != null && ending.screen != null) onEnded?.invoke(ending.screen, note)
    }

    private fun relayout() {
        val monitor = monitorSize ?: return
        val phone = phoneSize ?: return
        if (projection == null) return
        val newLayout = MirrorLayout(phone, monitor)
        if (newLayout == layout) return
        layout = newLayout
        gestures.screenHeight = phone.height
        screen.relayout(newLayout, densityDpi)
    }

    // The phone's whole screen, in its current orientation.
    @Suppress("DEPRECATION") // getRealMetrics: the only way before Android 11, and still right for the default display.
    private fun readPhoneDisplay() {
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY) ?: return
        val metrics = DisplayMetrics()
        display.getRealMetrics(metrics)
        if (metrics.widthPixels > 0 && metrics.heightPixels > 0) phoneSize = FrameSize(metrics.widthPixels, metrics.heightPixels)
        densityDpi = metrics.densityDpi
    }

    private fun resizePointer(size: FrameSize) {
        val old = pointer
        if (old != null && old.width == size.width && old.height == size.height) return
        release()
        pointer = PointerTracker(size.width, size.height).apply { old?.let { moveTo(it.x, it.y) } }
    }

    private companion object {
        const val TAG = "PhoneMirror"
        const val CONSENT_TIMEOUT_MS = 10_000L
    }
}
