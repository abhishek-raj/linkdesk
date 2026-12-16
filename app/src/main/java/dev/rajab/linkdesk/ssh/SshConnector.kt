package dev.rajab.linkdesk.ssh

import net.schmizz.keepalive.KeepAliveProvider
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.keyprovider.KeyPairWrapper
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.PublicKey

data class SshTarget(val host: String, val port: Int, val username: String)

data class PtySize(val columns: Int, val rows: Int, val widthPx: Int, val heightPx: Int)

/** An interactive remote shell on a pseudo-terminal. Closing it ends the connection. */
interface ShellChannel : Closeable {
    /** What the remote terminal prints. */
    val input: InputStream

    /** What the user types. */
    val output: OutputStream

    val hostKeyFingerprint: String

    fun resize(size: PtySize)
}

class HostKeyMismatchException(val mismatch: KnownHosts.Verdict.Mismatch) : IOException(
    "Host key changed: expected ${mismatch.expectedFingerprint}, got ${mismatch.actualFingerprint}. " +
        "Forget the saved key only if you know why it changed.",
)

/** Opens SSH shells authenticated with the app's own key and verified against [knownHosts]. */
class SshConnector(
    private val clientKeys: ClientKeyStore,
    private val knownHosts: KnownHosts,
) {
    /** Blocks until the shell is ready; call off the main thread. */
    fun open(target: SshTarget, size: PtySize): ShellChannel {
        val verifier = TofuHostKeyVerifier(knownHosts)
        val client = SSHClient(DefaultConfig().apply { keepAliveProvider = KeepAliveProvider.KEEP_ALIVE })
        try {
            client.addHostKeyVerifier(verifier)
            client.connectTimeout = CONNECT_TIMEOUT_MS
            // Before connecting: sshj starts its keep-alive thread on connect, only if set by then.
            client.connection.keepAlive.keepAliveInterval = KEEP_ALIVE_INTERVAL_SECONDS
            try {
                client.connect(target.host, target.port)
            } catch (e: IOException) {
                throw verifier.mismatch?.let(::HostKeyMismatchException) ?: e
            }
            client.authPublickey(target.username, KeyPairWrapper(clientKeys.keyPair()))

            val session = client.startSession()
            session.allocatePTY(TERMINAL_TYPE, size.columns, size.rows, size.widthPx, size.heightPx, emptyMap())
            val shell = session.startShell()
            return SshShellChannel(client, session, shell, checkNotNull(verifier.fingerprint))
        } catch (e: Exception) {
            runCatching { client.disconnect() }
            throw e
        }
    }

    private class SshShellChannel(
        private val client: SSHClient,
        private val session: Session,
        private val shell: Session.Shell,
        override val hostKeyFingerprint: String,
    ) : ShellChannel {
        override val input: InputStream get() = shell.inputStream
        override val output: OutputStream get() = shell.outputStream

        override fun resize(size: PtySize) =
            shell.changeWindowDimensions(size.columns, size.rows, size.widthPx, size.heightPx)

        override fun close() {
            runCatching { session.close() }
            runCatching { client.disconnect() }
        }
    }

    private class TofuHostKeyVerifier(private val knownHosts: KnownHosts) : HostKeyVerifier {
        @Volatile
        var fingerprint: String? = null
            private set

        @Volatile
        var mismatch: KnownHosts.Verdict.Mismatch? = null
            private set

        override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
            val blob = Buffer.PlainBuffer().putPublicKey(key).compactData
            return when (val verdict = knownHosts.verify(hostname, port, KeyType.fromKey(key).toString(), blob)) {
                is KnownHosts.Verdict.Trusted -> {
                    fingerprint = verdict.fingerprint
                    true
                }
                is KnownHosts.Verdict.Mismatch -> {
                    mismatch = verdict
                    false
                }
            }
        }

        override fun findExistingAlgorithms(hostname: String, port: Int): List<String> =
            listOfNotNull(knownHosts.knownKeyType(hostname, port))
    }

    private companion object {
        const val TERMINAL_TYPE = "xterm-256color"
        const val CONNECT_TIMEOUT_MS = 10_000
        const val KEEP_ALIVE_INTERVAL_SECONDS = 30
    }
}
