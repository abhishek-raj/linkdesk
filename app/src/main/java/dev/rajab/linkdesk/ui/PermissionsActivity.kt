package dev.rajab.linkdesk.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rajab.linkdesk.LinkDeskApplication
import dev.rajab.linkdesk.permissions.PermissionStatus
import dev.rajab.linkdesk.permissions.notificationStatus

/**
 * What LinkDesk needs for each feature, whether it has it, and a way to grant it. Also shown
 * once on first start as a welcome, instead of asking for permissions every time LinkDesk opens.
 * Statuses are read again whenever the page comes back, e.g. from Android's settings.
 */
class PermissionsActivity : ComponentActivity() {
    private val container by lazy { (application as LinkDeskApplication).container }
    private val preferences by lazy { getSharedPreferences(PREFERENCES, MODE_PRIVATE) }

    // Bumped whenever statuses may have changed, so the page reads them again.
    private var refresh by mutableIntStateOf(0)

    private val notificationRequest = registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val welcome = intent.getBooleanExtra(EXTRA_WELCOME, false)
        setContent {
            LinkDeskTheme {
                val serviceConnected by container.inputCapture.serviceConnected.collectAsStateWithLifecycle()
                val displayLink by container.displayLink.state.collectAsStateWithLifecycle()
                val notifications = remember(refresh) { notificationState() }
                PermissionsScreen(
                    welcome = welcome,
                    captureServiceOn = serviceConnected,
                    showRestrictedSettingsTip = remember { installedOutsidePlay() },
                    notifications = notifications,
                    displayLink = displayLink,
                    onOpenAccessibilitySettings = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    onOpenAppInfo = {
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                    },
                    onNotifications = {
                        when (notifications) {
                            PermissionStatus.ASK -> askForNotifications()
                            PermissionStatus.OPEN_SETTINGS -> startActivity(
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
                            )
                            PermissionStatus.GRANTED -> Unit
                        }
                    },
                    onAllowDisplayLink = container.displayLink::requestPermission,
                    onDone = {
                        preferences.edit { putBoolean(KEY_WELCOMED, true) }
                        finish()
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh++
    }

    private fun notificationState() = notificationStatus(
        sdk = Build.VERSION.SDK_INT,
        permissionGranted = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
        notificationsEnabled = getSystemService(NotificationManager::class.java).areNotificationsEnabled(),
        asked = preferences.getBoolean(KEY_ASKED_NOTIFICATIONS, false),
        showRationale = shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS),
    )

    private fun askForNotifications() {
        preferences.edit { putBoolean(KEY_ASKED_NOTIFICATIONS, true) }
        notificationRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    // Android 13+ blocks accessibility access for apps installed from files ("restricted
    // settings") until it is allowed in App info; apps from Google Play are not affected.
    private fun installedOutsidePlay(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val installer = try {
            packageManager.getInstallSourceInfo(packageName).installingPackageName
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        return installer != PLAY_STORE
    }

    companion object {
        private const val EXTRA_WELCOME = "welcome"
        private const val PREFERENCES = "permissions"
        private const val KEY_WELCOMED = "welcomed"
        private const val KEY_ASKED_NOTIFICATIONS = "asked_notifications"
        private const val PLAY_STORE = "com.android.vending"

        fun intent(context: Context, welcome: Boolean = false): Intent =
            Intent(context, PermissionsActivity::class.java).putExtra(EXTRA_WELCOME, welcome)

        /** Whether the first-start welcome was shown and finished. */
        fun welcomed(context: Context): Boolean =
            context.getSharedPreferences(PREFERENCES, MODE_PRIVATE).getBoolean(KEY_WELCOMED, false)
    }
}
