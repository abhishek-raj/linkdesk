package dev.rajab.linkdesk.settings

import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.display.PointerSize
import dev.rajab.linkdesk.fl2000.Fl2000Options
import dev.rajab.linkdesk.ssh.SshTarget
import dev.rajab.linkdesk.terminal.TerminalFontChoice

/** Where to connect and how large to render the terminal. */
data class ConnectionSettings(
    val host: String = "127.0.0.1",
    val port: Int = 8022,
    val username: String = "termux",
    val textSizePx: Int = 28,
    val outputWidthPx: Int = 1920,
    val outputHeightPx: Int = 1080,
    /** Troubleshooting: redraw and send the whole screen every frame. */
    val fullRedraw: Boolean = false,
    /** Limit the browser to 30 frames a second instead of 60, for less heat and battery use. */
    val saveBattery: Boolean = false,
    /** On-screen touchpad: two-finger scrolling moves the content with the fingers, as on a phone. */
    val naturalScroll: Boolean = true,
    /** Videos in several browser windows play at once, rather than one pausing the others. */
    val severalVideos: Boolean = true,
    /** The address of the link under the pointer shows at the bottom of the page, against fake links. */
    val showLinkAddresses: Boolean = true,
    /** How tall the pointer is drawn on every monitor. */
    val pointerSize: PointerSize = PointerSize.NORMAL,
    /** The terminals' font. */
    val terminalFont: TerminalFontChoice = TerminalFontChoice.BUNDLED,
    /** The name of the font file the user picked, shown on the phone; null if none. */
    val terminalFontFileName: String? = null,
    /** Troubleshooting: how Fresco Logic adapters drive their monitors. */
    val fresco: Fl2000Options = Fl2000Options(),
) {
    val target: SshTarget get() = SshTarget(host, port, username)

    val outputSize: FrameSize get() = FrameSize(outputWidthPx, outputHeightPx)

    companion object {
        val PORT_RANGE = 1..65535
        val TEXT_SIZE_RANGE = 10..96
        const val TEXT_SIZE_STEP = 2
        val OUTPUT_SIZE_RANGE = 320..7680

        /**
         * Parses the connection form onto [base], keeping settings the form does not edit,
         * or returns the reason the values are invalid.
         */
        fun parse(
            base: ConnectionSettings,
            host: String,
            port: String,
            username: String,
            outputWidthPx: String,
            outputHeightPx: String,
        ): Result<ConnectionSettings> = runCatching {
            val trimmedHost = host.trim()
            val trimmedUser = username.trim()
            require(trimmedHost.isNotEmpty()) { "Host is required" }
            require(trimmedUser.isNotEmpty()) { "Username is required" }
            base.copy(
                host = trimmedHost,
                port = port.parseIn(PORT_RANGE, "Port"),
                username = trimmedUser,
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
