package dev.rajab.linkdesk

import android.app.ActivityManager
import android.content.Context
import dev.rajab.linkdesk.browser.BrowserController
import dev.rajab.linkdesk.diagnostics.EventLog
import dev.rajab.linkdesk.display.CompositeFrameSink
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
import kotlinx.coroutines.flow.SharingStarted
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

    val frameSinks = CompositeFrameSink(listOf("preview" to previewSink, "displaylink" to displayLink))

    /** What the monitor and preview show: the terminal or the browser. */
    val sourceSwitch = SourceSwitch(frameSinks)

    val sessionManager = SessionManager(
        SshConnector(clientKeyStore, knownHosts),
        sourceSwitch.sinkFor(ContentSource.TERMINAL),
    )

    val browser = BrowserController(context, sourceSwitch.sinkFor(ContentSource.BROWSER))

    val inputRouter = InputRouter(sourceSwitch.active, sessionManager, browser)

    val inputCapture = InputCaptureController(
        combine(sourceSwitch.active, sessionManager.state, browser.session) { source, session, page ->
            when (source) {
                ContentSource.TERMINAL -> session is SessionState.Connected
                ContentSource.BROWSER -> page != null
            }
        }.stateIn(appScope, SharingStarted.Eagerly, false),
        appScope,
    )

    /** Recent key events and routing changes seen by the input capture service. */
    val inputLog = EventLog()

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
        displayLink.start()
    }

    private val activityManager = context.getSystemService(ActivityManager::class.java)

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
}
