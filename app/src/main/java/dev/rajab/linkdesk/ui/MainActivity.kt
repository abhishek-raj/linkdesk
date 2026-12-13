package dev.rajab.linkdesk.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.rajab.linkdesk.LinkDeskApplication

class MainActivity : ComponentActivity() {
    private val container by lazy { (application as LinkDeskApplication).container }

    private val viewModel: MainViewModel by viewModels {
        viewModelFactory { initializer { MainViewModel(container) } }
    }

    // The capture notification is the touch-reachable way to release a captured mouse.
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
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
                    onQuit = {
                        viewModel.quit()
                        finishAndRemoveTask()
                    },
                )
            }
        }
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
