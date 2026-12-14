package dev.rajab.linkdesk

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.rajab.linkdesk.browser.BrowserController
import dev.rajab.linkdesk.diagnostics.CpuMeter
import dev.rajab.linkdesk.diagnostics.EventLog
import dev.rajab.linkdesk.display.CompositeFrameSink
import dev.rajab.linkdesk.display.FrameRatePolicy
import dev.rajab.linkdesk.display.ScreenshotSink
import dev.rajab.linkdesk.display.ContentSource
import dev.rajab.linkdesk.display.SourceSwitch
import dev.rajab.linkdesk.display.SurfacePreviewSink
import dev.rajab.linkdesk.displaylink.DisplayLinkOutput
import dev.rajab.linkdesk.input.InputCaptureController
import dev.rajab.linkdesk.input.InputRouter
import dev.rajab.linkdesk.session.SessionManager
import dev.rajab.linkdesk.session.SessionState
import dev.rajab.linkdesk.settings.SettingsRepository
import dev.rajab.linkdesk.ssh.ClientKeyStore
import dev.rajab.linkdesk.ssh.KnownHosts
import dev.rajab.linkdesk.ssh.PreferencesHostKeyStorage
import dev.rajab.linkdesk.ssh.SshConnector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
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

    private val screenshotSink = ScreenshotSink(context)

    val frameSinks = CompositeFrameSink(
        listOf("preview" to previewSink, "displaylink" to displayLink, "screenshot" to screenshotSink),
    )

    /** What the monitor and preview show: the terminal or the browser. */
    val sourceSwitch = SourceSwitch(frameSinks)

    val sessionManager = SessionManager(
        SshConnector(clientKeyStore, knownHosts),
        sourceSwitch.sinkFor(ContentSource.TERMINAL),
    )

    val browser = BrowserController(context, sourceSwitch.sinkFor(ContentSource.BROWSER))

    val inputRouter = InputRouter(sourceSwitch.active, sessionManager, browser)

    val inputCapture = InputCaptureController(
        combine(sourceSwitch.active, sessionManager.state, browser.selectedTab) { source, session, page ->
            when (source) {
                ContentSource.TERMINAL -> session is SessionState.Connected
                ContentSource.BROWSER -> page != null
            }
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
        previewSink.onFrameWanted = ::redrawActiveSource
        displayLink.onFrameWanted = ::redrawActiveSource
        appScope.launch {
            displayLink.activeSize.collect { size ->
                sessionManager.setDisplaySize(size)
                // A newly powered-on monitor needs a frame even if the content is idle.
                redrawActiveSource()
            }
        }
        appScope.launch {
            combine(displayLink.activeSize, settingsRepository.settings) { display, settings ->
                display ?: settings.outputSize
            }.distinctUntilChanged().collect(browser::setSize)
        }
        appScope.launch {
            // The newly selected source may be idle; send its current picture.
            sourceSwitch.active.collect {
                inputRouter.releasePointer()
                redrawActiveSource()
            }
        }
        appScope.launch {
            settingsRepository.settings
                .map { it.monitorMode }
                .distinctUntilChanged()
                .collect(displayLink::setRequestedMode)
        }
        appScope.launch {
            settingsRepository.settings
                .map { it.fullRedraw }
                .distinctUntilChanged()
                .collect(sessionManager::setFullRedraw)
        }
        appScope.launch {
            // Starting a terminal session or a page is a moment to look for a monitor again.
            combine(sessionManager.state, browser.selectedTab) { session, page ->
                session is SessionState.Connected || page != null
            }.distinctUntilChanged().collect { showingContent -> if (showingContent) displayLink.recheck() }
        }
        appScope.launch {
            // The browser works only while someone can see it: on the monitor or in the preview.
            combine(sourceSwitch.active, displayLink.activeSize, previewSink.visible) { source, monitor, preview ->
                source == ContentSource.BROWSER && (monitor != null || preview)
            }.distinctUntilChanged().collect(browser::setVisible)
        }
        appScope.launch {
            combine(frameRateLimit, settingsRepository.settings) { limit, settings ->
                limit to FrameRatePolicy.maxFps(settings.saveBattery, PowerManager.THERMAL_STATUS_NONE)
            }.distinctUntilChanged().collect { (limit, chosen) -> browser.setFrameRateLimits(limit, chosen) }
        }
        powerManager.addThermalStatusListener { status -> _thermalStatus.value = status }
        displayLink.start()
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
        browser.close()
        sourceSwitch.select(ContentSource.TERMINAL)
        sessionManager.disconnect()
        displayLink.setEnabled(false)
    }

    /** Undoes [quit] when LinkDesk is opened again. */
    fun onOpened() {
        if (!quit) return
        quit = false
        displayLink.setEnabled(true)
    }

    /** Saves what the monitor currently shows; see [ScreenshotSink]. */
    fun captureScreen(onSaved: (String?) -> Unit) {
        screenshotSink.captureNext(onSaved)
        redrawActiveSource()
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

    private fun redrawActiveSource() {
        when (sourceSwitch.active.value) {
            ContentSource.TERMINAL -> sessionManager.requestRedraw()
            // GeckoView must be called on the main thread; this may run on a surface or output thread.
            ContentSource.BROWSER -> appScope.launch { browser.requestRedraw() }
        }
    }

    private companion object {
        const val THERMAL_FORECAST_SECONDS = 10
    }
}
