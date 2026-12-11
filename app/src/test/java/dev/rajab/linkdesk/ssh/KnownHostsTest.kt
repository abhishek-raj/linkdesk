package dev.rajab.linkdesk.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KnownHostsTest {
    private class MapStorage : HostKeyStorage {
        val entries = mutableMapOf<String, String>()
        override fun read(hostId: String) = entries[hostId]
        override fun write(hostId: String, value: String) {
            entries[hostId] = value
        }
        override fun delete(hostId: String) {
            entries.remove(hostId)
        }
    }

    private val storage = MapStorage()
    private val knownHosts = KnownHosts(storage)
    private val key = byteArrayOf(1, 2, 3)
    private val otherKey = byteArrayOf(9, 9, 9)

    @Test
    fun `trusts the first key and accepts it again`() {
        val first = knownHosts.verify("Example.com", 22, "ssh-ed25519", key)
        val again = knownHosts.verify("example.com", 22, "ssh-ed25519", key)

        assertEquals(KnownHosts.Verdict.Trusted(KnownHosts.fingerprint(key), firstUse = true), first)
        assertEquals(KnownHosts.Verdict.Trusted(KnownHosts.fingerprint(key), firstUse = false), again)
        assertEquals("ssh-ed25519", knownHosts.knownKeyType("example.com", 22))
    }

    @Test
    fun `rejects a changed key until it is forgotten`() {
        knownHosts.verify("host", 22, "ssh-ed25519", key)

        val changed = knownHosts.verify("host", 22, "ssh-ed25519", otherKey)
        val otherType = knownHosts.verify("host", 22, "ecdsa-sha2-nistp256", key)
        knownHosts.forget("host", 22)
        val afterForget = knownHosts.verify("host", 22, "ssh-ed25519", otherKey)

        assertEquals(KnownHosts.Verdict.Mismatch(KnownHosts.fingerprint(key), KnownHosts.fingerprint(otherKey)), changed)
        assertTrue(otherType is KnownHosts.Verdict.Mismatch)
        assertEquals(KnownHosts.Verdict.Trusted(KnownHosts.fingerprint(otherKey), firstUse = true), afterForget)
    }

    @Test
    fun `keeps ports separate`() {
        knownHosts.verify("host", 22, "ssh-ed25519", key)

        assertNull(knownHosts.knownKeyType("host", 8022))
    }

    @Test
    fun `never silently replaces an unreadable entry`() {
        storage.entries[KnownHosts.hostId("host", 22)] = "garbage"

        val verdict = knownHosts.verify("host", 22, "ssh-ed25519", key)

        assertEquals(KnownHosts.Verdict.Mismatch(KnownHosts.UNREADABLE_FINGERPRINT, KnownHosts.fingerprint(key)), verdict)
        assertEquals("garbage", storage.entries[KnownHosts.hostId("host", 22)])
    }

    @Test
    fun `fingerprints match OpenSSH format`() {
        // `ssh-keygen -lf` prints SHA256 of the key blob, base64 without padding.
        assertEquals("SHA256:A5BYxvLAy0ksUzsKTRTvd8wPeKvMztUofYShogEc+4E", KnownHosts.fingerprint(key))
    }
}
