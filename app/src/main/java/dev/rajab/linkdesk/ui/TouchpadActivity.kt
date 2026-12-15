package dev.rajab.linkdesk.ui

import android.os.Bundle
import android.os.SystemClock
import android.annotation.SuppressLint
import android.hardware.input.InputManager
import android.view.InputDevice
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.rajab.linkdesk.LinkDeskApplication
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.rajab.linkdesk.input.CaptureHotkey
import dev.rajab.linkdesk.input.CapturedMouse
import dev.rajab.linkdesk.input.InputCaptureService
import dev.rajab.linkdesk.input.isFromMouse
import dev.rajab.linkdesk.input.KeyboardInputView
import dev.rajab.linkdesk.input.OnScreenKeyboard
import dev.rajab.linkdesk.input.StickyModifiers
import dev.rajab.linkdesk.input.TouchpadGestures

/**
 * The phone as a touchpad and keyboard for what the monitor shows. While it is open it also takes
 * a physical mouse (Android's pointer capture, which works on every supported Android version)
 * and keyboard, so they work without the accessibility service, e.g. before Android 14.
 */
class TouchpadActivity : ComponentActivity() {
    private val container by lazy { (application as LinkDeskApplication).container }
    private val inputManager by lazy { getSystemService(InputManager::class.java) }
    private lateinit var keyboard: OnScreenKeyboard
    private lateinit var touchpad: TouchpadGestures
    private lateinit var mouse: CapturedMouse
    private var inputView: KeyboardInputView? = null

    private var mouseConnected by mutableStateOf(false)
    private var mouseCaptured by mutableStateOf(false)

    // Whether to keep the mouse captured; off after the user releases it, until asked again.
    private var wantMouse = true

    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = onDevicesChanged()
        override fun onInputDeviceRemoved(deviceId: Int) = onDevicesChanged()
        override fun onInputDeviceChanged(deviceId: Int) = onDevicesChanged()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The phone is the input device here, so it should not go to sleep under the user's hand.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        keyboard = OnScreenKeyboard(container.inputRouter, StickyModifiers())
        touchpad = TouchpadGestures(
            naturalScroll = { container.settingsRepository.settings.value.naturalScroll },
            emit = container.inputRouter::onMouse,
        )
        mouse = CapturedMouse(container.inputRouter)
        mouseConnected = findMouse()
        setContent {
            LinkDeskTheme {
                TouchpadScreen(
                    touchpad = touchpad,
                    keyboard = keyboard,
                    inputAvailable = container.inputCapture.inputAvailable,
                    source = container.sourceSwitch.active,
                    mouseConnected = mouseConnected,
                    mouseCaptured = mouseCaptured,
                    onCaptureMouse = {
                        wantMouse = true
                        captureMouse()
                    },
                    onReleaseMouse = {
                        wantMouse = false
                        inputView?.releasePointerCapture()
                    },
                    createInputView = { context ->
                        KeyboardInputView(context, keyboard, mouse) { captured -> mouseCaptured = captured }
                            .also { inputView = it }
                    },
                    onClose = ::finish,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        inputManager.registerInputDeviceListener(deviceListener, null)
        // The accessibility service sees the hotkey first; while the mouse is held here, it lets go.
        container.inputCapture.hotkeyOverride = ::releaseMouseByHotkey
        onDevicesChanged()
    }

    override fun onStop() {
        inputManager.unregisterInputDeviceListener(deviceListener)
        if (container.inputCapture.hotkeyOverride == ::releaseMouseByHotkey) container.inputCapture.hotkeyOverride = null
        super.onStop()
    }

    private fun releaseMouseByHotkey(): Boolean {
        if (!mouseCaptured) return false
        wantMouse = false
        inputView?.releasePointerCapture()
        return true
    }

    // Android takes the mouse back whenever the window loses focus, e.g. for the notification shade.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            captureMouse()
            // Android lets LinkDesk read the phone's clipboard only while it is on screen.
            container.browser.clipboard.refreshFromPhone()
        }
    }

    /** A physical keyboard's keys go to the monitor too; with a captured mouse, its back button navigates. */
    // ComponentActivity marks its own override restricted; passing keys on through super is still
    // how an activity lets Android handle the keys it does not take.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.isFromMouse) {
            // Side buttons are read from the captured mouse's events; never close this screen.
            if (mouseCaptured) return true
            return super.dispatchKeyEvent(event)
        }
        if (event.device?.isExternal != true) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && CaptureHotkey.matches(event)) {
            if (mouseCaptured) {
                wantMouse = false
                inputView?.releasePointerCapture()
            } else {
                wantMouse = true
                captureMouse()
            }
            return true
        }
        // The hotkey's repeats and release stay here too.
        if (CaptureHotkey.matches(event)) return true
        container.inputRouter.onKey(event)
        return true
    }

    override fun onPause() {
        // Nothing may stay pressed while the screen is away.
        keyboard.releaseAll()
        touchpad.releaseAll(SystemClock.uptimeMillis())
        super.onPause()
    }

    private fun onDevicesChanged() {
        mouseConnected = findMouse()
        captureMouse()
    }

    // Not while the accessibility service already captures the mouse for LinkDesk (Android 14+;
    // before that it can only take the keyboard).
    private fun captureMouse() {
        val serviceHasMouse = InputCaptureService.MOUSE_CAPTURE_SUPPORTED && container.inputCapture.captureActive.value
        if (!wantMouse || !mouseConnected || mouseCaptured || serviceHasMouse) return
        inputView?.captureMouse()
    }

    private fun findMouse(): Boolean = inputManager.inputDeviceIds.any { id ->
        val device = inputManager.getInputDevice(id)
        device != null && device.isExternal && device.supportsSource(InputDevice.SOURCE_MOUSE)
    }
}
