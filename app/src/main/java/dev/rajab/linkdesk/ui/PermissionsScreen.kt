package dev.rajab.linkdesk.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.rajab.linkdesk.BuildConfig
import dev.rajab.linkdesk.R
import dev.rajab.linkdesk.displaylink.DisplayLinkState
import dev.rajab.linkdesk.input.InputCaptureService
import dev.rajab.linkdesk.permissions.PermissionStatus

@Composable
fun PermissionsScreen(
    welcome: Boolean,
    captureServiceOn: Boolean,
    showRestrictedSettingsTip: Boolean,
    notifications: PermissionStatus,
    displayLink: DisplayLinkState,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onNotifications: () -> Unit,
    onAllowDisplayLink: () -> Unit,
    onDone: () -> Unit,
) {
    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(if (welcome) R.string.welcome_title else R.string.permissions_title),
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.weight(1f),
                )
                if (!welcome) TextButton(onClick = onDone) { Text(stringResource(R.string.action_close)) }
            }
            Text(
                stringResource(if (welcome) R.string.welcome_intro else R.string.permissions_intro),
                style = MaterialTheme.typography.bodyMedium,
            )

            // Builds without the accessibility service have nothing to turn on here.
            if (BuildConfig.ACCESSIBILITY_SERVICE) {
                PermissionCard(
                    title = stringResource(R.string.permission_capture_title),
                    description = stringResource(
                        if (InputCaptureService.MOUSE_CAPTURE_SUPPORTED) {
                            R.string.permission_capture_description
                        } else {
                            R.string.permission_capture_description_keyboard_only
                        },
                    ),
                    status = stringResource(if (captureServiceOn) R.string.permission_on else R.string.permission_off),
                    ok = captureServiceOn,
                ) {
                    if (!captureServiceOn) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onOpenAccessibilitySettings) { Text(stringResource(R.string.action_open_accessibility_settings)) }
                            if (showRestrictedSettingsTip) {
                                OutlinedButton(onClick = onOpenAppInfo) { Text(stringResource(R.string.action_open_app_info)) }
                            }
                        }
                        Text(stringResource(R.string.permission_capture_steps), style = MaterialTheme.typography.bodySmall)
                        if (showRestrictedSettingsTip) {
                            Text(stringResource(R.string.permission_restricted_settings_tip), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            // Only the accessibility service posts a notification.
            if (BuildConfig.ACCESSIBILITY_SERVICE) {
                PermissionCard(
                    title = stringResource(R.string.permission_notifications_title),
                    description = stringResource(R.string.permission_notifications_description),
                    status = stringResource(
                        when (notifications) {
                            PermissionStatus.GRANTED -> R.string.permission_allowed
                            PermissionStatus.ASK -> R.string.permission_not_allowed
                            PermissionStatus.OPEN_SETTINGS -> R.string.permission_blocked
                        },
                    ),
                    ok = notifications == PermissionStatus.GRANTED,
                ) {
                    when (notifications) {
                        PermissionStatus.ASK -> Button(onClick = onNotifications) { Text(stringResource(R.string.action_allow)) }
                        PermissionStatus.OPEN_SETTINGS ->
                            Button(onClick = onNotifications) { Text(stringResource(R.string.action_open_notification_settings)) }
                        PermissionStatus.GRANTED -> Unit
                    }
                }
            }

            PermissionCard(
                title = stringResource(R.string.permission_usb_title),
                description = stringResource(R.string.permission_usb_description),
                status = stringResource(
                    when (displayLink) {
                        DisplayLinkState.NotInBuild -> R.string.permission_usb_not_in_build
                        DisplayLinkState.NoAdapter -> R.string.permission_usb_no_adapter
                        DisplayLinkState.PermissionNeeded -> R.string.permission_not_allowed
                        DisplayLinkState.AdapterBusy -> R.string.permission_usb_busy
                        else -> R.string.permission_allowed
                    },
                ),
                ok = displayLink !is DisplayLinkState.PermissionNeeded && displayLink !is DisplayLinkState.NotInBuild,
            ) {
                if (displayLink is DisplayLinkState.PermissionNeeded) {
                    Button(onClick = onAllowDisplayLink) { Text(stringResource(R.string.action_allow)) }
                }
            }

            PermissionCard(
                title = stringResource(R.string.permission_touchpad_title),
                description = stringResource(R.string.permission_touchpad_description),
                status = stringResource(R.string.permission_always_available),
                ok = true,
            )

            PermissionCard(
                title = stringResource(R.string.permission_internet_title),
                description = stringResource(R.string.permission_internet_description),
                status = stringResource(R.string.permission_always_available),
                ok = true,
            )

            if (welcome) {
                Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_continue)) }
            }
        }
    }
}

@Composable
private fun PermissionCard(
    title: String,
    description: String,
    status: String,
    ok: Boolean,
    actions: @Composable () -> Unit = {},
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(
                    status,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }
            Text(description, style = MaterialTheme.typography.bodySmall)
            actions()
        }
    }
}
