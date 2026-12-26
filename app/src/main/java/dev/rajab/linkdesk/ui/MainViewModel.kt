package dev.rajab.linkdesk.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.rajab.linkdesk.AppContainer
import dev.rajab.linkdesk.browser.BrowserDownloads
import dev.rajab.linkdesk.browser.BrowserSession
import dev.rajab.linkdesk.browser.BrowserWindows
import dev.rajab.linkdesk.browser.Download
import dev.rajab.linkdesk.browser.Extensions
import dev.rajab.linkdesk.mirror.PhoneMirror
import dev.rajab.linkdesk.display.PointerSize
import dev.rajab.linkdesk.desk.DeskItem
import dev.rajab.linkdesk.desk.DeskState
import dev.rajab.linkdesk.diagnostics.DiagnosticsReport
import dev.rajab.linkdesk.display.ContentSource
import dev.rajab.linkdesk.display.DisplayMode
import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.displaylink.DisplayLinkState
import dev.rajab.linkdesk.displaylink.MonitorInfo
import dev.rajab.linkdesk.displaylink.OffMonitor
import dev.rajab.linkdesk.fl2000.Fl2000Options
import dev.rajab.linkdesk.fl2000.Fl2000Test
import dev.rajab.linkdesk.settings.ConnectionSettings
import dev.rajab.linkdesk.session.SessionState
import dev.rajab.linkdesk.session.TerminalEntry
import dev.rajab.linkdesk.terminal.TerminalFontChoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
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
    val contentSource: StateFlow<ContentSource?> = container.desk.focusedSource
    val deskState: StateFlow<DeskState> = container.desk.state
    val terminals: StateFlow<List<TerminalEntry>> = container.terminals.list
    val monitors: StateFlow<List<MonitorInfo>> = container.monitors.monitors
    val offMonitors: StateFlow<List<OffMonitor>> = container.monitors.offMonitors

    /** Whether a connected Fresco Logic adapter still needs the user's permission. */
    val frescoNeedsPermission: StateFlow<Boolean> = container.fl2000.needsPermission

    /** Whether a Fresco Logic adapter is connected through USB 2, which only fits 640x480. */
    val frescoOnUsb2: StateFlow<Boolean> = container.fl2000.onUsb2

    fun requestFrescoPermission() = container.fl2000.requestPermission()

    /** Switches the monitor with key [key] on or off; off monitors get no frames. */
    fun setMonitorOn(key: String, on: Boolean) = container.setMonitorOn(key, on)

    /** Resolutions chosen per monitor, by monitor key. */
    val monitorModes: StateFlow<Map<String, DisplayMode>> = container.monitorSettings.settings
        .map { it.modes }
        .stateIn(viewModelScope, SharingStarted.Eagerly, container.monitorSettings.settings.value.modes)
    val browserSession: StateFlow<BrowserSession?> = container.browser.selectedTab
    val browserWindows: StateFlow<BrowserWindows> = container.browser.windowsState

    /** The phone's own screen on a monitor: whether it is asked for or shown, and where. */
    val phoneMirror: StateFlow<PhoneMirror.State> = container.phoneMirror.state

    /** Whether the mouse on the phone's screen becomes touches (the input capture service runs). */
    val phoneGesturesAvailable: StateFlow<Boolean> = container.phoneGestures.available

    /** Whether this build turns the mouse into touches at all (it has the input capture service). */
    val phoneMirrorControls: Boolean get() = container.phoneMirror.controlsPhone

    fun stopPhoneMirror() = container.phoneMirror.stop()

    enum class Clearing { IDLE, RUNNING, DONE, FAILED }

    private val _certificateExceptionsClearing = MutableStateFlow(Clearing.IDLE)

    /** How the last "Clear certificate exceptions" went. */
    val certificateExceptionsClearing: StateFlow<Clearing> = _certificateExceptionsClearing.asStateFlow()

    fun clearCertificateExceptions() {
        if (_certificateExceptionsClearing.value == Clearing.RUNNING) return
        _certificateExceptionsClearing.value = Clearing.RUNNING
        container.browser.clearCertificateExceptions { ok ->
            _certificateExceptionsClearing.value = if (ok) Clearing.DONE else Clearing.FAILED
        }
    }

    /** The browser's extensions, uBlock Origin among them. */
    val extensions: Extensions get() = container.browser.extensions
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
        container.terminals.setTextSize(size)
    }

    /** Whether the chosen font file could not be read, so terminals use the bundled font. */
    val terminalFontFellBack: StateFlow<Boolean> = container.terminalFontFellBack

    private val _fontImportFailed = MutableStateFlow(false)

    /** Whether the last picked file was not a font Android can read. */
    val fontImportFailed: StateFlow<Boolean> = _fontImportFailed.asStateFlow()

    /** Whether a font file has been picked, so it can be chosen again. */
    val hasTerminalFontFile: Boolean get() = container.terminalFonts.hasUserFont

    fun setTerminalFont(choice: TerminalFontChoice) {
        _fontImportFailed.value = false
        container.settingsRepository.save(settings.value.copy(terminalFont = choice))
    }

    /** Uses the font file at [uri], named [name], for terminals, if it is a font. */
    fun importTerminalFont(uri: Uri, name: String?) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { container.terminalFonts.import(uri) }
            _fontImportFailed.value = !ok
            if (!ok) return@launch
            container.settingsRepository.save(
                settings.value.copy(terminalFont = TerminalFontChoice.FILE, terminalFontFileName = name),
            )
            // Already on a font file: the new one replaces it.
            container.reloadTerminalFont()
        }
    }

    fun setCaptureRequested(enabled: Boolean) = container.inputCapture.setCaptureRequested(enabled)

    fun forgetHostKey(host: String, port: Int) = container.knownHosts.forget(host, port)

    fun requestDisplayLinkPermission() = container.displayLink.requestPermission()

    fun rescanDisplayLink() = container.displayLink.rescan()

    fun setDisplayLinkEnabled(enabled: Boolean) = container.displayLink.setEnabled(enabled)

    /** Shows [source] on the focused screen; choosing the browser opens it if it is not running. */
    fun selectSource(source: ContentSource) = container.desk.showOnFocused(source)

    /** Moves the keyboard and the phone's preview to [screen]. */
    fun focusScreen(screen: String) = container.desk.focus(screen)

    /** Shows the browser on [screen], starting it if needed; [screen] gets the keyboard. */
    fun showBrowserOn(screen: String) {
        container.desk.focus(screen)
        container.desk.showOnFocused(ContentSource.BROWSER)
    }

    /** Opens a terminal on [screen] (see Desk.openTerminalOnFocused); [screen] gets the keyboard. */
    fun newTerminalOn(screen: String) {
        container.desk.focus(screen)
        container.desk.openTerminalOnFocused()
    }

    /** Shows [item] on [screen], or nothing if null. */
    fun showOnScreen(screen: String, item: DeskItem?) = container.desk.show(screen, item)

    fun browserHome() = container.browser.selectedTab.value?.goHome()

    /** Opens a URL, host or search in the browser, shown on the focused screen. */
    fun openInBrowser(text: String) {
        container.desk.showOnFocused(ContentSource.BROWSER)
        container.desk.focusedWindow?.open(text)
    }

    fun browserBack() = container.browser.selectedTab.value?.goBack()

    fun browserReload() = container.browser.selectedTab.value?.reload()

    /** Shows [window]'s tab [index] on the focused screen. */
    fun selectBrowserTab(window: Int, index: Int) {
        container.browser.selectWindow(window)
        container.browser.windowsState.value.windows.getOrNull(window)?.selectTab(index)
    }

    fun closeBrowserTab(tab: BrowserSession) =
        container.browser.windowsState.value.windows.firstOrNull { tab in it.tabs.value.tabs }?.closeTab(tab)

    fun newBrowserTab() {
        container.desk.showOnFocused(ContentSource.BROWSER)
        container.desk.focusedWindow?.newTab()
    }

    /** This session's browser downloads, newest first. */
    val browserDownloads: StateFlow<List<Download>> = container.browser.downloads.downloads
        .map { BrowserDownloads.visibleTo(it, private = false) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun closeBrowser() {
        // The terminal first, so the focused screen never shows nothing meanwhile.
        container.desk.showOnFocused(ContentSource.TERMINAL)
        container.browser.close()
    }

    fun setFullRedraw(enabled: Boolean) = container.settingsRepository.save(settings.value.copy(fullRedraw = enabled))

    fun setSaveBattery(enabled: Boolean) = container.settingsRepository.save(settings.value.copy(saveBattery = enabled))

    fun setSeveralVideos(enabled: Boolean) = container.settingsRepository.save(settings.value.copy(severalVideos = enabled))

    fun setShowLinkAddresses(enabled: Boolean) = container.settingsRepository.save(settings.value.copy(showLinkAddresses = enabled))

    fun setPointerSize(size: PointerSize) = container.settingsRepository.save(settings.value.copy(pointerSize = size))

    fun setNaturalScroll(enabled: Boolean) = container.settingsRepository.save(settings.value.copy(naturalScroll = enabled))

    /** Saves the Fresco Logic troubleshooting settings; monitors on such adapters start again with them. */
    fun setFrescoOptions(options: Fl2000Options) = container.settingsRepository.save(settings.value.copy(fresco = options))

    /** The browser's frame-rate limit now, lowered from the user's choice while the phone is hot. */
    val frameRateLimit: StateFlow<Int> = container.frameRateLimit

    /** Stops the browser, terminal, monitor output and capture until LinkDesk is opened again. */
    fun quit() = container.quit()

    /** Saves the monitor's mode (null: automatic), which switches the monitor if it is on. */
    fun setMonitorMode(id: String, mode: DisplayMode?) = container.setMonitorMode(id, mode)

    /** Moves monitor [id] one place left ([offset] -1) or right (+1). */
    fun moveMonitor(id: String, offset: Int) = container.moveMonitor(id, offset)

    /** Shows every monitor's number and name for a few seconds. */
    fun identifyMonitors() = container.monitors.identify()

    /** The Fresco Logic adapter test's progress and report. */
    val frescoTest: StateFlow<Fl2000Test.State> = container.fl2000Test.state

    /** Runs the Fresco Logic adapter test in the background, unless it is running. */
    fun testFrescoAdapter() = container.fl2000Test.start()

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
                "${container.terminals.debugSummary()}\n" +
                "outputs=${container.outputTimingSummary()}\n" +
                "source=${contentSource.value} desk=${deskState.value}\n${container.browser.debugSummary()}\n" +
                "${container.phoneMirror.debugSummary()}\n" +
                "displaylink=${displayLinkState.value}\n" +
                "displaylink adapter: ${container.displayLink.adapterSummary()}\n" +
                "displaylink frames: ${container.displayLink.frameSummary()}\n" +
                "fresco logic: ${container.fl2000.summary()}\n" +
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
