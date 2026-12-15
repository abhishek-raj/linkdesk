package dev.rajab.linkdesk.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.rajab.linkdesk.AppContainer
import dev.rajab.linkdesk.browser.BrowserSession
import dev.rajab.linkdesk.browser.BrowserWindows
import dev.rajab.linkdesk.browser.Download
import dev.rajab.linkdesk.diagnostics.DiagnosticsReport
import dev.rajab.linkdesk.display.ContentSource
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant

class MainViewModel(private val container: AppContainer) : ViewModel() {
    val settings: StateFlow<ConnectionSettings> = container.settingsRepository.settings
    val sessionState: StateFlow<SessionState> = container.sessionManager.state
    val captureActive: StateFlow<Boolean> = container.inputCapture.captureActive
    val inputServiceConnected: StateFlow<Boolean> = container.inputCapture.serviceConnected
    val inputAvailable: StateFlow<Boolean> = container.inputCapture.inputAvailable
    val contentSource: StateFlow<ContentSource> = container.sourceSwitch.active
    val browserSession: StateFlow<BrowserSession?> = container.browser.selectedTab
    val browserWindows: StateFlow<BrowserWindows> = container.browser.windowsState
    val displayLinkState: StateFlow<DisplayLinkState> = container.displayLink.state
    val displaySize: StateFlow<FrameSize?> = container.displayLink.activeSize
    val displayLinkEnabled: StateFlow<Boolean> = container.displayLink.enabled
    val adapterNeedsPermission: StateFlow<Boolean> = container.displayLink.adapterNeedsPermission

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

    /** Shows [source] on the monitor; choosing the browser opens it if it is not running. */
    fun selectSource(source: ContentSource) {
        if (source == ContentSource.BROWSER) container.browser.start()
        container.sourceSwitch.select(source)
    }

    fun browserHome() = container.browser.selectedTab.value?.goHome()

    /** Opens a URL, host or search in the browser and shows the browser on the monitor. */
    fun openInBrowser(text: String) {
        container.browser.open(text)
        container.sourceSwitch.select(ContentSource.BROWSER)
    }

    fun browserBack() = container.browser.selectedTab.value?.goBack()

    fun browserReload() = container.browser.selectedTab.value?.reload()

    /** Shows [window]'s tab [index] on the monitor. */
    fun selectBrowserTab(window: Int, index: Int) {
        container.browser.selectWindow(window)
        container.browser.windowsState.value.windows.getOrNull(window)?.selectTab(index)
    }

    fun closeBrowserTab(tab: BrowserSession) =
        container.browser.windowsState.value.windows.firstOrNull { tab in it.tabs.value.tabs }?.closeTab(tab)

    fun newBrowserTab() = container.browser.windowsState.value.activeWindow?.newTab()

    /** This session's browser downloads, newest first. */
    val browserDownloads: StateFlow<List<Download>> = container.browser.downloads.downloads

    fun closeBrowser() {
        container.browser.close()
        container.sourceSwitch.select(ContentSource.TERMINAL)
    }

    fun setFullRedraw(enabled: Boolean) = container.settingsRepository.save(settings.value.copy(fullRedraw = enabled))

    fun setSaveBattery(enabled: Boolean) = container.settingsRepository.save(settings.value.copy(saveBattery = enabled))

    fun setNaturalScroll(enabled: Boolean) = container.settingsRepository.save(settings.value.copy(naturalScroll = enabled))

    /** The browser's frame-rate limit now, lowered from the user's choice while the phone is hot. */
    val frameRateLimit: StateFlow<Int> = container.frameRateLimit

    /** Stops the browser, terminal, monitor output and capture until LinkDesk is opened again. */
    fun quit() = container.quit()

    /** Saves the monitor's mode (null: automatic), which switches the monitor if it is on. */
    fun setMonitorMode(mode: DisplayMode?) = container.settingsRepository.save(settings.value.copy(monitorMode = mode))

    /** Saves what the monitor shows to Downloads/LinkDesk; returns the path, or null. */
    suspend fun saveScreenshot(): String? {
        val saved = CompletableDeferred<String?>()
        val onSaved: (String?) -> Unit = { saved.complete(it) }
        container.captureScreen(onSaved)
        try {
            // Only waiting for a frame is limited; saving a large PNG may take longer.
            val frameTaken = withTimeoutOrNull(FRAME_TIMEOUT_MS) { saved.await() } != null || saved.isCompleted
            if (!frameTaken && container.cancelScreenCapture(onSaved)) return null
            return saved.await()
        } catch (e: CancellationException) {
            container.cancelScreenCapture(onSaved)
            throw e
        }
    }

    suspend fun diagnostics(): String = withContext(Dispatchers.IO) {
        DiagnosticsReport.build(
            "app updated=${Instant.ofEpochMilli(container.installedAt)}\n" +
                "session=${sessionState.value}\ncapture=${captureActive.value}\n" +
                "service=${inputServiceConnected.value}\npreview=${container.previewSink.stats.value}\n" +
                "terminal=${container.sessionManager.debugSummary()}\n" +
                "outputs=${container.frameSinks.timingSummary()}\n" +
                "source=${contentSource.value} ${container.browser.debugSummary()}\n" +
                "displaylink=${displayLinkState.value}\n" +
                "displaylink adapter: ${container.displayLink.adapterSummary()}\n" +
                "displaylink frames: ${container.displayLink.frameSummary()}\n" +
                "processes=${container.processSummary()}\n" +
                "cpu=${container.cpuSummary()}\n" +
                "thermal=${container.thermalSummary()}\n" +
                "input log:\n${container.inputLog.dump()}",
        )
    }

    private companion object {
        const val FRAME_TIMEOUT_MS = 3_000L
    }
}
