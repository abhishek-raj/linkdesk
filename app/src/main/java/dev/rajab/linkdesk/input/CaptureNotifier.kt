package dev.rajab.linkdesk.input

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import dev.rajab.linkdesk.R
import dev.rajab.linkdesk.ui.MainActivity

/** The ongoing notification shown while capture is active, with a touch-reachable way out. */
internal class CaptureNotifier(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.capture_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    fun show() {
        // Before Android 13 there is no permission to hold; Android drops the notification itself
        // if the user turned LinkDesk's notifications off.
        val permissionNeeded = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        if (permissionNeeded &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val release = PendingIntent.getBroadcast(
            context,
            0,
            Intent(ACTION_RELEASE_CAPTURE).setPackage(context.packageName),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val icon = Icon.createWithResource(context, R.drawable.ic_notification)
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(icon)
            .setContentTitle(context.getString(R.string.capture_notification_title))
            .setContentText(context.getString(R.string.capture_notification_text, CaptureHotkey.LABEL))
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(icon, context.getString(R.string.capture_release), release).build())
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    fun hide() = manager.cancel(NOTIFICATION_ID)

    companion object {
        const val ACTION_RELEASE_CAPTURE = "dev.rajab.linkdesk.action.RELEASE_CAPTURE"
        private const val CHANNEL_ID = "capture"
        private const val NOTIFICATION_ID = 1
    }
}
