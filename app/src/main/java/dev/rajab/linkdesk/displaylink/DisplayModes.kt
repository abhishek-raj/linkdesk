package dev.rajab.linkdesk.displaylink

import dev.rajab.linkdesk.display.DisplayMode

data class DisplayModes(val preferred: DisplayMode, val supported: List<DisplayMode>) {

    /** Every distinct mode, largest and fastest first, for the user to pick from. */
    val all: List<DisplayMode>
        get() = (supported + preferred).distinct()
            .sortedWith(compareByDescending<DisplayMode> { it.pixels }.thenByDescending { it.refreshHz })

    /**
     * [requested] if the monitor supports it. Otherwise the monitor's preferred mode if it is at
     * most [maxPixels], or else the largest supported mode within that budget (higher refresh
     * rate on ties). Rendering and sending frames is done by the phone's CPU, so automatic 4K
     * output would be slow and make terminal text tiny.
     */
    fun choose(requested: DisplayMode? = null, maxPixels: Long = DEFAULT_MAX_PIXELS): DisplayMode {
        if (requested != null && requested in all) return requested
        if (preferred.pixels <= maxPixels) return preferred
        return supported
            .filter { it.pixels <= maxPixels && it.refreshHz >= MIN_REFRESH_HZ }
            .maxWithOrNull(compareBy<DisplayMode> { it.pixels }.thenBy { it.refreshHz })
            ?: preferred
    }

    companion object {
        const val DEFAULT_MAX_PIXELS = 2560L * 1440
        private const val MIN_REFRESH_HZ = 50

        /** Parses (width, height, refreshHz) triples: the preferred mode, then all supported modes. */
        fun parse(values: IntArray): DisplayModes? {
            if (values.size < 3 || values.size % 3 != 0) return null
            val modes = values.toList().chunked(3) { DisplayMode(it[0], it[1], it[2]) }
            return DisplayModes(modes.first(), modes.drop(1))
        }
    }
}
