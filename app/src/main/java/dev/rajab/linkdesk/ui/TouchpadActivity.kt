package dev.rajab.linkdesk.ui

import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.rajab.linkdesk.LinkDeskApplication
import dev.rajab.linkdesk.input.OnScreenKeyboard
import dev.rajab.linkdesk.input.StickyModifiers
import dev.rajab.linkdesk.input.TouchpadGestures

/** The phone as a touchpad and keyboard for what the monitor shows. */
class TouchpadActivity : ComponentActivity() {
    private val container by lazy { (application as LinkDeskApplication).container }
    private lateinit var keyboard: OnScreenKeyboard
    private lateinit var touchpad: TouchpadGestures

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
        setContent {
            LinkDeskTheme {
                TouchpadScreen(
                    touchpad = touchpad,
                    keyboard = keyboard,
                    inputAvailable = container.inputCapture.inputAvailable,
                    source = container.sourceSwitch.active,
                    onClose = ::finish,
                )
            }
        }
    }

    override fun onPause() {
        // Nothing may stay pressed while the screen is away.
        keyboard.releaseAll()
        touchpad.releaseAll(SystemClock.uptimeMillis())
        super.onPause()
    }
}
