package dev.rajab.linkdesk.permissions

import org.junit.Assert.assertEquals
import org.junit.Test

class PermissionStatusTest {
    private val android13 = 33
    private val android12 = 32

    @Test
    fun `asks on Android 13 and later until Android stops showing the dialog`() {
        assertEquals(PermissionStatus.ASK, status(asked = false, showRationale = false))
        assertEquals(PermissionStatus.ASK, status(asked = true, showRationale = true))
        assertEquals(PermissionStatus.OPEN_SETTINGS, status(asked = true, showRationale = false))
    }

    @Test
    fun `granted only while notifications are also enabled in settings`() {
        assertEquals(PermissionStatus.GRANTED, status(granted = true))
        assertEquals(PermissionStatus.OPEN_SETTINGS, status(granted = true, enabled = false))
    }

    @Test
    fun `before Android 13 there is nothing to ask, only settings`() {
        assertEquals(PermissionStatus.GRANTED, status(sdk = android12, granted = false))
        assertEquals(PermissionStatus.OPEN_SETTINGS, status(sdk = android12, granted = false, enabled = false))
    }

    private fun status(
        sdk: Int = android13,
        granted: Boolean = false,
        enabled: Boolean = true,
        asked: Boolean = false,
        showRationale: Boolean = false,
    ) = notificationStatus(sdk, granted, enabled, asked, showRationale)
}
