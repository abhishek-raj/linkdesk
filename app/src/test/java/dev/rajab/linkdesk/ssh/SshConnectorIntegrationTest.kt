package dev.rajab.linkdesk.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Connects to a real sshd. Skipped unless the `linkdesk.test.sshPort` and
 * `linkdesk.test.authorizedKeys` properties are set; `scripts/ssh-integration-test.sh` sets
 * them up with a throwaway sshd so the user's own SSH configuration is never touched.
 */
class SshConnectorIntegrationTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test(timeout = 60_000)
    fun `opens a shell, remembers the host key and rejects a changed one`() {
        val port = System.getProperty("linkdesk.test.sshPort")?.toIntOrNull()
        val authorizedKeys = System.getProperty("linkdesk.test.authorizedKeys")?.let(::File)
        assumeNotNull(port, authorizedKeys)

        val clientKeys = ClientKeyStore(folder.newFolder("client"))
        authorizedKeys!!.writeText(clientKeys.authorizedKeysLine() + "\n")
        val storage = InMemoryStorage()
        val connector = SshConnector(clientKeys, KnownHosts(storage))
        val target = SshTarget("127.0.0.1", port!!, checkNotNull(System.getProperty("user.name")))
        val size = PtySize(columns = 80, rows = 24, widthPx = 800, heightPx = 480)

        val fingerprint = connector.open(target, size).use { shell ->
            shell.output.write("echo linkdesk-\$((6*7)); stty size\n".toByteArray())
            shell.output.flush()
            val output = readUntil(shell, "24 80")
            assertTrue(output, output.contains("linkdesk-42"))
            shell.hostKeyFingerprint
        }

        val again = connector.open(target, size).use { it.hostKeyFingerprint }
        assertEquals(fingerprint, again)

        val hostId = KnownHosts.hostId(target.host, target.port)
        val (type, _) = storage.entries.getValue(hostId).split(' ')
        storage.entries[hostId] = "$type ${java.util.Base64.getEncoder().encodeToString(ByteArray(32))}"
        val rejected = runCatching { connector.open(target, size).close() }.exceptionOrNull()
        assertTrue("expected host key rejection, got $rejected", rejected is HostKeyMismatchException)
    }

    /** Polls instead of blocking in read(), so a silent shell fails the test instead of hanging it. */
    private fun readUntil(shell: ShellChannel, marker: String): String {
        val output = StringBuilder()
        val buffer = ByteArray(4096)
        val deadline = System.nanoTime() + 10_000_000_000L
        while (marker !in output && System.nanoTime() < deadline) {
            if (shell.input.available() == 0) {
                Thread.sleep(20)
                continue
            }
            val count = shell.input.read(buffer)
            if (count < 0) break
            output.append(String(buffer, 0, count))
        }
        return output.toString()
    }

    private class InMemoryStorage : HostKeyStorage {
        val entries = mutableMapOf<String, String>()
        override fun read(hostId: String) = entries[hostId]
        override fun write(hostId: String, value: String) {
            entries[hostId] = value
        }
        override fun delete(hostId: String) {
            entries.remove(hostId)
        }
    }

    companion object {
        @JvmStatic
        @BeforeClass
        fun installProvider() = SecurityProviders.installBouncyCastle()
    }
}
