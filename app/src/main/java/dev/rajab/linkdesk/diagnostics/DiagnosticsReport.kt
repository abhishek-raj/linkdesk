package dev.rajab.linkdesk.diagnostics

import android.os.Process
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
        val process = ProcessBuilder(
            // Warnings and errors only; the info level is flooded by SurfaceView updates.
            "logcat", "-d", "-v", "time", "-t", LOG_LINES.toString(), "--pid", Process.myPid().toString(), "*:W",
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        process.waitFor(LOGCAT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        output
    }.getOrElse { "logcat failed: $it" }
}
