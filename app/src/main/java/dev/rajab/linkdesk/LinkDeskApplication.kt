package dev.rajab.linkdesk

import android.app.Application
import dev.rajab.linkdesk.ssh.SecurityProviders

class LinkDeskApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        SecurityProviders.installBouncyCastle()
        container = AppContainer(this)
    }
}
