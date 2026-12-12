package dev.rajab.linkdesk.diagnostics

import java.util.concurrent.TimeUnit

/** Builds a plain-text report of the app's threads and recent log, for pasting into a bug report. */
object DiagnosticsReport {
    private const val LOG_LINES = 300
    private const val LOGCAT_TIMEOUT_SECONDS = 5L

    /** Blocks while logcat runs; call off the main thread. */
    fun build(extra: String): String = buildString {
        appendLine("== state")
        appendLine(extra)
        appendLine()
        appendLine("== threads")
        Thread.getAllStackTraces().entries
            .filter { (thread, _) -> thread.name.startsWith("terminal") || thread.name.startsWith("ssh") || thread.name == "main" }
            .sortedBy { (thread, _) -> thread.name }
            .forEach { (thread, stack) ->
                appendLine("\"${thread.name}\" ${thread.state}")
                stack.take(25).forEach { appendLine("    at $it") }
            }
        appendLine()
        appendLine("== log")
        append(ownLog())
    }

    private fun ownLog(): String = runCatching {
        // Apps can only read their own log, which covers GeckoView's child processes too. "-t" would
        // pick the last lines of the whole device log before filtering, often leaving nothing.
        val process = ProcessBuilder(
            // Warnings and errors only; the info level is flooded by SurfaceView updates.
            // GeckoRuntime's debug level shows when GeckoView pauses for the background, and
            // the DisplayLink SDK, our bridge to it and libusb explain adapter problems.
            "logcat", "-d", "-v", "time", "GeckoRuntime:D", "DisplayLink-Direct:V", "LinkDeskDisplayLink:V",
            "libusb:V", "*:W",
        ).redirectErrorStream(true).start()
        val lines = process.inputStream.bufferedReader().use { it.readLines() }
        process.waitFor(LOGCAT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        lines.takeLast(LOG_LINES).joinToString("\n")
    }.getOrElse { "logcat failed: $it" }
}
