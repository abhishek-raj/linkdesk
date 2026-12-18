package dev.rajab.linkdesk

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.rajab.linkdesk.browser.BrowserController
import dev.rajab.linkdesk.desk.Desk
import dev.rajab.linkdesk.desk.DeskItem
import dev.rajab.linkdesk.desk.SavedDeskItems
import dev.rajab.linkdesk.display.DisplayMode
import dev.rajab.linkdesk.diagnostics.CpuMeter
import dev.rajab.linkdesk.diagnostics.EventLog
import dev.rajab.linkdesk.display.CompositeFrameSink
import dev.rajab.linkdesk.display.FrameRatePolicy
import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.display.Monitors
import dev.rajab.linkdesk.display.ContentSource
import dev.rajab.linkdesk.display.ScreenshotSink
import dev.rajab.linkdesk.display.SurfacePreviewSink
import dev.rajab.linkdesk.displaylink.DisplayLinkOutput
import dev.rajab.linkdesk.displaylink.MonitorInfo
import dev.rajab.linkdesk.fl2000.Fl2000Output
import dev.rajab.linkdesk.fl2000.Fl2000Test
import dev.rajab.linkdesk.input.InputCaptureController
import dev.rajab.linkdesk.input.InputRouter
import dev.rajab.linkdesk.mirror.PhoneGestures
import dev.rajab.linkdesk.mirror.PhoneMirror
import dev.rajab.linkdesk.mirror.ResumedActivities
import dev.rajab.linkdesk.session.SessionManager
import dev.rajab.linkdesk.session.SessionState
import dev.rajab.linkdesk.session.TerminalEntry
import dev.rajab.linkdesk.session.Terminals
import dev.rajab.linkdesk.settings.MonitorSettings
import dev.rajab.linkdesk.settings.MonitorSettingsStore
import dev.rajab.linkdesk.settings.SettingsRepository
import dev.rajab.linkdesk.ssh.ClientKeyStore
import dev.rajab.linkdesk.ssh.KnownHosts
import dev.rajab.linkdesk.ssh.PreferencesHostKeyStorage
import dev.rajab.linkdesk.ssh.SshConnector
import dev.rajab.linkdesk.terminal.TerminalFonts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Application-wide objects, created once and shared by the UI and the input service. */
class AppContainer(context: Context) {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settingsRepository = SettingsRepository(context.getSharedPreferences("settings", Context.MODE_PRIVATE))

    // noBackupFilesDir: the private key must never leave the device through backups.
    val clientKeyStore = ClientKeyStore(File(context.noBackupFilesDir, "ssh"))

    val knownHosts = KnownHosts(
        PreferencesHostKeyStorage(context.getSharedPreferences("known_hosts", Context.MODE_PRIVATE)),
    )

    val previewSink = SurfacePreviewSink()

    val displayLink = DisplayLinkOutput(context)

    /** Fresco Logic (FL2000) adapters, used as monitors like DisplayLink ones. */
    val fl2000 = Fl2000Output(context)

    /** Every monitor, DisplayLink or Fresco Logic, numbered and arranged together. */
    val monitors = Monitors(listOf(displayLink, fl2000), appScope)

    /** The Fresco Logic (FL2000) adapter test in Troubleshooting; it borrows the adapters meanwhile. */
    val fl2000Test = Fl2000Test(context, takeOver = fl2000::releaseForTest, giveBack = fl2000::resumeAfterTest)

    /** Each monitor's resolution, and each setup's order and content. */
    val monitorSettings = MonitorSettingsStore(context.getSharedPreferences("monitors", Context.MODE_PRIVATE))

    private val screenshotSink = ScreenshotSink(context)

    /** The focused screen's frames, for the phone: its preview and screenshots. */
    private val phoneSinks = CompositeFrameSink(listOf("preview" to previewSink, "screenshot" to screenshotSink))

    val terminalFonts = TerminalFonts(context)

    private val _terminalFontFellBack = MutableStateFlow(false)

    /** Whether the chosen font file could not be read, so terminals use the bundled font. */
    val terminalFontFellBack: StateFlow<Boolean> = _terminalFontFellBack.asStateFlow()

    // The first font is loaded at once (a few milliseconds), so no terminal starts in another.
    val terminals = Terminals(
        SshConnector(clientKeyStore, knownHosts),
        terminalFonts.load(settingsRepository.settings.value.terminalFont).also { _terminalFontFellBack.value = it.fellBack }.typeface,
        appScope,
    )

    /** Terminal 1's session, which the phone connects and disconnects. */
    val sessionManager: SessionManager = terminals.main.session

    val browser = BrowserController(context)

    /** Touch gestures on the phone, through the input capture service while it runs. */
    val phoneGestures = PhoneGestures()

    /** Whether one of LinkDesk's own screens is in front on the phone. */
    val resumedActivities = ResumedActivities()

    /** The phone's own screen on a monitor. */
    val phoneMirror = PhoneMirror(context, phoneGestures, controlsPhone = BuildConfig.ACCESSIBILITY_SERVICE)

    /** What each monitor (or the phone's preview) shows, and which one has the keyboard. */
    val desk = Desk(monitors, phoneSinks, terminals, browser, phoneMirror, ::openTerminal)

    val inputRouter = InputRouter(desk)

    /**
     * Keyboard and mouse can be captured while there is something to control: on the only screen,
     * or, with several monitors, on any of them, since the desk's shortcuts move the keyboard there.
     */
    val inputCapture = InputCaptureController(
        combine(desk.state, terminals.states) { state, sessions ->
            val usable = { item: DeskItem? ->
                when (item) {
                    // A terminal still connecting counts: capture must not end while it connects.
                    is DeskItem.Terminal -> sessions[item.number].let { it is SessionState.Connected || it is SessionState.Connecting }
                    is DeskItem.BrowserWindow -> true
                    DeskItem.PhoneScreen -> true
                    null -> false
                }
            }
            if (state.screens.size > 1) state.screens.any { usable(it.item) } else usable(state.focusedScreen?.item)
        }.stateIn(appScope, SharingStarted.Eagerly, false),
        appScope,
    )

    /** Recent key events and routing changes seen by the input capture service. */
    val inputLog = EventLog()

    private val powerManager = context.getSystemService(PowerManager::class.java)
    private val _thermalStatus = MutableStateFlow(powerManager.currentThermalStatus)

    /** Android's thermal status (PowerManager.THERMAL_STATUS_*), updated by Android as it changes. */
    val thermalStatus: StateFlow<Int> = _thermalStatus.asStateFlow()

    /** The browser's frame-rate limit now: the user's choice, lowered while the phone is hot. */
    val frameRateLimit: StateFlow<Int> =
        combine(settingsRepository.settings, thermalStatus) { settings, thermal ->
            FrameRatePolicy.maxFps(settings.saveBattery, thermal)
        }.stateIn(appScope, SharingStarted.Eagerly, FrameRatePolicy.NORMAL_FPS)

    // Set by quit(); the next time LinkDesk is opened, monitor output is turned back on.
    private var quit = false

    init {
        previewSink.onFrameWanted = desk::redrawFocused
        monitors.onFrameWanted = desk::redraw
        appScope.launch { monitors.monitors.collect(::onMonitorsChanged) }
        desk.onMonitorsShowing = ::saveMonitorsShowing
        appScope.launch {
            monitorSettings.settings.map { it.modes }.distinctUntilChanged().collect(monitors::setRequestedModes)
        }
        appScope.launch {
            monitorSettings.settings.map { it.off }.distinctUntilChanged().collect(monitors::setOffMonitors)
        }
        appScope.launch {
            settingsRepository.settings.map { it.outputSize }.distinctUntilChanged().collect(desk::setPhoneSize)
        }
        appScope.launch { previewSink.visible.collect(desk::setPreviewVisible) }
        appScope.launch { browser.windowsState.collect { desk.onBrowserWindowsChanged(it.windows) } }
        appScope.launch { terminals.list.collect(desk::onTerminalsChanged) }
        appScope.launch { terminals.states.collect(desk::onTerminalStates) }
        appScope.launch {
            settingsRepository.settings.map { it.terminalFont }.distinctUntilChanged().drop(1).collect { reloadTerminalFont() }
        }
        appScope.launch {
            // Pages are told the first monitor's size, or the phone's while there is none.
            combine(monitors.monitors, settingsRepository.settings) { list, settings ->
                list.firstOrNull()?.mode?.let { FrameSize(it.width, it.height) } ?: settings.outputSize
            }.distinctUntilChanged().collect(browser::setDefaultSize)
        }
        appScope.launch {
            settingsRepository.settings.map { it.severalVideos }.distinctUntilChanged().collect(browser::setSeveralVideos)
        }
        appScope.launch {
            settingsRepository.settings.map { it.showLinkAddresses }.distinctUntilChanged().collect(browser::setShowLinkAddresses)
        }
        appScope.launch {
            // Every monitor's pointer, browser windows and terminals alike, at once.
            settingsRepository.settings.map { it.pointerSize.heightPx }.distinctUntilChanged().collect { heightPx ->
                browser.setPointerHeight(heightPx)
                terminals.setPointerHeight(heightPx)
                phoneMirror.screen.setCursorHeight(heightPx)
            }
        }
        appScope.launch {
            settingsRepository.settings.map { it.fresco }.distinctUntilChanged().collect(fl2000::setOptions)
        }
        appScope.launch {
            settingsRepository.settings
                .map { it.fullRedraw }
                .distinctUntilChanged()
                .collect(terminals::setFullRedraw)
        }
        appScope.launch {
            // Starting a terminal session or a page is a moment to look for a monitor again.
            combine(sessionManager.state, browser.selectedTab) { session, page ->
                session is SessionState.Connected || page != null
            }.distinctUntilChanged().collect { showingContent -> if (showingContent) displayLink.recheck() }
        }
        appScope.launch {
            combine(frameRateLimit, settingsRepository.settings) { limit, settings ->
                limit to FrameRatePolicy.maxFps(settings.saveBattery, PowerManager.THERMAL_STATUS_NONE)
            }.distinctUntilChanged().collect { (limit, chosen) -> browser.setFrameRateLimits(limit, chosen) }
        }
        appScope.launch {
            // The phone's screen at most as often as the browser: heat matters as much.
            frameRateLimit.collect { phoneMirror.frameRateLimit = it }
        }
        appScope.launch { resumedActivities.inFront.collect(phoneMirror::setLinkDeskInFront) }
        powerManager.addThermalStatusListener { status -> _thermalStatus.value = status }
        displayLink.start()
        fl2000.start()
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) = displayLink.setForeground(true)

                override fun onStop(owner: LifecycleOwner) = displayLink.setForeground(false)
            },
        )
    }

    private val activityManager = context.getSystemService(ActivityManager::class.java)

    private val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)

    /** When this build was installed, to tell which build a diagnostics report comes from. */
    val installedAt: Long get() = packageInfo.lastUpdateTime

    /**
     * Stops everything LinkDesk does until it is opened again: the browser, the terminal session,
     * monitor output and keyboard and mouse capture. The accessibility service stays enabled but idle.
     */
    fun quit() {
        quit = true
        inputCapture.setCaptureRequested(false)
        desk.showOnFocused(ContentSource.TERMINAL)
        phoneMirror.stop()
        browser.close()
        terminals.closeAll()
        displayLink.setEnabled(false)
        fl2000.setEnabled(false)
    }

    /** Undoes [quit] when LinkDesk is opened again. */
    fun onOpened() {
        if (!quit) return
        quit = false
        displayLink.setEnabled(true)
        fl2000.setEnabled(true)
    }

    // The monitors of the setup in use, by key.
    private var setupMonitors: List<String> = emptyList()

    private fun onMonitorsChanged(monitors: List<MonitorInfo>) {
        migrateMonitorMode(monitors)
        val keys = monitors.map { it.identity.key }
        val setup = monitorSettings.settings.value.setup(keys)
        setupMonitors = keys
        // The setup's order, else port order; applying it reports the monitors again.
        val portOrder = monitors.sortedWith(this.monitors.portOrder).map { it.identity.key }
        val order = MonitorSettings.arrange(portOrder, setup.order)
        if (order != keys) this.monitors.setOrder(order)
        desk.setMonitors(monitors, saved = monitors.mapNotNull { m -> setup.items[m.identity.key]?.let { m.id to it } }.toMap())
    }

    // Earlier versions kept one resolution for "the monitor"; it goes to the first monitor that
    // supports it.
    private fun migrateMonitorMode(monitors: List<MonitorInfo>) {
        val legacy = settingsRepository.legacyMonitorMode ?: return
        val monitor = monitors.firstOrNull { legacy in it.modes.all } ?: return
        monitorSettings.update { it.copy(modes = it.modes + (monitor.identity.key to legacy)) }
        settingsRepository.clearLegacyMonitorMode()
    }

    // What each monitor shows is saved for the setup in use.
    private fun saveMonitorsShowing(showing: Map<String, DeskItem?>) {
        // Quitting closes everything; that is not what the monitors should show next time.
        if (quit) return
        val monitors = this.monitors.monitors.value
        if (monitors.map { it.identity.key }.toSet() != setupMonitors.toSet()) return
        // Saved windows are counted without the private ones, which are never saved.
        val (privateWindows, windows) = browser.windowsState.value.windows.partition { it.isPrivate }
        val windowIds = windows.map { it.id }
        val privateIds = privateWindows.map { it.id }.toSet()
        val items = monitors.mapNotNull { monitor ->
            SavedDeskItems.encode(showing[monitor.id], windowIds, privateIds)?.let { monitor.identity.key to it }
        }.toMap()
        monitorSettings.update { settings ->
            settings.withSetup(setupMonitors) { it.copy(items = it.items + items) }
        }
    }

    /** Moves the monitor [id] one place left ([offset] -1) or right (+1), for this setup. */
    fun moveMonitor(id: String, offset: Int) {
        val shown = monitors.monitors.value
        val key = shown.firstOrNull { it.id == id }?.identity?.key ?: return
        val order = MonitorSettings.move(shown.map { it.identity.key }, key, offset)
        monitorSettings.update { settings -> settings.withSetup(order) { it.copy(order = order) } }
        monitors.setOrder(order)
    }

    /** Switches the monitor with key [key] on or off, wherever it is plugged in. */
    fun setMonitorOn(key: String, on: Boolean) {
        monitorSettings.update { settings -> settings.copy(off = if (on) settings.off - key else settings.off + key) }
    }

    /** Uses [mode] (null: automatic) on the monitor [id] from now on, wherever it is plugged in. */
    fun setMonitorMode(id: String, mode: DisplayMode?) {
        val key = monitors.monitors.value.firstOrNull { it.id == id }?.identity?.key ?: return
        monitorSettings.update { settings ->
            settings.copy(modes = if (mode == null) settings.modes - key else settings.modes + (key to mode))
        }
    }

    // Loads happen one at a time, in order, so the last choice wins.
    private val fontLoads = Mutex()

    /** Loads the chosen terminal font again, e.g. after a new font file was picked, and applies it. */
    fun reloadTerminalFont() {
        appScope.launch {
            fontLoads.withLock {
                val choice = settingsRepository.settings.value.terminalFont
                val loaded = withContext(Dispatchers.IO) { terminalFonts.load(choice) }
                _terminalFontFellBack.value = loaded.fellBack
                terminals.setTypeface(loaded.typeface)
            }
        }
    }

    /**
     * For Ctrl+Alt+T: connects terminal 1 if it is not connected or connecting, and otherwise
     * opens another terminal, with the saved connection settings.
     */
    private fun openTerminal(): TerminalEntry {
        val settings = settingsRepository.settings.value
        val main = terminals.main
        return when (main.session.state.value) {
            is SessionState.Connecting, is SessionState.Connected -> terminals.open(settings)
            else -> main.also { it.session.connect(settings) }
        }
    }

    /** How long the outputs take per frame: the phone's, and each screen's. */
    fun outputTimingSummary(): String = "${phoneSinks.timingSummary()} | ${desk.timingSummary()}"

    /** Saves what the focused screen currently shows; see [ScreenshotSink]. */
    fun captureScreen(onSaved: (String?) -> Unit) {
        screenshotSink.captureNext(onSaved)
        desk.redrawFocused()
    }

    fun cancelScreenCapture(onSaved: (String?) -> Unit): Boolean = screenshotSink.cancel(onSaved)

    private val cpuMeter = CpuMeter { activityManager.runningAppProcesses.orEmpty().map { it.pid } }

    /** CPU used by LinkDesk's processes since the previous report. */
    fun cpuSummary(): String = cpuMeter.summary()

    /** Android's thermal status and how close the phone is to throttling (1.0 = throttling). */
    fun thermalSummary(): String {
        val status = when (thermalStatus.value) {
            PowerManager.THERMAL_STATUS_NONE -> "none"
            PowerManager.THERMAL_STATUS_LIGHT -> "light"
            PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
            PowerManager.THERMAL_STATUS_SEVERE -> "severe"
            PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
            else -> "emergency or shutdown"
        }
        val headroom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            powerManager.getThermalHeadroom(THERMAL_FORECAST_SECONDS)
        } else {
            Float.NaN
        }
        val forecast = if (headroom.isNaN()) "unknown" else "%.2f".format(headroom)
        return "status $status, headroom in ${THERMAL_FORECAST_SECONDS}s $forecast, browser limit ${frameRateLimit.value} fps"
    }

    /** This app's processes (GeckoView adds its own) and how important Android considers each. */
    fun processSummary(): String = activityManager.runningAppProcesses.orEmpty()
        .joinToString { "${it.processName}(pid=${it.pid} importance=${it.importance})" }

    private companion object {
        const val THERMAL_FORECAST_SECONDS = 10
    }
}
