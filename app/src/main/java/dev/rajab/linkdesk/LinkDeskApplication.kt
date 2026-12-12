package dev.rajab.linkdesk

import android.app.Application
import dev.rajab.linkdesk.ssh.SecurityProviders

class LinkDeskApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // GeckoView runs web content in extra processes of this app, which also create an
        // Application; only the main process runs sessions, capture and display output.
        if (getProcessName() != packageName) return
        SecurityProviders.installBouncyCastle()
        container = AppContainer(this)
    }
}
