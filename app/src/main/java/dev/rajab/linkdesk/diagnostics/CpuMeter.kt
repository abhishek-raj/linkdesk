package dev.rajab.linkdesk.diagnostics

import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import java.io.File

/**
 * How much CPU LinkDesk's processes used between two reports, from /proc/<pid>/stat. Gecko's
 * page processes run as isolated users whose /proc entries this app cannot read; they are
 * counted as unreadable.
 */
class CpuMeter(private val processIds: () -> List<Int>) {
    private val ticksPerSecond = Os.sysconf(OsConstants._SC_CLK_TCK).coerceAtLeast(1)
    private var lastTicks = emptyMap<Int, Long>()
    private var lastAtMs = 0L

    @Synchronized
    fun summary(): String {
        val nowMs = SystemClock.elapsedRealtime()
        val pids = processIds()
        val ticks = pids.mapNotNull { pid -> cpuTicks(pid)?.let { pid to it } }.toMap()
        val previous = lastTicks
        val previousAt = lastAtMs
        lastTicks = ticks
        lastAtMs = nowMs
        val counted = "${ticks.size} of ${pids.size} processes readable"
        if (previousAt == 0L) return "first report; next one shows CPU use since now ($counted)"
        // Only processes seen both times; a process that started meanwhile counts from now on.
        val used = ticks.entries.sumOf { (pid, total) -> previous[pid]?.let { (total - it).coerceAtLeast(0) } ?: 0 }
        val seconds = (nowMs - previousAt) / 1000.0
        val percentOfOneCore = used * 100.0 / ticksPerSecond / seconds
        return "%.0f%% of one core over the last %.0f s (%s)".format(percentOfOneCore, seconds, counted)
    }

    /** User plus system CPU time, in clock ticks, or null if the process cannot be read. */
    private fun cpuTicks(pid: Int): Long? = runCatching {
        val stat = File("/proc/$pid/stat").readText()
        // Fields after the command name, which is in parentheses and may contain spaces.
        val fields = stat.substringAfterLast(')').trim().split(' ')
        fields[UTIME_INDEX].toLong() + fields[STIME_INDEX].toLong()
    }.getOrNull()

    private companion object {
        // utime and stime are fields 14 and 15 of /proc/<pid>/stat; the list starts at field 3.
        const val UTIME_INDEX = 11
        const val STIME_INDEX = 12
    }
}
