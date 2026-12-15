package dev.rajab.linkdesk.ui

import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.rajab.linkdesk.LinkDeskApplication

class MainActivity : ComponentActivity() {
    private val container by lazy { (application as LinkDeskApplication).container }

    private val viewModel: MainViewModel by viewModels {
        viewModelFactory { initializer { MainViewModel(container) } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Permissions are offered once, on a welcome page; later from the Permissions page only.
        if (savedInstanceState == null && !PermissionsActivity.welcomed(this)) {
            startActivity(PermissionsActivity.intent(this, welcome = true))
        }
        container.onOpened()
        handleUsbIntent(intent)
        setContent {
            LinkDeskTheme {
                MainScreen(
                    viewModel = viewModel,
                    previewSink = container.previewSink,
                    onOpenAccessibilitySettings = {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                    onOpenTouchpad = { startActivity(Intent(this, TouchpadActivity::class.java)) },
                    onOpenPermissions = { startActivity(PermissionsActivity.intent(this)) },
                    onQuit = {
                        viewModel.quit()
                        finishAndRemoveTask()
                    },
                )
            }
        }
    }

    // Android lets LinkDesk read the phone's clipboard only while it is on screen.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) container.browser.clipboard.refreshFromPhone()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleUsbIntent(intent)
    }

    // Opening the app from Android's "use LinkDesk for this USB device" prompt grants permission.
    private fun handleUsbIntent(intent: Intent) {
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) container.displayLink.rescan()
    }
}
