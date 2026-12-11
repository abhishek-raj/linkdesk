package dev.rajab.linkdesk.ui

import android.content.ClipData
import android.view.SurfaceView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rajab.linkdesk.R
import dev.rajab.linkdesk.display.SurfacePreviewSink
import dev.rajab.linkdesk.displaylink.DisplayLinkState
import dev.rajab.linkdesk.input.CaptureHotkey
import dev.rajab.linkdesk.session.SessionState
import dev.rajab.linkdesk.settings.ConnectionSettings
import dev.rajab.linkdesk.ssh.SshTarget
import kotlinx.coroutines.launch

@Composable
fun MainScreen(
    viewModel: MainViewModel,
    previewSink: SurfacePreviewSink,
    onOpenAccessibilitySettings: () -> Unit,
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val session by viewModel.sessionState.collectAsStateWithLifecycle()
    val captureActive by viewModel.captureActive.collectAsStateWithLifecycle()
    val serviceConnected by viewModel.inputServiceConnected.collectAsStateWithLifecycle()
    val publicKey by viewModel.publicKey.collectAsStateWithLifecycle()
    val displayLink by viewModel.displayLinkState.collectAsStateWithLifecycle()
    val displaySize by viewModel.displaySize.collectAsStateWithLifecycle()

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
            SessionStatus(session)
            ConnectionForm(
                saved = settings,
                session = session,
                onConnect = viewModel::connect,
                onDisconnect = viewModel::disconnect,
                onForgetHostKey = viewModel::forgetHostKey,
            )
            ClientKeySection(publicKey)
            CaptureSection(
                serviceConnected = serviceConnected,
                sessionConnected = session is SessionState.Connected,
                captureActive = captureActive,
                onCaptureChange = viewModel::setCaptureRequested,
                onOpenAccessibilitySettings = onOpenAccessibilitySettings,
            )
            DisplayLinkSection(
                state = displayLink,
                onRequestPermission = viewModel::requestDisplayLinkPermission,
                onRescan = viewModel::rescanDisplayLink,
            )
            val frameSize = displaySize ?: settings.outputSize
            FramePreview(previewSink, frameSize.width, frameSize.height)
            DiagnosticsButton(viewModel)
        }
    }
}

@Composable
private fun SessionStatus(session: SessionState) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when (session) {
                SessionState.Disconnected -> Text(stringResource(R.string.status_disconnected))
                is SessionState.Connecting ->
                    Text(stringResource(R.string.status_connecting, session.target.display()))
                is SessionState.Connected -> {
                    Text(stringResource(R.string.status_connected, session.target.display()))
                    session.title?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    Text(
                        stringResource(R.string.status_host_key, session.hostKeyFingerprint),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                is SessionState.Failed -> Text(session.message, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun ConnectionForm(
    saved: ConnectionSettings,
    session: SessionState,
    onConnect: (ConnectionSettings) -> Unit,
    onDisconnect: () -> Unit,
    onForgetHostKey: (String, Int) -> Unit,
) {
    var host by rememberSaveable { mutableStateOf(saved.host) }
    var port by rememberSaveable { mutableStateOf(saved.port.toString()) }
    var username by rememberSaveable { mutableStateOf(saved.username) }
    var textSize by rememberSaveable { mutableStateOf(saved.textSizePx.toString()) }
    var width by rememberSaveable { mutableStateOf(saved.outputWidthPx.toString()) }
    var height by rememberSaveable { mutableStateOf(saved.outputHeightPx.toString()) }
    var formError by rememberSaveable { mutableStateOf<String?>(null) }

    val idle = session is SessionState.Disconnected || session is SessionState.Failed
    val numeric = KeyboardOptions(keyboardType = KeyboardType.Number)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FormField(stringResource(R.string.field_host), host, { host = it }, idle, Modifier.weight(2f))
            FormField(stringResource(R.string.field_port), port, { port = it }, idle, Modifier.weight(1f), numeric)
        }
        FormField(stringResource(R.string.field_username), username, { username = it }, idle, Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FormField(stringResource(R.string.field_text_size), textSize, { textSize = it }, idle, Modifier.weight(1f), numeric)
            FormField(stringResource(R.string.field_width), width, { width = it }, idle, Modifier.weight(1f), numeric)
            FormField(stringResource(R.string.field_height), height, { height = it }, idle, Modifier.weight(1f), numeric)
        }
        formError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (idle) {
                Button(onClick = {
                    ConnectionSettings.parse(host, port, username, textSize, width, height)
                        .onSuccess { formError = null; onConnect(it) }
                        .onFailure { formError = it.message }
                }) { Text(stringResource(R.string.action_connect)) }
                TextButton(onClick = {
                    port.trim().toIntOrNull()?.let { onForgetHostKey(host.trim(), it) }
                }) { Text(stringResource(R.string.action_forget_host_key)) }
            } else {
                OutlinedButton(onClick = onDisconnect) { Text(stringResource(R.string.action_disconnect)) }
            }
        }
    }
}

@Composable
private fun FormField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    modifier: Modifier,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        enabled = enabled,
        singleLine = true,
        keyboardOptions = keyboardOptions,
        modifier = modifier,
    )
}

@Composable
private fun ClientKeySection(publicKey: String?) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.key_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.key_instructions), style = MaterialTheme.typography.bodySmall)
        SelectionContainer {
            Text(
                publicKey ?: stringResource(R.string.key_loading),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        OutlinedButton(
            enabled = publicKey != null,
            onClick = {
                val key = publicKey ?: return@OutlinedButton
                scope.launch { clipboard.setClipEntry(ClipData.newPlainText("SSH public key", key).toClipEntry()) }
            },
        ) { Text(stringResource(R.string.action_copy_key)) }
    }
}

@Composable
private fun CaptureSection(
    serviceConnected: Boolean,
    sessionConnected: Boolean,
    captureActive: Boolean,
    onCaptureChange: (Boolean) -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.capture_title), style = MaterialTheme.typography.titleMedium)
        if (!serviceConnected) {
            Text(stringResource(R.string.capture_service_off), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = onOpenAccessibilitySettings) {
                Text(stringResource(R.string.action_open_accessibility_settings))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.capture_switch), modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = captureActive,
                onCheckedChange = onCaptureChange,
                enabled = serviceConnected && sessionConnected,
            )
        }
        Text(stringResource(R.string.capture_hint, CaptureHotkey.LABEL), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun DisplayLinkSection(
    state: DisplayLinkState,
    onRequestPermission: () -> Unit,
    onRescan: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.displaylink_title), style = MaterialTheme.typography.titleMedium)
        val description = when (state) {
            DisplayLinkState.NotInBuild -> stringResource(R.string.displaylink_not_in_build)
            DisplayLinkState.NoAdapter -> stringResource(R.string.displaylink_no_adapter)
            DisplayLinkState.PermissionNeeded -> stringResource(R.string.displaylink_permission_needed)
            DisplayLinkState.WaitingForMonitor -> stringResource(R.string.displaylink_waiting_for_monitor)
            is DisplayLinkState.Active -> stringResource(
                R.string.displaylink_active,
                state.mode.width,
                state.mode.height,
                state.mode.refreshHz,
            )
            is DisplayLinkState.Failed -> state.message
        }
        Text(
            description,
            style = MaterialTheme.typography.bodySmall,
            color = if (state is DisplayLinkState.Failed) MaterialTheme.colorScheme.error else Color.Unspecified,
        )
        when (state) {
            DisplayLinkState.PermissionNeeded -> OutlinedButton(onClick = onRequestPermission) {
                Text(stringResource(R.string.action_allow_usb))
            }
            DisplayLinkState.NoAdapter, is DisplayLinkState.Failed -> OutlinedButton(onClick = onRescan) {
                Text(stringResource(R.string.action_rescan))
            }
            else -> Unit
        }
    }
}

@Composable
private fun FramePreview(sink: SurfacePreviewSink, widthPx: Int, heightPx: Int) {
    val stats by sink.stats.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.preview_title), style = MaterialTheme.typography.titleMedium)
        AndroidView(
            factory = { context -> SurfaceView(context).apply { holder.addCallback(sink) } },
            onRelease = { view -> view.holder.removeCallback(sink) },
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(widthPx.toFloat() / heightPx),
        )
        Text(
            stringResource(
                R.string.preview_stats,
                stats.received,
                stats.shown,
                stats.droppedNoSurface,
                stats.droppedLockFailed,
                when (stats.lastFrameHasContent) {
                    true -> "yes"
                    false -> "no"
                    null -> "?"
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
        )
    }
}

private fun SshTarget.display(): String = "$username@$host:$port"

@Composable
private fun DiagnosticsButton(viewModel: MainViewModel) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    TextButton(onClick = {
        scope.launch {
            val report = viewModel.diagnostics()
            clipboard.setClipEntry(ClipData.newPlainText("LinkDesk diagnostics", report).toClipEntry())
        }
    }) { Text(stringResource(R.string.action_copy_diagnostics)) }
}
