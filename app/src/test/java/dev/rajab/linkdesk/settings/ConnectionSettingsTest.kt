package dev.rajab.linkdesk.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionSettingsTest {
    @Test
    fun `parses trimmed form values`() {
        val settings = ConnectionSettings.parse(" host ", " 2222 ", " me ", "24", "1280", "720").getOrThrow()

        assertEquals(ConnectionSettings("host", 2222, "me", 24, 1280, 720), settings)
    }

    @Test
    fun `reports the first invalid field`() {
        val missingHost = ConnectionSettings.parse(" ", "22", "me", "24", "1280", "720")
        val badPort = ConnectionSettings.parse("host", "70000", "me", "24", "1280", "720")

        assertEquals("Host is required", missingHost.exceptionOrNull()?.message)
        assertEquals("Port must be a number from 1 to 65535", badPort.exceptionOrNull()?.message)
    }
}
