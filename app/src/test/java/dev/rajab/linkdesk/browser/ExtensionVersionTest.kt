package dev.rajab.linkdesk.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionVersionTest {
    @Test
    fun `parts compare as numbers, not text`() {
        assertTrue(ExtensionVersion.isNewer("1.77.10", "1.77.9"))
        assertTrue(ExtensionVersion.isNewer("1.78.0", "1.77.4"))
        assertFalse(ExtensionVersion.isNewer("1.77.4", "1.77.4"))
        assertFalse(ExtensionVersion.isNewer("1.77.4", "1.80.0"))
        assertEquals(0, ExtensionVersion.compare("1.77", "1.77.0"))
    }

    @Test
    fun `a beta comes before its release and after the previous one`() {
        assertTrue(ExtensionVersion.isNewer("1.78.0", "1.78.0b3"))
        assertTrue(ExtensionVersion.isNewer("1.78.0b3", "1.77.4"))
        assertTrue(ExtensionVersion.isNewer("1.78.0b10", "1.78.0b3"))
        assertTrue(ExtensionVersion.isNewer("1.78.0rc1", "1.78.0b9"))
    }

    @Test
    fun `anything is newer than no version`() {
        assertTrue(ExtensionVersion.isNewer("1.0", null))
        assertTrue(ExtensionVersion.isNewer("1.0", ""))
    }
}
