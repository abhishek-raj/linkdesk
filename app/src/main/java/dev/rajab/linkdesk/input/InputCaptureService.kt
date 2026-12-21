package dev.rajab.linkdesk.input

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import dev.rajab.linkdesk.LinkDeskApplication
import dev.rajab.linkdesk.diagnostics.EventLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Routes external keyboard and mouse input to the remote terminal while capture is on,
 * regardless of which app is in the foreground. The phone's touchscreen and built-in keys
 * are never captured.
 *
 * Accessibility services see key events before apps do and, from Android 14, can take
 * mouse events away from the rest of the system.
 */
class InputCaptureService : AccessibilityService() {

    private data class Routing(val filterKeys: Boolean, val captureInput: Boolean)

    private lateinit var input: InputRouter
    private lateinit var capture: InputCaptureController
    private lateinit var notifier: CaptureNotifier
    private lateinit var log: EventLog
    private var keysCaptured = 0
    private var keysPassedThrough = 0
    private val keyRouter = KeyRouter()
    private var scope: CoroutineScope? = null
    private val handler = Handler(Looper.getMainLooper())

    // Captured keys never reach a window, so Android does not auto-repeat them; this does.
    private val keyRepeater = KeyRepeater<KeyEvent>(
        scheduler = object : KeyRepeater.Scheduler {
            override fun schedule(delayMs: Long, task: Runnable) {
                handler.postDelayed(task, delayMs)
            }

            override fun cancel(task: Runnable) = handler.removeCallbacks(task)
        },
        timeoutMs = { ViewConfiguration.getKeyRepeatTimeout().toLong() },
        delayMs = { ViewConfiguration.getKeyRepeatDelay().toLong() },
    ) { event, repeatCount ->
        // Android marks the first repeat of a held key as a long press.
        val flags = if (repeatCount == 1) event.flags or KeyEvent.FLAG_LONG_PRESS else event.flags
        if (capturing) input.onKey(KeyEvent.changeTimeRepeat(event, SystemClock.uptimeMillis(), repeatCount, flags))
    }

    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = Unit
        override fun onInputDeviceChanged(deviceId: Int) = Unit
        override fun onInputDeviceRemoved(deviceId: Int) = keyRepeater.onDeviceRemoved(deviceId)
    }

    // Main thread only, like every accessibility callback.
    private var capturing = false

    // Mouse buttons held in the last captured mouse event, to see side buttons being pressed.
    private var mouseButtons = 0

    private val releaseReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = capture.setCaptureRequested(false)
    }

    override fun onServiceConnected() {
        val container = (application as LinkDeskApplication).container
        input = container.inputRouter
        container.phoneGestures.attach(this)
        capture = container.inputCapture
        notifier = CaptureNotifier(this)
        log = container.inputLog
        log.add("service connected")
        ContextCompat.registerReceiver(
            this,
            releaseReceiver,
            IntentFilter(CaptureNotifier.ACTION_RELEASE_CAPTURE),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        getSystemService(InputManager::class.java).registerInputDeviceListener(deviceListener, handler)
        capture.onServiceConnectionChanged(true)

        scope = MainScope().apply {
            launch {
                // Keys are filtered whenever input is possible so the hotkey can turn capture on.
                combine(capture.inputAvailable, capture.captureActive, ::Routing)
                    .distinctUntilChanged()
                    .collect(::applyRouting)
            }
        }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val external = event.device?.isExternal == true
        val consumed = when (event.action) {
            KeyEvent.ACTION_DOWN -> onKeyDown(event, external)
            KeyEvent.ACTION_UP -> keyRouter.onKeyUp(event.deviceId, event.keyCode).also { consumed ->
                keyRepeater.onKeyUp(event.deviceId)
                // Pages need key releases too, e.g. to stop a held arrow key.
                if (consumed && capturing && !event.isFromMouse) input.onKey(event)
            }
            else -> false
        }
        // Which keys were typed is never logged: diagnostics are pasted into bug reports.
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (consumed) keysCaptured++ else keysPassedThrough++
        }
        return consumed
    }

    override fun onMotionEvent(event: MotionEvent) {
        if (!capturing) return
        // A mouse's side buttons arrive as button bits in its events. Android also turns them
        // into BACK/FORWARD keys for the phone's foreground app; those keys come from a mouse,
        // not a keyboard, so Android never offers them to accessibility services to consume.
        val pressed = event.buttonState and mouseButtons.inv()
        mouseButtons = event.buttonState
        if (pressed and MotionEvent.BUTTON_BACK != 0) navigate(KeyEvent.KEYCODE_BACK)
        if (pressed and MotionEvent.BUTTON_FORWARD != 0) navigate(KeyEvent.KEYCODE_FORWARD)
        input.onMouse(event.toMouseSample())
    }

    private fun navigate(keyCode: Int) {
        // Which button; this is not typed text.
        log.add("mouse ${KeyEvent.keyCodeToString(keyCode)}")
        input.onMouseNavigation(keyCode)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent): Boolean {
        tearDown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        tearDown()
        super.onDestroy()
    }

    private fun onKeyDown(event: KeyEvent, external: Boolean): Boolean {
        if (external && event.repeatCount == 0 && CaptureHotkey.matches(event)) {
            keyRepeater.stop()
            keyRouter.onKeyDown(event.deviceId, event.keyCode, repeatCount = 0, capture = true)
            log.add("hotkey pressed while capturing=$capturing; keys since last entry: captured=$keysCaptured passed=$keysPassedThrough")
            keysCaptured = 0
            keysPassedThrough = 0
            // The touchpad screen holding the mouse takes the hotkey to let go of it, as it says.
            if (capture.hotkeyOverride?.invoke() != true) capture.toggleCapture()
            return true
        }
        // Keys pressed while the phone's screen has the keyboard type into the phone itself.
        val takeKey = capturing && external && !input.keysStayOnPhone(event)
        val consume = keyRouter.onKeyDown(event.deviceId, event.keyCode, event.repeatCount, takeKey)
        // A mouse's side buttons arrive as BACK/FORWARD keys; swallow them without typing.
        val delivered = consume && capturing && !event.isFromMouse
        if (delivered) input.onKey(event)
        when {
            // Should Android ever repeat captured keys itself, let it.
            event.repeatCount > 0 -> keyRepeater.stop()
            delivered -> keyRepeater.onKeyDown(event.deviceId, event.keyCode, KeyEvent(event), repeats(event.keyCode))
            else -> keyRepeater.stop()
        }
        return consume
    }

    private fun applyRouting(routing: Routing) {
        val info = serviceInfo ?: return
        info.flags = if (routing.filterKeys) {
            info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        } else {
            info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS.inv()
        }
        // Before Android 14 the mouse cannot be taken from other apps; the touchpad screen captures it.
        if (MOUSE_CAPTURE_SUPPORTED) info.motionEventSources = if (routing.captureInput) InputDevice.SOURCE_MOUSE else 0
        serviceInfo = info
        val applied = serviceInfo
        val motionSources = if (MOUSE_CAPTURE_SUPPORTED) Integer.toHexString(applied?.motionEventSources ?: -1) else "unsupported"
        log.add("routing $routing -> flags=0x${Integer.toHexString(applied?.flags ?: -1)} motionSources=$motionSources")

        if (!routing.captureInput) keyRepeater.stop()
        if (capturing && !routing.captureInput) input.releasePointer()
        mouseButtons = 0
        capturing = routing.captureInput
        if (capturing) notifier.show() else notifier.hide()
    }

    private fun tearDown() {
        val activeScope = scope ?: return
        log.add("service disconnected")
        scope = null
        activeScope.cancel()
        (application as LinkDeskApplication).container.phoneGestures.detach(this)
        keyRepeater.stop()
        getSystemService(InputManager::class.java).unregisterInputDeviceListener(deviceListener)
        unregisterReceiver(releaseReceiver)
        notifier.hide()
        if (capturing) input.releasePointer()
        capturing = false
        capture.onServiceConnectionChanged(false)
    }

    /** Modifier and lock keys do not repeat, as on desktop systems. */
    private fun repeats(keyCode: Int) = !KeyEvent.isModifierKey(keyCode) && keyCode !in LOCK_KEYS

    companion object {
        /** Android 14 lets accessibility services take mouse events from every app. */
        val MOUSE_CAPTURE_SUPPORTED = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        private val LOCK_KEYS = setOf(KeyEvent.KEYCODE_CAPS_LOCK, KeyEvent.KEYCODE_NUM_LOCK, KeyEvent.KEYCODE_SCROLL_LOCK)
    }
}
