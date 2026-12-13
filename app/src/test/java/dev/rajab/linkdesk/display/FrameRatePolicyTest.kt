package dev.rajab.linkdesk.display

import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Test

class FrameRatePolicyTest {
    @Test
    fun aCoolPhoneFollowsTheBatteryChoice() {
        assertEquals(60, FrameRatePolicy.maxFps(saveBattery = false, PowerManager.THERMAL_STATUS_LIGHT))
        assertEquals(30, FrameRatePolicy.maxFps(saveBattery = true, PowerManager.THERMAL_STATUS_NONE))
    }

    @Test
    fun heatLowersTheLimitWhateverTheChoice() {
        assertEquals(30, FrameRatePolicy.maxFps(saveBattery = false, PowerManager.THERMAL_STATUS_MODERATE))
        assertEquals(15, FrameRatePolicy.maxFps(saveBattery = false, PowerManager.THERMAL_STATUS_SEVERE))
        assertEquals(15, FrameRatePolicy.maxFps(saveBattery = true, PowerManager.THERMAL_STATUS_CRITICAL))
    }
}
