package dev.rajab.linkdesk.session

import android.graphics.Typeface
import com.termux.view.TerminalRenderer
import dev.rajab.linkdesk.display.FrameSink
import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.input.MouseSample
import dev.rajab.linkdesk.settings.ConnectionSettings
import dev.rajab.linkdesk.ssh.HostKeyMismatchException
import dev.rajab.linkdesk.ssh.PtySize
import dev.rajab.linkdesk.ssh.SshConnector
import dev.rajab.linkdesk.ssh.SshTarget
import dev.rajab.linkdesk.terminal.KeyInput
import dev.rajab.linkdesk.terminal.RemoteTerminal
import dev.rajab.linkdesk.terminal.TerminalLayout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.schmizz.sshj.userauth.UserAuthException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.Executors

sealed interface SessionState {
    data object Disconnected : SessionState
    data class Connecting(val target: SshTarget) : SessionState
    data class Connected(
        val target: SshTarget,
        val hostKeyFingerprint: String,
        val title: String? = null,
        /** The terminal grid, once known. */
        val columns: Int = 0,
        val rows: Int = 0,
    ) : SessionState
    data class Failed(val message: String) : SessionState
}

/**
 * Owns the single terminal session. It lives in the application, not an activity, so the
 * session keeps running while the user works in other apps.
 */
class SessionManager(
    private val connector: SshConnector,
    private val sink: FrameSink,
) {
    private val lock = Any()
    private val _state = MutableStateFlow<SessionState>(SessionState.Disconnected)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val connectExecutor = Executors.newSingleThreadExecutor { Thread(it, "ssh-connect") }

    // Guarded by lock. Each connect or disconnect starts a new generation, so callbacks
    // from an abandoned attempt or session can recognise themselves as stale.
    private var generation = 0
    private var terminal: RemoteTerminal? = null

    // Guarded by lock. An external display's resolution, which takes precedence over the
    // configured output size.
    private var displaySize: FrameSize? = null
    private var configuredSize = ConnectionSettings().outputSize
    private var textSizePx = ConnectionSettings().textSizePx
    private var fullRedraw = false

    fun connect(settings: ConnectionSettings) {
        val (attempt, size) = synchronized(lock) {
            val current = _state.value
            if (current is SessionState.Connecting || current is SessionState.Connected) return
            _state.value = SessionState.Connecting(settings.target)
            configuredSize = settings.outputSize
            textSizePx = settings.textSizePx
            ++generation to outputSizeLocked()
        }
        connectExecutor.execute { open(settings, size, attempt) }
    }

    /** Renders at [size] (an external display's resolution), or the configured size if null. */
    fun setDisplaySize(size: FrameSize?) {
        val (session, output) = synchronized(lock) {
            displaySize = size
            terminal to outputSizeLocked()
        }
        session?.resize(output.width, output.height)
    }

    /** Troubleshooting: re-render and send the whole screen every frame, live if connected. */
    fun setFullRedraw(enabled: Boolean) {
        val session = synchronized(lock) {
            fullRedraw = enabled
            terminal
        }
        session?.setFullRedraw(enabled)
    }

    /** Changes the font size, live if connected; fewer pixels per character fit more text. */
    fun setTextSize(textSizePx: Int) {
        val session = synchronized(lock) {
            this.textSizePx = textSizePx
            terminal
        }
        session?.setTextSize(textSizePx)
    }

    fun disconnect() {
        val ended = synchronized(lock) {
            generation++
            _state.value = SessionState.Disconnected
            terminal.also { terminal = null }
        }
        ended?.close()
    }

    fun sendKey(key: KeyInput) = currentTerminal()?.sendKey(key)

    fun sendMouse(sample: MouseSample) = currentTerminal()?.sendMouse(sample)

    fun releasePointer() = currentTerminal()?.releasePointer()

    fun requestRedraw() = currentTerminal()?.requestRedraw()

    fun debugSummary(): String = currentTerminal()?.debugSummary() ?: "no terminal"

    private fun currentTerminal(): RemoteTerminal? = synchronized(lock) { terminal }

    private fun outputSizeLocked(): FrameSize = displaySize ?: configuredSize

    private fun open(settings: ConnectionSettings, size: FrameSize, attempt: Int) {
        try {
            val renderer = TerminalRenderer(settings.textSizePx, Typeface.MONOSPACE)
            val layout = TerminalLayout(size.width, size.height, renderer.fontWidth, renderer.fontLineSpacing)
            val channel = connector.open(
                settings.target,
                PtySize(layout.columns, layout.rows, layout.widthPx, layout.heightPx),
            )
            val session = RemoteTerminal(channel, renderer, layout, sink, TerminalListener(attempt))
            val accepted = synchronized(lock) {
                if (attempt != generation) return@synchronized null
                terminal = session
                _state.value = SessionState.Connected(settings.target, channel.hostKeyFingerprint)
                Triple(outputSizeLocked(), textSizePx, fullRedraw)
            }
            // Disconnected while connecting: drop the new session without holding the lock.
            if (accepted == null) {
                session.close()
                return
            }
            session.start()
            // A display may have connected, or the text size changed, while the session was opening.
            val (size, textSize, redrawAll) = accepted
            session.resize(size.width, size.height)
            if (textSize != settings.textSizePx) session.setTextSize(textSize)
            if (redrawAll) session.setFullRedraw(true)
        } catch (e: Exception) {
            synchronized(lock) {
                if (attempt == generation) _state.value = SessionState.Failed(describe(e, settings.target))
            }
        }
    }

    private inner class TerminalListener(private val attempt: Int) : RemoteTerminal.Listener {
        override fun onTitleChanged(title: String?) = synchronized(lock) {
            val current = _state.value
            if (attempt == generation && current is SessionState.Connected) {
                _state.value = current.copy(title = title)
            }
        }

        override fun onGridChanged(columns: Int, rows: Int) = synchronized(lock) {
            val current = _state.value
            if (attempt == generation && current is SessionState.Connected) {
                _state.value = current.copy(columns = columns, rows = rows)
            }
        }

        override fun onClosed(error: Throwable?) = synchronized(lock) {
            if (attempt != generation) return@synchronized
            generation++
            terminal = null
            _state.value = if (error == null) {
                SessionState.Disconnected
            } else {
                SessionState.Failed("Connection lost: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    private fun describe(error: Exception, target: SshTarget): String = when (error) {
        is HostKeyMismatchException -> error.message.orEmpty()
        is UserAuthException ->
            "The server rejected this app's key. Add the key shown below to ~/.ssh/authorized_keys for ${target.username}."
        is ConnectException -> "Nothing is listening on ${target.host}:${target.port}. In Termux, run `sshd`."
        is UnknownHostException -> "Unknown host ${target.host}."
        is SocketTimeoutException -> "Timed out connecting to ${target.host}:${target.port}."
        else -> error.message ?: error.javaClass.simpleName
    }
}
