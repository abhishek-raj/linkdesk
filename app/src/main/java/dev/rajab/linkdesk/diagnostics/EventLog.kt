package dev.rajab.linkdesk.diagnostics

import android.os.SystemClock

/** Keeps the last [capacity] lines of a component's activity for the diagnostics report. Thread-safe. */
class EventLog(private val capacity: Int = 16) {
    private val lines = ArrayDeque<String>()

    @Synchronized
    fun add(line: String) {
        if (lines.size == capacity) lines.removeFirst()
        lines.addLast("${SystemClock.uptimeMillis()} $line")
    }

    @Synchronized
    fun dump(): String = lines.joinToString("\n")
}
