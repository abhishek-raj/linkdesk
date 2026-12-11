package dev.rajab.linkdesk.display

/** A monitor video mode. */
data class DisplayMode(val width: Int, val height: Int, val refreshHz: Int) {
    val pixels: Long get() = width.toLong() * height

    /** Compact form for storage, e.g. `1920x1080@60`; read back with [parse]. */
    fun serialize(): String = "${width}x$height@$refreshHz"

    companion object {
        private val FORMAT = Regex("""(\d+)x(\d+)@(\d+)""")

        fun parse(value: String): DisplayMode? {
            val (width, height, refreshHz) = FORMAT.matchEntire(value)?.destructured ?: return null
            return DisplayMode(width.toInt(), height.toInt(), refreshHz.toInt())
        }
    }
}
