package dev.rajab.linkdesk.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.rajab.linkdesk.AppContainer
import dev.rajab.linkdesk.diagnostics.DiagnosticsReport
import dev.rajab.linkdesk.display.DisplayMode
import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.displaylink.DisplayLinkState
import dev.rajab.linkdesk.settings.ConnectionSettings
import dev.rajab.linkdesk.session.SessionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(private val container: AppContainer) : ViewModel() {
    val settings: StateFlow<ConnectionSettings> = container.settingsRepository.settings
    val sessionState: StateFlow<SessionState> = container.sessionManager.state
    val captureActive: StateFlow<Boolean> = container.inputCapture.captureActive
    val inputServiceConnected: StateFlow<Boolean> = container.inputCapture.serviceConnected
    val displayLinkState: StateFlow<DisplayLinkState> = container.displayLink.state
    val displaySize: StateFlow<FrameSize?> = container.displayLink.activeSize
    val displayLinkEnabled: StateFlow<Boolean> = container.displayLink.enabled

    private val _publicKey = MutableStateFlow<String?>(null)

    /** The app's public key in authorized_keys format; null until loaded. */
    val publicKey: StateFlow<String?> = _publicKey.asStateFlow()

    init {
        viewModelScope.launch {
            _publicKey.value = withContext(Dispatchers.IO) { container.clientKeyStore.authorizedKeysLine() }
        }
    }

    fun connect(settings: ConnectionSettings) {
        container.settingsRepository.save(settings)
        container.sessionManager.connect(settings)
    }

    fun disconnect() = container.sessionManager.disconnect()

    /** Grows or shrinks the terminal text by [steps] increments, live if connected. */
    fun changeTextSize(steps: Int) {
        val current = settings.value
        val size = (current.textSizePx + steps * ConnectionSettings.TEXT_SIZE_STEP)
            .coerceIn(ConnectionSettings.TEXT_SIZE_RANGE)
        if (size == current.textSizePx) return
        container.settingsRepository.save(current.copy(textSizePx = size))
        container.sessionManager.setTextSize(size)
    }

    fun setCaptureRequested(enabled: Boolean) = container.inputCapture.setCaptureRequested(enabled)

    fun forgetHostKey(host: String, port: Int) = container.knownHosts.forget(host, port)

    fun requestDisplayLinkPermission() = container.displayLink.requestPermission()

    fun rescanDisplayLink() = container.displayLink.rescan()

    fun setDisplayLinkEnabled(enabled: Boolean) = container.displayLink.setEnabled(enabled)

    fun setFullRedraw(enabled: Boolean) = container.settingsRepository.save(settings.value.copy(fullRedraw = enabled))

    /** Saves the monitor's mode (null: automatic), which switches the monitor if it is on. */
    fun setMonitorMode(mode: DisplayMode?) = container.settingsRepository.save(settings.value.copy(monitorMode = mode))

    suspend fun diagnostics(): String = withContext(Dispatchers.IO) {
        DiagnosticsReport.build(
            "session=${sessionState.value}\ncapture=${captureActive.value}\n" +
                "service=${inputServiceConnected.value}\npreview=${container.previewSink.stats.value}\n" +
                "terminal=${container.sessionManager.debugSummary()}\n" +
                "outputs=${container.frameSinks.timingSummary()}\n" +
                "displaylink=${displayLinkState.value}\n" +
                "input log:\n${container.inputLog.dump()}",
        )
    }
}
