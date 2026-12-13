package dev.rajab.linkdesk.permissions

import android.os.Build

/** What a permission row offers: nothing to do, a request dialog, or Android's settings. */
enum class PermissionStatus { GRANTED, ASK, OPEN_SETTINGS }

/**
 * Whether LinkDesk may post notifications, and how to get there if not. From Android 13 apps
 * must ask; once the user has refused twice (or ticked "don't ask again"), Android no longer
 * shows the dialog and only its settings can grant it. Notifications can also be turned off
 * in settings whatever the permission says.
 *
 * [asked]: LinkDesk asked before; [showRationale]: Android's shouldShowRequestPermissionRationale.
 */
fun notificationStatus(
    sdk: Int,
    permissionGranted: Boolean,
    notificationsEnabled: Boolean,
    asked: Boolean,
    showRationale: Boolean,
): PermissionStatus {
    val needsPermission = sdk >= Build.VERSION_CODES.TIRAMISU
    return when {
        needsPermission && !permissionGranted -> if (!asked || showRationale) PermissionStatus.ASK else PermissionStatus.OPEN_SETTINGS
        !notificationsEnabled -> PermissionStatus.OPEN_SETTINGS
        else -> PermissionStatus.GRANTED
    }
}
