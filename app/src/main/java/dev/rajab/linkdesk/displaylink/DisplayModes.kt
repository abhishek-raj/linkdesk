package dev.rajab.linkdesk.displaylink

data class DisplayMode(val width: Int, val height: Int, val refreshHz: Int) {
    val pixels: Long get() = width.toLong() * height
}

data class DisplayModes(val preferred: DisplayMode, val supported: List<DisplayMode>) {

    /**
     * The monitor's preferred mode if it is at most [maxPixels], otherwise the largest supported
     * mode within that budget (higher refresh rate on ties). Rendering and sending frames is
     * done by the phone's CPU, so 4K output would be slow and make terminal text tiny.
     */
    fun choose(maxPixels: Long = DEFAULT_MAX_PIXELS): DisplayMode {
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
