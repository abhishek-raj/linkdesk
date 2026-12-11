package dev.rajab.linkdesk

import android.content.Context
import dev.rajab.linkdesk.display.SurfacePreviewSink
import dev.rajab.linkdesk.input.InputCaptureController
import dev.rajab.linkdesk.session.SessionManager
import dev.rajab.linkdesk.settings.SettingsRepository
import dev.rajab.linkdesk.ssh.ClientKeyStore
import dev.rajab.linkdesk.ssh.KnownHosts
import dev.rajab.linkdesk.ssh.PreferencesHostKeyStorage
import dev.rajab.linkdesk.ssh.SshConnector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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

    val sessionManager = SessionManager(SshConnector(clientKeyStore, knownHosts), previewSink)

    val inputCapture = InputCaptureController(sessionManager.state, appScope)

    init {
        previewSink.onSurfaceReady = { sessionManager.requestRedraw() }
    }
}
