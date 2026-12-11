package dev.rajab.linkdesk.input

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityEvent
import dev.rajab.linkdesk.LinkDeskApplication
import dev.rajab.linkdesk.session.SessionManager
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

    private lateinit var sessions: SessionManager
    private lateinit var capture: InputCaptureController
    private lateinit var notifier: CaptureNotifier
    private val keyRouter = KeyRouter()
    private var scope: CoroutineScope? = null

    // Main thread only, like every accessibility callback.
    private var capturing = false

    private val releaseReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = capture.setCaptureRequested(false)
    }

    override fun onServiceConnected() {
        val container = (application as LinkDeskApplication).container
        sessions = container.sessionManager
        capture = container.inputCapture
        notifier = CaptureNotifier(this)
        registerReceiver(releaseReceiver, IntentFilter(CaptureNotifier.ACTION_RELEASE_CAPTURE), RECEIVER_NOT_EXPORTED)
        capture.onServiceConnectionChanged(true)

        scope = MainScope().apply {
            launch {
                // Keys are filtered whenever a session is up so the hotkey can turn capture on.
                combine(capture.sessionConnected, capture.captureActive, ::Routing)
                    .distinctUntilChanged()
                    .collect(::applyRouting)
            }
        }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val external = event.device?.isExternal == true
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> onKeyDown(event, external)
            KeyEvent.ACTION_UP -> keyRouter.onKeyUp(event.deviceId, event.keyCode)
            else -> false
        }
    }

    override fun onMotionEvent(event: MotionEvent) {
        if (capturing) sessions.sendMouse(event.toMouseSample())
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
            keyRouter.onKeyDown(event.deviceId, event.keyCode, repeatCount = 0, capture = true)
            capture.toggleCapture()
            return true
        }
        val consume = keyRouter.onKeyDown(event.deviceId, event.keyCode, event.repeatCount, capturing && external)
        // A mouse's side buttons arrive as BACK/FORWARD keys; swallow them without typing.
        if (consume && capturing && !event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            sessions.sendKey(event.toKeyInput())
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
        info.motionEventSources = if (routing.captureInput) InputDevice.SOURCE_MOUSE else 0
        serviceInfo = info

        if (capturing && !routing.captureInput) sessions.releasePointer()
        capturing = routing.captureInput
        if (capturing) notifier.show() else notifier.hide()
    }

    private fun tearDown() {
        val activeScope = scope ?: return
        scope = null
        activeScope.cancel()
        unregisterReceiver(releaseReceiver)
        notifier.hide()
        if (capturing) sessions.releasePointer()
        capturing = false
        capture.onServiceConnectionChanged(false)
    }
}
