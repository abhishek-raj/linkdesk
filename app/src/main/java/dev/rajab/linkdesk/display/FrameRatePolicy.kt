package dev.rajab.linkdesk.display

import android.os.PowerManager

/** The browser's frame-rate limit, from the user's battery choice and the phone's temperature. */
object FrameRatePolicy {
    const val NORMAL_FPS = 60
    const val SAVE_BATTERY_FPS = 30
    const val HOT_FPS = 15

    /** [thermalStatus] is one of PowerManager's THERMAL_STATUS_ values. */
    fun maxFps(saveBattery: Boolean, thermalStatus: Int): Int {
        val chosen = if (saveBattery) SAVE_BATTERY_FPS else NORMAL_FPS
        val thermalLimit = when {
            thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> HOT_FPS
            thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE -> SAVE_BATTERY_FPS
            else -> NORMAL_FPS
        }
        return minOf(chosen, thermalLimit)
    }
}
