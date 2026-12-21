package dev.rajab.linkdesk

import android.app.Activity
import android.app.Application
import android.os.Bundle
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
        // Which of LinkDesk's screens are in front, so the mirrored phone screen never clicks itself.
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityResumed(activity: Activity) = container.resumedActivities.resumed()

                override fun onActivityPaused(activity: Activity) = container.resumedActivities.paused()

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
    }
}
