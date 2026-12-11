package dev.rajab.linkdesk.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionSettingsTest {
    private val base = ConnectionSettings(textSizePx = 18)

    @Test
    fun `parses trimmed form values and keeps settings outside the form`() {
        val settings = ConnectionSettings.parse(base, " host ", " 2222 ", " me ", "1280", "720").getOrThrow()

        assertEquals(ConnectionSettings("host", 2222, "me", 18, 1280, 720), settings)
    }

    @Test
    fun `reports the first invalid field`() {
        val missingHost = ConnectionSettings.parse(base, " ", "22", "me", "1280", "720")
        val badPort = ConnectionSettings.parse(base, "host", "70000", "me", "1280", "720")

        assertEquals("Host is required", missingHost.exceptionOrNull()?.message)
        assertEquals("Port must be a number from 1 to 65535", badPort.exceptionOrNull()?.message)
    }
}
