package dev.rajab.linkdesk.ui

import android.content.ClipData
import android.content.Intent
import android.view.SurfaceView
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rajab.linkdesk.BuildConfig
import dev.rajab.linkdesk.R
import dev.rajab.linkdesk.browser.BrowserHome
import dev.rajab.linkdesk.browser.BrowserSession
import dev.rajab.linkdesk.browser.BrowserWindows
import dev.rajab.linkdesk.browser.Download
import dev.rajab.linkdesk.desk.DeskItem
import dev.rajab.linkdesk.desk.DeskLayout
import dev.rajab.linkdesk.mirror.PhoneMirror
import dev.rajab.linkdesk.displaylink.MonitorInfo
import dev.rajab.linkdesk.displaylink.OffMonitor
import dev.rajab.linkdesk.terminal.TerminalFontChoice
import dev.rajab.linkdesk.desk.DeskState
import dev.rajab.linkdesk.display.ContentSource
import dev.rajab.linkdesk.display.FrameRatePolicy
import dev.rajab.linkdesk.display.PointerSize
import dev.rajab.linkdesk.display.DisplayMode
import dev.rajab.linkdesk.display.SurfacePreviewSink
import dev.rajab.linkdesk.displaylink.DisplayLinkState
import dev.rajab.linkdesk.fl2000.Fl2000Options
import dev.rajab.linkdesk.fl2000.SyncPolarityChoice
import dev.rajab.linkdesk.input.CaptureHotkey
import dev.rajab.linkdesk.input.InputCaptureService
import dev.rajab.linkdesk.session.SessionState
import dev.rajab.linkdesk.settings.ConnectionSettings
import dev.rajab.linkdesk.ssh.SshTarget
import kotlinx.coroutines.launch

@Composable
fun MainScreen(
    viewModel: MainViewModel,
    previewSink: SurfacePreviewSink,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenTouchpad: () -> Unit,
    onChooseFontFile: () -> Unit,
    onOpenPermissions: () -> Unit,
    onQuit: () -> Unit,
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val frameRateLimit by viewModel.frameRateLimit.collectAsStateWithLifecycle()
    val session by viewModel.sessionState.collectAsStateWithLifecycle()
    val captureActive by viewModel.captureActive.collectAsStateWithLifecycle()
    val serviceConnected by viewModel.inputServiceConnected.collectAsStateWithLifecycle()
    val publicKey by viewModel.publicKey.collectAsStateWithLifecycle()
    val displayLink by viewModel.displayLinkState.collectAsStateWithLifecycle()
    val displaySize by viewModel.displaySize.collectAsStateWithLifecycle()
    val displayLinkEnabled by viewModel.displayLinkEnabled.collectAsStateWithLifecycle()
    val anotherAdapterNeedsPermission by viewModel.adapterNeedsPermission.collectAsStateWithLifecycle()
    val frescoNeedsPermission by viewModel.frescoNeedsPermission.collectAsStateWithLifecycle()
    val frescoOnUsb2 by viewModel.frescoOnUsb2.collectAsStateWithLifecycle()
    val inputAvailable by viewModel.inputAvailable.collectAsStateWithLifecycle()
    val contentSource by viewModel.contentSource.collectAsStateWithLifecycle()
    val deskState by viewModel.deskState.collectAsStateWithLifecycle()
    val terminals by viewModel.terminals.collectAsStateWithLifecycle()
    val monitors by viewModel.monitors.collectAsStateWithLifecycle()
    val offMonitors by viewModel.offMonitors.collectAsStateWithLifecycle()
    val monitorModes by viewModel.monitorModes.collectAsStateWithLifecycle()
    val terminalFontFellBack by viewModel.terminalFontFellBack.collectAsStateWithLifecycle()
    val fontImportFailed by viewModel.fontImportFailed.collectAsStateWithLifecycle()
    val browserSession by viewModel.browserSession.collectAsStateWithLifecycle()
    val browserWindows by viewModel.browserWindows.collectAsStateWithLifecycle()
    val browserDownloads by viewModel.browserDownloads.collectAsStateWithLifecycle()
    val phoneMirror by viewModel.phoneMirror.collectAsStateWithLifecycle()
    val certificateExceptionsClearing by viewModel.certificateExceptionsClearing.collectAsStateWithLifecycle()
    val phoneGesturesAvailable by viewModel.phoneGesturesAvailable.collectAsStateWithLifecycle()

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onOpenPermissions) { Text(stringResource(R.string.permissions_title)) }
                TextButton(onClick = onQuit) { Text(stringResource(R.string.action_quit)) }
            }
            if (phoneMirror.phase != PhoneMirror.Phase.OFF) {
                PhoneMirrorCard(
                    state = phoneMirror,
                    monitorNumber = monitors.firstOrNull { it.id == phoneMirror.screen }?.number ?: 0,
                    controls = viewModel.phoneMirrorControls,
                    gesturesAvailable = phoneGesturesAvailable,
                    onStop = viewModel::stopPhoneMirror,
                )
            }
            SectionCard(stringResource(R.string.monitor_title)) {
                if (monitors.isNotEmpty() || offMonitors.isNotEmpty()) {
                    ScreensSection(
                        state = deskState,
                        monitors = monitors,
                        offMonitors = offMonitors,
                        onMonitorOn = viewModel::setMonitorOn,
                        modes = monitorModes,
                        terminals = terminals.map { it.number },
                        windows = browserWindows,
                        onFocus = viewModel::focusScreen,
                        onShow = viewModel::showOnScreen,
                        onShowBrowser = viewModel::showBrowserOn,
                        onNewTerminal = viewModel::newTerminalOn,
                        onMove = viewModel::moveMonitor,
                        onModeChange = viewModel::setMonitorMode,
                        onIdentify = viewModel::identifyMonitors,
                    )
                }
                // With monitors, each one's row picks what it shows.
                if (monitors.isEmpty()) SourceSection(contentSource, onSelect = viewModel::selectSource)
                DisplayLinkSection(
                    state = displayLink,
                    enabled = displayLinkEnabled,
                    anotherAdapterNeedsPermission = anotherAdapterNeedsPermission,
                    onEnabledChange = viewModel::setDisplayLinkEnabled,
                    onRequestPermission = viewModel::requestDisplayLinkPermission,
                    onRescan = viewModel::rescanDisplayLink,
                )
                FrescoSection(
                    needsPermission = frescoNeedsPermission,
                    onUsb2 = frescoOnUsb2,
                    onRequestPermission = viewModel::requestFrescoPermission,
                )
                SaveBatterySection(
                    saveBattery = settings.saveBattery,
                    frameRateLimit = frameRateLimit,
                    onChange = viewModel::setSaveBattery,
                )
                val frameSize = deskState.focusedScreen?.size ?: displaySize ?: settings.outputSize
                // A private window on a monitor is not shown on the phone too. Without monitors the
                // preview is the browser's only screen, so it shows there.
                val focused = deskState.focusedScreen
                val privateOnMonitor = focused != null && focused.id != DeskLayout.PHONE &&
                    (focused.item as? DeskItem.BrowserWindow)?.let { item -> browserWindows.windows.firstOrNull { it.id == item.id }?.isPrivate } == true
                if (privateOnMonitor) {
                    Text(stringResource(R.string.preview_private), style = MaterialTheme.typography.bodySmall)
                } else {
                    FramePreview(previewSink, frameSize.width, frameSize.height)
                }
            }
            SectionCard(stringResource(R.string.browser_title)) {
                BrowserSection(
                    session = browserSession,
                    windows = browserWindows,
                    onSelectTab = viewModel::selectBrowserTab,
                    onCloseTab = viewModel::closeBrowserTab,
                    onNewTab = viewModel::newBrowserTab,
                    onOpenBrowser = { viewModel.selectSource(ContentSource.BROWSER) },
                    onOpen = viewModel::openInBrowser,
                    onBack = viewModel::browserBack,
                    onReload = viewModel::browserReload,
                    onHome = viewModel::browserHome,
                    onClose = viewModel::closeBrowser,
                )
                if (browserDownloads.isNotEmpty()) DownloadsList(browserDownloads)
                SwitchRow(
                    label = stringResource(R.string.several_videos_switch),
                    hint = stringResource(R.string.several_videos_hint),
                    checked = settings.severalVideos,
                    onChange = viewModel::setSeveralVideos,
                )
                SwitchRow(
                    label = stringResource(R.string.show_link_addresses_switch),
                    hint = stringResource(R.string.show_link_addresses_hint),
                    checked = settings.showLinkAddresses,
                    onChange = viewModel::setShowLinkAddresses,
                )
                CertificateExceptionsRow(certificateExceptionsClearing, onClear = viewModel::clearCertificateExceptions)
            }
            SectionCard(stringResource(R.string.settings_extensions)) {
                ExtensionsSection(viewModel.extensions, onBrowserNeeded = { viewModel.selectSource(ContentSource.BROWSER) })
            }
            SectionCard(stringResource(R.string.terminal_title)) {
                SessionStatus(session)
                TextSizeControl(
                    textSizePx = settings.textSizePx,
                    session = session,
                    onChange = viewModel::changeTextSize,
                )
                TerminalFontControl(
                    choice = settings.terminalFont,
                    fileName = settings.terminalFontFileName,
                    hasFile = viewModel.hasTerminalFontFile,
                    fellBack = terminalFontFellBack,
                    importFailed = fontImportFailed,
                    onChoose = viewModel::setTerminalFont,
                    onChooseFile = onChooseFontFile,
                )
                ConnectionForm(
                    saved = settings,
                    session = session,
                    onConnect = viewModel::connect,
                    onDisconnect = viewModel::disconnect,
                    onForgetHostKey = viewModel::forgetHostKey,
                )
                ClientKeySection(publicKey)
            }
            SectionCard(title = null) {
                CaptureSection(
                    serviceConnected = serviceConnected,
                    inputAvailable = inputAvailable,
                    captureActive = captureActive,
                    onCaptureChange = viewModel::setCaptureRequested,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                )
                TouchpadSection(
                    naturalScroll = settings.naturalScroll,
                    onNaturalScrollChange = viewModel::setNaturalScroll,
                    onOpenTouchpad = onOpenTouchpad,
                )
                PointerSizeSection(settings.pointerSize, onChange = viewModel::setPointerSize)
            }
            SectionCard(title = null) {
                TroubleshootingSection(
                    fullRedraw = settings.fullRedraw,
                    onFullRedrawChange = viewModel::setFullRedraw,
                    fresco = settings.fresco,
                    onFrescoChange = viewModel::setFrescoOptions,
                    viewModel = viewModel,
                )
            }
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
private fun TerminalFontControl(
    choice: TerminalFontChoice,
    fileName: String?,
    hasFile: Boolean,
    fellBack: Boolean,
    importFailed: Boolean,
    onChoose: (TerminalFontChoice) -> Unit,
    onChooseFile: () -> Unit,
) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    var expanded by remember { mutableStateOf(false) }
    val fileLabel = fileName?.let { stringResource(R.string.terminal_font_file, it) }
        ?: stringResource(R.string.terminal_font_file_unnamed)
    val label = when (choice) {
        TerminalFontChoice.BUNDLED -> stringResource(R.string.terminal_font_bundled)
        TerminalFontChoice.FILE -> fileLabel
        TerminalFontChoice.SYSTEM -> stringResource(R.string.terminal_font_system)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.terminal_font_label), modifier = Modifier.weight(1f))
        Box {
            OutlinedButton(onClick = { expanded = true }) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.terminal_font_bundled)) },
                    onClick = {
                        expanded = false
                        onChoose(TerminalFontChoice.BUNDLED)
                    },
                )
                if (hasFile) {
                    DropdownMenuItem(
                        text = { Text(fileLabel) },
                        onClick = {
                            expanded = false
                            onChoose(TerminalFontChoice.FILE)
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.terminal_font_system)) },
                    onClick = {
                        expanded = false
                        onChoose(TerminalFontChoice.SYSTEM)
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.terminal_font_choose)) },
                    onClick = {
                        expanded = false
                        onChooseFile()
                    },
                )
            }
        }
    }
    val error = when {
        importFailed -> stringResource(R.string.terminal_font_not_a_font)
        fellBack && choice == TerminalFontChoice.FILE -> stringResource(R.string.terminal_font_fell_back)
        else -> null
    }
    if (error != null) {
        Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    } else {
        Text(stringResource(R.string.terminal_font_hint), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun TextSizeControl(textSizePx: Int, session: SessionState, onChange: (Int) -> Unit) = Column {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.text_size_label), modifier = Modifier.weight(1f))
        OutlinedButton(
            onClick = { onChange(-1) },
            enabled = textSizePx > ConnectionSettings.TEXT_SIZE_RANGE.first,
        ) { Text("−") }
        Text(
            stringResource(R.string.text_size_value, textSizePx),
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        OutlinedButton(
            onClick = { onChange(1) },
            enabled = textSizePx < ConnectionSettings.TEXT_SIZE_RANGE.last,
        ) { Text("+") }
    }
    if (session is SessionState.Connected && session.columns > 0) {
        Text(
            stringResource(R.string.text_size_grid, session.columns, session.rows),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun SwitchRow(label: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) =
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Switch(checked = checked, onCheckedChange = onChange)
        }
        Text(hint, style = MaterialTheme.typography.bodySmall)
    }

@Composable
private fun SaveBatterySection(saveBattery: Boolean, frameRateLimit: Int, onChange: (Boolean) -> Unit) {
    val chosen = if (saveBattery) FrameRatePolicy.SAVE_BATTERY_FPS else FrameRatePolicy.NORMAL_FPS
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.save_battery_switch), modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Switch(checked = saveBattery, onCheckedChange = onChange)
        }
        Text(stringResource(R.string.save_battery_hint), style = MaterialTheme.typography.bodySmall)
        if (frameRateLimit < chosen) {
            Text(
                stringResource(R.string.thermal_limited, frameRateLimit),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** One area of the screen, grouped on a card under its [title]. */
@Composable
private fun SectionCard(title: String?, content: @Composable () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

/** Each monitor: what it shows, its resolution and place, and which one has the keyboard. */
@Composable
private fun ScreensSection(
    state: DeskState,
    monitors: List<MonitorInfo>,
    offMonitors: List<OffMonitor>,
    onMonitorOn: (key: String, on: Boolean) -> Unit,
    modes: Map<String, DisplayMode>,
    terminals: List<Int>,
    windows: BrowserWindows,
    onFocus: (String) -> Unit,
    onShow: (String, DeskItem?) -> Unit,
    onShowBrowser: (String) -> Unit,
    onNewTerminal: (String) -> Unit,
    onMove: (String, Int) -> Unit,
    onModeChange: (String, DisplayMode?) -> Unit,
    onIdentify: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(if (monitors.size > 1) R.string.screens_hint else R.string.screens_hint_one),
            style = MaterialTheme.typography.bodySmall,
        )
        if (monitors.isNotEmpty()) {
            OutlinedButton(onClick = onIdentify) { Text(stringResource(R.string.action_identify_monitors)) }
        }
        monitors.forEachIndexed { index, monitor ->
            val screen = state.screens.firstOrNull { it.id == monitor.id }
            key(monitor.id) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(
                            selected = monitor.id == state.focused,
                            onClick = { onFocus(monitor.id) },
                            label = { Text(stringResource(R.string.screen_monitor, monitor.number)) },
                        )
                        Spacer(Modifier.weight(1f))
                        if (monitors.size > 1) {
                            // One glyph, turned round for left, so both arrows are the same size.
                            TextButton(onClick = { onMove(monitor.id, -1) }, enabled = index > 0) {
                                Text("→", style = MaterialTheme.typography.titleLarge, modifier = Modifier.rotate(180f))
                            }
                            TextButton(onClick = { onMove(monitor.id, 1) }, enabled = index < monitors.lastIndex) {
                                Text("→", style = MaterialTheme.typography.titleLarge)
                            }
                        }
                        Switch(checked = true, onCheckedChange = { onMonitorOn(monitor.identity.key, it) })
                    }
                    if (monitor.identity.name.isNotEmpty()) {
                        Text(monitor.identity.name, style = MaterialTheme.typography.bodySmall)
                    }
                    LabeledControl(stringResource(R.string.screen_shows)) {
                        ScreenItemPicker(
                            item = screen?.item,
                            terminals = terminals,
                            windows = windows,
                            onPick = { onShow(monitor.id, it) },
                            onBrowser = { onShowBrowser(monitor.id) },
                            onNewTerminal = { onNewTerminal(monitor.id) },
                        )
                    }
                    MonitorModePicker(monitor.modes.all, modes[monitor.identity.key], monitor.mode) { onModeChange(monitor.id, it) }
                }
            }
        }
        offMonitors.forEach { monitor ->
            key(monitor.id) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.screen_monitor_off, monitor.identity.name.ifEmpty { stringResource(R.string.screen_monitor_unnamed) }),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(checked = false, onCheckedChange = { onMonitorOn(monitor.identity.key, it) })
                }
            }
        }
    }
}

/**
 * The phone's screen is asked for or shown on a monitor: says so, how the mouse controls it in
 * this build, and offers Stop.
 */
@Composable
private fun PhoneMirrorCard(
    state: PhoneMirror.State,
    monitorNumber: Int,
    controls: Boolean,
    gesturesAvailable: Boolean,
    onStop: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (state.phase == PhoneMirror.Phase.ASKING) {
                        stringResource(R.string.mirror_asking_phone, monitorNumber)
                    } else {
                        stringResource(R.string.mirror_showing, monitorNumber)
                    },
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = onStop) { Text(stringResource(R.string.mirror_stop)) }
            }
            if (state.phase == PhoneMirror.Phase.MIRRORING) {
                val control = when {
                    !controls -> R.string.mirror_control_own_pointer
                    gesturesAvailable -> R.string.mirror_control_gestures
                    else -> R.string.mirror_control_needs_service
                }
                if (state.linkDeskInFront) {
                    Text(stringResource(R.string.mirror_linkdesk_in_front), style = MaterialTheme.typography.bodyMedium)
                }
                Text(stringResource(control), style = MaterialTheme.typography.bodySmall)
                if (controls) Text(stringResource(R.string.mirror_keyboard), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.mirror_secure), style = MaterialTheme.typography.bodySmall)
                if (!state.contentVisible) {
                    Text(stringResource(R.string.mirror_content_hidden), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** "Clear certificate exceptions": forgets every site accepted despite a certificate warning. */
@Composable
private fun CertificateExceptionsRow(clearing: MainViewModel.Clearing, onClear: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = onClear, enabled = clearing != MainViewModel.Clearing.RUNNING) {
            Text(stringResource(R.string.certificate_exceptions_clear))
        }
        Text(
            stringResource(
                when (clearing) {
                    MainViewModel.Clearing.IDLE -> R.string.certificate_exceptions_hint
                    MainViewModel.Clearing.RUNNING -> R.string.certificate_exceptions_running
                    MainViewModel.Clearing.DONE -> R.string.certificate_exceptions_cleared
                    MainViewModel.Clearing.FAILED -> R.string.certificate_exceptions_failed
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = if (clearing == MainViewModel.Clearing.FAILED) MaterialTheme.colorScheme.error else Color.Unspecified,
        )
    }
}

/** A label and a control, lined up with the others: labels on the left, controls one width. */
@Composable
private fun LabeledControl(label: String, control: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(0.35f))
        Box(Modifier.weight(0.65f)) { control() }
    }
}

@Composable
private fun ScreenItemPicker(
    item: DeskItem?,
    terminals: List<Int>,
    windows: BrowserWindows,
    onPick: (DeskItem?) -> Unit,
    onBrowser: () -> Unit,
    onNewTerminal: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val windowNumber = { id: Int -> windows.windows.indexOfFirst { it.id == id } + 1 }
    // Private windows say so, as the monitor's purple toolbar does.
    @Composable
    fun windowLabel(id: Int): String {
        val private = windows.windows.firstOrNull { it.id == id }?.isPrivate == true
        return stringResource(if (private) R.string.screen_private_window else R.string.screen_browser_window, windowNumber(id))
    }
    Box {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text(
                when (item) {
                    is DeskItem.Terminal -> stringResource(R.string.screen_terminal, item.number)
                    is DeskItem.BrowserWindow -> windowLabel(item.id)
                    DeskItem.PhoneScreen -> stringResource(R.string.screen_phone)
                    null -> stringResource(R.string.screen_nothing)
                },
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            terminals.forEach { number ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.screen_terminal, number)) },
                    onClick = {
                        expanded = false
                        onPick(DeskItem.Terminal(number))
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.screen_new_terminal)) },
                onClick = {
                    expanded = false
                    onNewTerminal()
                },
            )
            if (windows.windows.isEmpty()) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.source_browser)) },
                    onClick = {
                        expanded = false
                        onBrowser()
                    },
                )
            }
            windows.windows.forEach { window ->
                DropdownMenuItem(
                    text = { Text(windowLabel(window.id)) },
                    onClick = {
                        expanded = false
                        onPick(DeskItem.BrowserWindow(window.id))
                    },
                )
            }
            // Asks for permission on the phone first.
            DropdownMenuItem(
                text = { Text(stringResource(R.string.screen_phone)) },
                onClick = {
                    expanded = false
                    onPick(DeskItem.PhoneScreen)
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.screen_nothing)) },
                onClick = {
                    expanded = false
                    onPick(null)
                },
            )
        }
    }
}

@Composable
private fun SourceSection(source: ContentSource?, onSelect: (ContentSource) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.source_title), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = source == ContentSource.TERMINAL,
                onClick = { onSelect(ContentSource.TERMINAL) },
                label = { Text(stringResource(R.string.source_terminal)) },
            )
            FilterChip(
                selected = source == ContentSource.BROWSER,
                onClick = { onSelect(ContentSource.BROWSER) },
                label = { Text(stringResource(R.string.source_browser)) },
            )
        }
    }
}

@Composable
private fun BrowserSection(
    session: BrowserSession?,
    windows: BrowserWindows,
    onSelectTab: (window: Int, tab: Int) -> Unit,
    onCloseTab: (BrowserSession) -> Unit,
    onNewTab: () -> Unit,
    onOpenBrowser: () -> Unit,
    onOpen: (String) -> Unit,
    onBack: () -> Unit,
    onReload: () -> Unit,
    onHome: () -> Unit,
    onClose: () -> Unit,
) {
    val page = session?.page?.collectAsStateWithLifecycle()?.value
    var address by rememberSaveable { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (page == null) {
            Text(stringResource(R.string.browser_not_open), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onOpenBrowser) { Text(stringResource(R.string.action_open_browser)) }
        } else {
            Text(
                when {
                    page.crashed -> stringResource(R.string.browser_crashed)
                    page.loading -> stringResource(R.string.browser_loading, page.url)
                    else -> page.title.ifEmpty { page.url }
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (page.crashed) MaterialTheme.colorScheme.error else Color.Unspecified,
            )
            // Wraps onto a second line on narrow phones rather than squeezing the last button.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onBack, enabled = page.canGoBack) { Text(stringResource(R.string.action_back)) }
                OutlinedButton(onClick = onReload) { Text(stringResource(R.string.action_reload)) }
                OutlinedButton(onClick = onHome) { Text(stringResource(R.string.action_home)) }
                OutlinedButton(onClick = onNewTab) { Text(stringResource(R.string.action_new_tab)) }
                TextButton(onClick = onClose) { Text(stringResource(R.string.action_close_browser)) }
            }
            BrowserTabs(windows, onSelectTab, onCloseTab)
        }
        // A shortcut from the phone; the browser's own address bar on the monitor does the same.
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = address,
                onValueChange = { address = it },
                label = { Text(stringResource(R.string.browser_address)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.weight(1f),
            )
            Button(onClick = { onOpen(address) }, enabled = address.isNotBlank()) {
                Text(stringResource(R.string.action_go))
            }
        }
    }
}

/** Recent downloads, with a way to open finished ones. */
@Composable
private fun DownloadsList(downloads: List<Download>) {
    val context = LocalContext.current
    Column {
        Text(stringResource(R.string.downloads_title), style = MaterialTheme.typography.titleSmall)
        for (download in downloads.take(5)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    when (download.state) {
                        Download.State.RUNNING -> download.percent?.let { "${download.name} · $it%" } ?: "${download.name} · …"
                        Download.State.DONE -> download.name
                        Download.State.FAILED -> stringResource(R.string.download_failed, download.name)
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (download.state == Download.State.FAILED) MaterialTheme.colorScheme.error else Color.Unspecified,
                    modifier = Modifier.weight(1f),
                )
                val uri = download.uri
                if (download.state == Download.State.DONE && uri != null) {
                    TextButton(onClick = {
                        val intent = Intent(Intent.ACTION_VIEW)
                            .setDataAndType(uri, context.contentResolver.getType(uri))
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        runCatching { context.startActivity(intent) }
                    }) { Text(stringResource(R.string.action_open)) }
                }
            }
        }
    }
}

/** Every window's tabs; tapping one shows it on the monitor. */
@Composable
private fun BrowserTabs(windows: BrowserWindows, onSelect: (window: Int, tab: Int) -> Unit, onClose: (BrowserSession) -> Unit) {
    Column {
        windows.windows.forEachIndexed { windowIndex, window ->
            key(window) {
                val tabs by window.tabs.collectAsStateWithLifecycle()
                if (windows.windows.size > 1 || window.isPrivate) {
                    Text(
                        stringResource(
                            when {
                                window.isPrivate && windowIndex == windows.active -> R.string.browser_private_window_shown
                                window.isPrivate -> R.string.browser_private_window
                                windowIndex == windows.active -> R.string.browser_window_shown
                                else -> R.string.browser_window
                            },
                            windowIndex + 1,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                tabs.tabs.forEachIndexed { tabIndex, tab ->
                    key(tab) {
                        val page by tab.page.collectAsStateWithLifecycle()
                        val shown = windowIndex == windows.active && tabIndex == tabs.selected
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().clickable { onSelect(windowIndex, tabIndex) },
                        ) {
                            Text(
                                page.title.ifBlank { BrowserHome.displayed(page.url).ifBlank { stringResource(R.string.browser_new_tab) } },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontWeight = if (shown) FontWeight.Bold else null,
                                color = if (page.crashed) MaterialTheme.colorScheme.error else Color.Unspecified,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { onClose(tab) }) { Text(stringResource(R.string.action_close_tab)) }
                        }
                    }
                }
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
            FormField(stringResource(R.string.field_width), width, { width = it }, idle, Modifier.weight(1f), numeric)
            FormField(stringResource(R.string.field_height), height, { height = it }, idle, Modifier.weight(1f), numeric)
        }
        formError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (idle) {
                Button(onClick = {
                    ConnectionSettings.parse(saved, host, port, username, width, height)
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
    inputAvailable: Boolean,
    captureActive: Boolean,
    onCaptureChange: (Boolean) -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.capture_title), style = MaterialTheme.typography.titleMedium)
        if (!BuildConfig.ACCESSIBILITY_SERVICE) {
            Text(stringResource(R.string.capture_not_in_build), style = MaterialTheme.typography.bodySmall)
        } else {
            if (!serviceConnected) {
                Text(stringResource(R.string.capture_service_off), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = onOpenAccessibilitySettings) {
                    Text(stringResource(R.string.action_open_accessibility_settings))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(if (InputCaptureService.MOUSE_CAPTURE_SUPPORTED) R.string.capture_switch else R.string.capture_switch_keyboard),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = captureActive,
                    onCheckedChange = onCaptureChange,
                    enabled = serviceConnected && inputAvailable,
                )
            }
            Text(stringResource(R.string.capture_hint, CaptureHotkey.LABEL), style = MaterialTheme.typography.bodySmall)
            if (!InputCaptureService.MOUSE_CAPTURE_SUPPORTED) {
                Text(stringResource(R.string.capture_mouse_needs_touchpad), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** The pointer's size on every monitor, applied at once. */
@Composable
private fun PointerSizeSection(size: PointerSize, onChange: (PointerSize) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.pointer_size_title), style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (each in PointerSize.entries) {
                FilterChip(
                    selected = size == each,
                    onClick = { onChange(each) },
                    label = {
                        Text(
                            stringResource(
                                when (each) {
                                    PointerSize.SMALL -> R.string.pointer_size_small
                                    PointerSize.NORMAL -> R.string.pointer_size_normal
                                    PointerSize.LARGE -> R.string.pointer_size_large
                                    PointerSize.EXTRA_LARGE -> R.string.pointer_size_extra_large
                                },
                            ),
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun TouchpadSection(naturalScroll: Boolean, onNaturalScrollChange: (Boolean) -> Unit, onOpenTouchpad: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.touchpad_hint), style = MaterialTheme.typography.bodySmall)
        Button(onClick = onOpenTouchpad) { Text(stringResource(R.string.action_open_touchpad)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.natural_scroll_switch), modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Switch(checked = naturalScroll, onCheckedChange = onNaturalScrollChange)
        }
    }
}

@Composable
private fun DisplayLinkSection(
    state: DisplayLinkState,
    enabled: Boolean,
    anotherAdapterNeedsPermission: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onRequestPermission: () -> Unit,
    onRescan: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.displaylink_title), style = MaterialTheme.typography.titleMedium)
        if (state != DisplayLinkState.NotInBuild) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.displaylink_switch), modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Switch(checked = enabled, onCheckedChange = onEnabledChange)
            }
        }
        val description = when (state) {
            DisplayLinkState.NotInBuild -> stringResource(R.string.displaylink_not_in_build)
            DisplayLinkState.NoAdapter -> stringResource(R.string.displaylink_no_adapter)
            DisplayLinkState.PermissionNeeded -> stringResource(R.string.displaylink_permission_needed)
            DisplayLinkState.WaitingForMonitor -> stringResource(R.string.displaylink_waiting_for_monitor)
            DisplayLinkState.AdapterBusy -> stringResource(R.string.displaylink_adapter_busy)
            DisplayLinkState.Stopped -> stringResource(R.string.displaylink_stopped)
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
            color = if (state is DisplayLinkState.Failed || state == DisplayLinkState.AdapterBusy) {
                MaterialTheme.colorScheme.error
            } else {
                Color.Unspecified
            },
        )
        if (state is DisplayLinkState.Active && state.monitorCount > 1) {
            Text(
                stringResource(R.string.displaylink_more_monitors, state.monitorCount),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (anotherAdapterNeedsPermission && state != DisplayLinkState.PermissionNeeded) {
            Text(stringResource(R.string.displaylink_another_adapter), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = onRequestPermission) {
                Text(stringResource(R.string.action_allow_usb))
            }
        }
        when (state) {
            DisplayLinkState.PermissionNeeded -> OutlinedButton(onClick = onRequestPermission) {
                Text(stringResource(R.string.action_allow_usb))
            }
            DisplayLinkState.NoAdapter, DisplayLinkState.AdapterBusy, is DisplayLinkState.Failed -> OutlinedButton(onClick = onRescan) {
                Text(stringResource(R.string.action_rescan))
            }
            else -> Unit
        }
    }
}

/** Fresco Logic adapters: only shown when one needs permission or sits on a USB 2 port. */
@Composable
private fun FrescoSection(needsPermission: Boolean, onUsb2: Boolean, onRequestPermission: () -> Unit) {
    if (!needsPermission && !onUsb2) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (needsPermission) {
            Text(stringResource(R.string.fresco_permission_needed), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = onRequestPermission) {
                Text(stringResource(R.string.action_allow_usb))
            }
        }
        if (onUsb2) Text(stringResource(R.string.fresco_on_usb2), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun MonitorModePicker(
    modes: List<DisplayMode>,
    requested: DisplayMode?,
    current: DisplayMode,
    onSelect: (DisplayMode?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    // A saved mode the monitor does not support behaves like automatic.
    val selected = requested?.takeIf { it in modes }
    val auto = stringResource(R.string.monitor_mode_auto, describe(current))
    LabeledControl(stringResource(R.string.monitor_mode_label)) {
        Box {
            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                Text(if (selected == null) auto else describe(selected))
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.monitor_mode_auto_item)) },
                    onClick = {
                        expanded = false
                        onSelect(null)
                    },
                )
                for (mode in modes) {
                    DropdownMenuItem(
                        text = { Text(describe(mode)) },
                        onClick = {
                            expanded = false
                            onSelect(mode)
                        },
                    )
                }
            }
        }
    }
}

private fun describe(mode: DisplayMode): String = "${mode.width} × ${mode.height} · ${mode.refreshHz} Hz"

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
private fun TroubleshootingSection(
    fullRedraw: Boolean,
    onFullRedrawChange: (Boolean) -> Unit,
    fresco: Fl2000Options,
    onFrescoChange: (Fl2000Options) -> Unit,
    viewModel: MainViewModel,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.troubleshooting_title), style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.full_redraw_switch), modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Switch(checked = fullRedraw, onCheckedChange = onFullRedrawChange)
        }
        Text(stringResource(R.string.full_redraw_hint), style = MaterialTheme.typography.bodySmall)
        DiagnosticsButton(viewModel)
        ScreenshotButton(viewModel)
        FrescoTest(viewModel)
        FrescoSettings(fresco, onFrescoChange)
    }
}

/** Settings for comparing how a monitor on a Fresco Logic adapter looks with each. */
@Composable
private fun FrescoSettings(options: Fl2000Options, onChange: (Fl2000Options) -> Unit) {
    Text(stringResource(R.string.fresco_settings_title), style = MaterialTheme.typography.titleSmall)
    SyncPolarityControl(options.syncPolarity) { onChange(options.copy(syncPolarity = it)) }
    Text(stringResource(R.string.fresco_sync_polarity_hint), style = MaterialTheme.typography.bodySmall)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.fresco_pace_frames_switch), modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Switch(checked = options.paceFrames, onCheckedChange = { onChange(options.copy(paceFrames = it)) })
    }
    Text(stringResource(R.string.fresco_pace_frames_hint), style = MaterialTheme.typography.bodySmall)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.fresco_exact_clocks_switch), modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Switch(checked = options.exactClocks, onCheckedChange = { onChange(options.copy(exactClocks = it)) })
    }
    Text(stringResource(R.string.fresco_exact_clocks_hint), style = MaterialTheme.typography.bodySmall)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.fresco_read_status_switch), modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Switch(checked = options.readStatus, onCheckedChange = { onChange(options.copy(readStatus = it)) })
    }
    Text(stringResource(R.string.fresco_read_status_hint), style = MaterialTheme.typography.bodySmall)
    Text(stringResource(R.string.fresco_settings_apply), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun SyncPolarityControl(choice: SyncPolarityChoice, onChoose: (SyncPolarityChoice) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.fresco_sync_polarity_label), modifier = Modifier.weight(1f))
        Box {
            OutlinedButton(onClick = { expanded = true }) { Text(syncPolarityLabel(choice)) }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                for (item in SyncPolarityChoice.entries) {
                    DropdownMenuItem(
                        text = { Text(syncPolarityLabel(item)) },
                        onClick = {
                            expanded = false
                            onChoose(item)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun syncPolarityLabel(choice: SyncPolarityChoice): String = stringResource(
    when (choice) {
        SyncPolarityChoice.STANDARD -> R.string.fresco_sync_polarity_standard
        SyncPolarityChoice.CHIP_DEFAULT -> R.string.fresco_sync_polarity_chip_default
        SyncPolarityChoice.OPPOSITE -> R.string.fresco_sync_polarity_opposite
    },
)

@Composable
private fun FrescoTest(viewModel: MainViewModel) {
    val test by viewModel.frescoTest.collectAsStateWithLifecycle()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    TextButton(onClick = viewModel::testFrescoAdapter, enabled = !test.running) {
        Text(stringResource(R.string.action_test_fresco))
    }
    if (test.running) Text(stringResource(R.string.fresco_test_running), style = MaterialTheme.typography.bodySmall)
    if (test.report.isNotEmpty()) {
        SelectionContainer {
            Text(test.report, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
        TextButton(onClick = {
            scope.launch {
                clipboard.setClipEntry(ClipData.newPlainText("Fresco Logic adapter test", test.report).toClipEntry())
            }
        }) { Text(stringResource(R.string.action_copy_report)) }
    }
}

@Composable
private fun ScreenshotButton(viewModel: MainViewModel) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    TextButton(onClick = {
        scope.launch {
            val path = viewModel.saveScreenshot()
            val message = if (path != null) {
                resources.getString(R.string.screenshot_saved, path)
            } else {
                resources.getString(R.string.screenshot_failed)
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }) { Text(stringResource(R.string.action_save_screenshot)) }
}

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
