package dev.rajab.linkdesk.browser

import dev.rajab.linkdesk.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionsLogicTest {
    @Test
    fun `all-sites patterns read as one line, before the other permissions`() {
        val lines = ExtensionPermissions.describe(
            permissions = listOf("storage", "tabs", "<all_urls>", "webRequestBlocking"),
            origins = listOf("https://example.com/*"),
        )
        assertEquals(listOf(PermissionLine.AllSites, PermissionLine.Api(R.string.ext_perm_tabs)), lines)
        assertEquals(PermissionLine.AllSites, ExtensionPermissions.describe(emptyList(), listOf("*://*/*")).single())
    }

    @Test
    fun `sites and domains are listed, the rest summed up`() {
        assertEquals(
            listOf(PermissionLine.Site("example.com"), PermissionLine.Domain("example.org")),
            ExtensionPermissions.describe(emptyList(), listOf("https://example.com/*", "*://*.example.org/*", "http://example.com:8080/x")),
        )
        val many = (1..8).map { "https://site$it.com/*" }
        val lines = ExtensionPermissions.describe(emptyList(), many)
        assertEquals(ExtensionPermissions.MAX_SITES, lines.size)
        assertEquals(PermissionLine.OtherSites(8 - (ExtensionPermissions.MAX_SITES - 1)), lines.last())
    }

    @Test
    fun `permissions with the same wording show once, unknown ones by name`() {
        val lines = ExtensionPermissions.describe(listOf("history", "topSites", "alarms", "fancyNewApi"), emptyList())
        assertEquals(listOf(PermissionLine.Api(R.string.ext_perm_history), PermissionLine.Other("fancyNewApi")), lines)
    }

    @Test
    fun `data collection is listed readably, and none means none`() {
        assertEquals(
            PermissionLine.DataCollection(listOf("browsing activity", "technical and interaction")),
            ExtensionPermissions.describe(emptyList(), emptyList(), listOf("browsingActivity", "technicalAndInteraction")).single(),
        )
        assertEquals(PermissionLine.DataCollection(emptyList()), ExtensionPermissions.describe(emptyList(), emptyList(), listOf("none")).single())
        assertTrue(ExtensionPermissions.describe(emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun `the overflow button takes the last slot only when needed`() {
        assertEquals(0 to false, ExtensionToolbar.split(0, slots = 3))
        assertEquals(3 to false, ExtensionToolbar.split(3, slots = 3))
        assertEquals(2 to true, ExtensionToolbar.split(4, slots = 3))
        assertEquals(2 to true, ExtensionToolbar.split(10, slots = 3))
    }

    @Test
    fun `updates are checked once a day, and again if the clock went back`() {
        val day = ExtensionUpdates.INTERVAL_MS
        assertTrue(ExtensionUpdates.isDue(last = 0, now = 5))
        assertFalse(ExtensionUpdates.isDue(last = 1_000, now = 1_000 + day - 1))
        assertTrue(ExtensionUpdates.isDue(last = 1_000, now = 1_000 + day))
        assertTrue(ExtensionUpdates.isDue(last = 1_000, now = 500))
    }

    @Test
    fun `extension packages are told apart from other downloads`() {
        assertTrue(ExtensionFiles.isExtension("application/x-xpinstall; charset=binary", "https://example.com/get"))
        assertTrue(ExtensionFiles.isExtension("application/octet-stream", "https://addons.mozilla.org/firefox/downloads/file/1/dark_reader-4.9.xpi?src=search"))
        assertFalse(ExtensionFiles.isExtension("application/zip", "https://example.com/archive.zip"))
        assertFalse(ExtensionFiles.isExtension(null, "file:///sdcard/x.xpi"))
    }
}
