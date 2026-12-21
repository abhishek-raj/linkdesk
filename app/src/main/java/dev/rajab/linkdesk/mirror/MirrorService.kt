package dev.rajab.linkdesk.mirror

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.IBinder
import android.util.Log
import dev.rajab.linkdesk.LinkDeskApplication
import dev.rajab.linkdesk.R
import dev.rajab.linkdesk.ui.MainActivity

/**
 * Keeps LinkDesk in the foreground while it shows the phone's screen on a monitor, as Android
 * requires for capturing the screen, with a notification that says so and a Stop button.
 * [PhoneMirror] starts and stops it.
 */
class MirrorService : Service() {
    private val mirror get() = (application as LinkDeskApplication).container.phoneMirror

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            mirror.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        val request = intent?.getIntExtra(EXTRA_REQUEST, -1) ?: -1
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not go into the foreground to capture the screen", e)
            mirror.onServiceFailed(request)
            stopSelf()
            return START_NOT_STICKY
        }
        mirror.onServiceStarted(request)
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.mirror_channel_name), NotificationManager.IMPORTANCE_LOW),
        )
        val icon = Icon.createWithResource(this, R.drawable.ic_notification)
        val stop = PendingIntent.getService(
            this,
            0,
            Intent(this, MirrorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(icon)
            .setContentTitle(getString(R.string.mirror_notification_title))
            .setContentText(getString(R.string.mirror_notification_text))
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(icon, getString(R.string.mirror_stop), stop).build())
            .build()
    }

    companion object {
        private const val TAG = "MirrorService"
        private const val CHANNEL_ID = "mirror"
        private const val NOTIFICATION_ID = 2
        private const val EXTRA_REQUEST = "request"
        private const val ACTION_STOP = "dev.rajab.linkdesk.action.STOP_MIRROR"

        fun startIntent(context: Context, request: Int): Intent =
            Intent(context, MirrorService::class.java).putExtra(EXTRA_REQUEST, request)
    }
}
