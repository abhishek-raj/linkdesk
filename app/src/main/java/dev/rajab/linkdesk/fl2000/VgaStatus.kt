package dev.rajab.linkdesk.fl2000

import kotlin.math.abs

/** Bits of register 0x8000 (VGA status). Reading it clears the event bits. */
@JvmInline
value class VgaStatus(val value: Int) {
    val connected: Boolean get() = bit(0)
    val frameDropped: Boolean get() = bit(1)
    val lineBufferHalted: Boolean get() = bit(2)
    val underflow: Boolean get() = bit(8)
    val overflow: Boolean get() = bit(9)
    val frameCounter: Int get() = (value ushr 10) and 0xFFFF
    val hdmiChanged: Boolean get() = bit(26)
    val edidConnected: Boolean get() = bit(28)
    val externalConnected: Boolean get() = bit(29)
    val externalChanged: Boolean get() = bit(30)
    val edidChanged: Boolean get() = bit(31)

    private fun bit(n: Int) = (value ushr n) and 1 != 0

    override fun toString(): String = buildString {
        append("0x%08X".format(value))
        val flags = listOfNotNull(
            "connected".takeIf { connected },
            "frame-dropped".takeIf { frameDropped },
            "halted".takeIf { lineBufferHalted },
            "pll-on".takeIf { bit(6) },
            "dac-on".takeIf { bit(7) },
            "underflow".takeIf { underflow },
            "overflow".takeIf { overflow },
            "hdmi-changed".takeIf { hdmiChanged },
            "edid-connected".takeIf { edidConnected },
            "ext-connected".takeIf { externalConnected },
            "ext-changed".takeIf { externalChanged },
            "edid-changed".takeIf { edidChanged },
        )
        append(" frame=").append(frameCounter)
        if (flags.isNotEmpty()) append(" [").append(flags.joinToString(" ")).append(']')
    }
}

/** Counts what repeated reads of 0x8000 show while streaming, and the hardware frame rate. */
class StatusCounter {
    var reads = 0
        private set
    var underflowReads = 0
        private set
    var overflowReads = 0
        private set
    var droppedReads = 0
        private set
    var haltedReads = 0
        private set
    var hotplugReads = 0
        private set
    private var firstTimeNs = 0L
    private var lastTimeNs = 0L
    private var lastCounter = -1
    private var frames = 0L

    fun add(status: VgaStatus, timeNs: Long) {
        reads++
        if (status.underflow) underflowReads++
        if (status.overflow) overflowReads++
        if (status.frameDropped) droppedReads++
        if (status.lineBufferHalted) haltedReads++
        if (status.hdmiChanged || status.externalChanged || status.edidChanged) hotplugReads++
        if (lastCounter < 0) {
            firstTimeNs = timeNs
        } else {
            frames += frameDelta(lastCounter, status.frameCounter)
        }
        lastCounter = status.frameCounter
        lastTimeNs = timeNs
    }

    /** Frames the chip scanned out per second between the first and last read; 0 if unknown. */
    val hardwareFps: Double
        get() = if (lastTimeNs > firstTimeNs) frames * 1e9 / (lastTimeNs - firstTimeNs) else 0.0

    companion object {
        /** Frames between two 16-bit counter values, allowing for one wrap. */
        fun frameDelta(previous: Int, current: Int): Int = (current - previous) and 0xFFFF
    }
}

/**
 * What polling 0x8000 about once a second shows while a monitor streams: the refresh rate the
 * frame counter gives, how many samples had the line buffer's underflow or overflow flag set,
 * and whether writing the status back (docs/fl2000-protocol.md §10.3) left them set. [add] and
 * [afterClear] return a line worth logging when something changed, else null. Not thread-safe.
 */
class ScanoutStats {
    var samples = 0
        private set
    var underflowSamples = 0
        private set
    var overflowSamples = 0
        private set
    var clears = 0
        private set

    /** Clears after which a re-read still showed underflow or overflow. */
    var stillSetAfterClear = 0
        private set

    private var firstTimeNs = 0L
    private var lastTimeNs = 0L
    private var lastCounter = -1
    private var frames = 0L
    private var lastFlags = ""
    private var lastStillSet: Boolean? = null
    private var loggedHz = 0.0

    /** The refresh rate the frame counter gives since the first sample, once that is long enough to tell. */
    val refreshHz: Double?
        get() {
            val span = lastTimeNs - firstTimeNs
            return if (lastCounter >= 0 && span >= MIN_SPAN_NS) frames * 1e9 / span else null
        }

    /** Adds a status read at [timeNs]. */
    fun add(status: VgaStatus, timeNs: Long): String? {
        samples++
        if (status.underflow) underflowSamples++
        if (status.overflow) overflowSamples++
        if (lastCounter < 0) {
            firstTimeNs = timeNs
        } else {
            frames += StatusCounter.frameDelta(lastCounter, status.frameCounter)
        }
        lastCounter = status.frameCounter
        lastTimeNs = timeNs
        val changes = mutableListOf<String>()
        val flags = flags(status)
        if (flags != lastFlags) {
            changes += if (flags.isEmpty()) "line buffer flags clear" else "line buffer flags: $flags"
            lastFlags = flags
        }
        refreshHz?.let { hz ->
            if (abs(hz - loggedHz) >= LOG_STEP_HZ) {
                changes += "scan-out %.3f Hz".format(hz)
                loggedHz = hz
            }
        }
        return changes.joinToString("; ").ifEmpty { null }
    }

    /** Adds the status re-read after writing a status with flags set back to 0x8000. */
    fun afterClear(status: VgaStatus): String? {
        clears++
        val stillSet = status.underflow || status.overflow
        if (stillSet) stillSetAfterClear++
        if (stillSet == lastStillSet) return null
        lastStillSet = stillSet
        return if (stillSet) {
            "flags still set (${flags(status)}) after writing the status back"
        } else {
            "writing the status back cleared the flags"
        }
    }

    fun describe(): String {
        val rate = refreshHz?.let { "scan-out %.3f Hz".format(it) } ?: "scan-out measuring"
        return "$rate, $samples status samples: underflow $underflowSamples, overflow $overflowSamples, " +
            "still set after $stillSetAfterClear of $clears clears"
    }

    private fun flags(status: VgaStatus): String =
        listOfNotNull("underflow".takeIf { status.underflow }, "overflow".takeIf { status.overflow }).joinToString(" ")

    private companion object {
        // With one sample a second, ±1 frame is under 0.2% after this long.
        const val MIN_SPAN_NS = 10_000_000_000L
        const val LOG_STEP_HZ = 0.01
    }
}
