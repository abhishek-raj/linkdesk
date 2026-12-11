package dev.rajab.linkdesk.settings

import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.ssh.SshTarget

/** Where to connect and how large to render the terminal. */
data class ConnectionSettings(
    val host: String = "127.0.0.1",
    val port: Int = 8022,
    val username: String = "termux",
    val textSizePx: Int = 28,
    val outputWidthPx: Int = 1920,
    val outputHeightPx: Int = 1080,
) {
    val target: SshTarget get() = SshTarget(host, port, username)

    val outputSize: FrameSize get() = FrameSize(outputWidthPx, outputHeightPx)

    companion object {
        val PORT_RANGE = 1..65535
        val TEXT_SIZE_RANGE = 8..96
        val OUTPUT_SIZE_RANGE = 320..7680

        /** Parses user-entered values, or returns the reason they are invalid. */
        fun parse(
            host: String,
            port: String,
            username: String,
            textSizePx: String,
            outputWidthPx: String,
            outputHeightPx: String,
        ): Result<ConnectionSettings> = runCatching {
            val trimmedHost = host.trim()
            val trimmedUser = username.trim()
            require(trimmedHost.isNotEmpty()) { "Host is required" }
            require(trimmedUser.isNotEmpty()) { "Username is required" }
            ConnectionSettings(
                host = trimmedHost,
                port = port.parseIn(PORT_RANGE, "Port"),
                username = trimmedUser,
                textSizePx = textSizePx.parseIn(TEXT_SIZE_RANGE, "Text size"),
                outputWidthPx = outputWidthPx.parseIn(OUTPUT_SIZE_RANGE, "Width"),
                outputHeightPx = outputHeightPx.parseIn(OUTPUT_SIZE_RANGE, "Height"),
            )
        }

        private fun String.parseIn(range: IntRange, label: String): Int {
            val value = trim().toIntOrNull()
            require(value != null && value in range) { "$label must be a number from ${range.first} to ${range.last}" }
            return value
        }
    }
}
