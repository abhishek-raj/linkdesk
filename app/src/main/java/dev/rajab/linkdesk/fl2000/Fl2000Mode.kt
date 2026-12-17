package dev.rajab.linkdesk.fl2000

import dev.rajab.linkdesk.display.DisplayMode
import kotlin.math.abs
import kotlin.math.roundToInt

/** How pixels are laid out on the wire. RGB24 is B, G, R bytes; RGB565 is a little-endian word. */
enum class PixelFormat(val bytesPerPixel: Int) {
    RGB24(3),
    RGB565(2),
}

/**
 * A video mode as the FL2000 timing generator wants it: active size, porches and sync widths in
 * pixels and lines, and the PLL register value that gives its pixel clock.
 */
data class Fl2000Mode(
    val width: Int,
    val height: Int,
    val hFront: Int,
    val hSync: Int,
    val hBack: Int,
    val vFront: Int,
    val vSync: Int,
    val vBack: Int,
    val pll: Int,
    /** The CEA-861 video code for the HDMI AVI InfoFrame; 0 for PC-only modes. */
    val vic: Int = 0,
) {
    val hTotal: Int get() = width + hFront + hSync + hBack
    val vTotal: Int get() = height + vFront + vSync + vBack

    // Registers 0x8008, 0x800C, 0x8010 and 0x8014.
    val hTiming1: Int get() = (width shl 16) or hTotal
    val hTiming2: Int get() = (hSync shl 16) or (hSync + hBack + 1)
    val vTiming1: Int get() = (height shl 16) or vTotal
    val vTiming2: Int get() {
        val start = vSync + vBack + 1
        return (start shl 20) or (vSync shl 16) or start
    }

    val pixelClockHz: Double get() = Pll.frequencyHz(pll)

    /** The refresh rate the PLL formula gives; the real one differs slightly (see the frame counter). */
    val refreshHz: Double get() = pixelClockHz / (hTotal.toLong() * vTotal)

    fun frameBytes(format: PixelFormat): Int = width * height * format.bytesPerPixel

    fun bytesPerSecond(format: PixelFormat): Double = frameBytes(format) * refreshHz

    /** The same mode with CEA-861 porches, which HDMI dongles use (the VGA table moves some front porch). */
    fun forHdmi(): Fl2000Mode = when {
        width == 640 && height == 480 -> copy(hFront = 16, hBack = 48, vFront = 10, vBack = 33)
        width == 1280 && height == 720 -> copy(vFront = 5, vBack = 20)
        else -> this
    }

    /** How LinkDesk's settings and UI name it; every table mode is 60 Hz. */
    val displayMode: DisplayMode get() = DisplayMode(width, height, 60)

    override fun toString(): String = "${width}x$height@60"

    companion object {
        val VGA_640x480 = Fl2000Mode(640, 480, 24, 96, 40, 18, 2, 25, 0x003F6119, vic = 1)
        val SVGA_800x600 = Fl2000Mode(800, 600, 40, 128, 88, 1, 4, 23, 0x00080102)
        val XGA_1024x768 = Fl2000Mode(1024, 768, 24, 136, 160, 3, 6, 29, 0x000D2102)
        val HD_1280x720 = Fl2000Mode(1280, 720, 110, 40, 220, 0, 5, 25, 0x00346107, vic = 4)
        val SXGA_1280x1024 = Fl2000Mode(1280, 1024, 48, 112, 248, 1, 3, 38, 0x00616109)
        val WXGA_1366x768 = Fl2000Mode(1366, 768, 70, 143, 213, 3, 3, 24, 0x00676206)
        val HDP_1600x900 = Fl2000Mode(1600, 900, 24, 80, 96, 1, 3, 96, 0x00616109)
        val FHD_1920x1080 = Fl2000Mode(1920, 1080, 88, 44, 148, 4, 5, 36, 0x00596106, vic = 16)

        /** The 60 Hz modes from the protocol notes' table, with their known-good PLL values. */
        val TABLE = listOf(
            VGA_640x480, SVGA_800x600, XGA_1024x768, HD_1280x720,
            SXGA_1280x1024, WXGA_1366x768, HDP_1600x900, FHD_1920x1080,
        )

        // Above this, RGB24 overran or underran on real hardware; RGB565 is used instead.
        private const val RGB24_LIMIT_BYTES_PER_SECOND = 220e6

        /** The wire format for [mode]: RGB24 if it fits comfortably on USB 3, else RGB565. */
        fun formatFor(mode: Fl2000Mode, superSpeed: Boolean): PixelFormat =
            if (superSpeed && mode.bytesPerSecond(PixelFormat.RGB24) <= RGB24_LIMIT_BYTES_PER_SECOND) {
                PixelFormat.RGB24
            } else {
                PixelFormat.RGB565
            }

        /**
         * The modes LinkDesk offers for a monitor whose EDID offers [edid] (null if unreadable):
         * the table's modes it offers, or all of them if unknown; at least 640x480, which every
         * monitor shows. Only 640x480 fits through USB 2.
         */
        fun offered(edid: EdidModes?, superSpeed: Boolean): List<Fl2000Mode> = when {
            !superSpeed -> listOf(VGA_640x480)
            edid == null -> TABLE
            else -> TABLE.filter { edid.offers(it.width, it.height) }.ifEmpty { listOf(VGA_640x480) }
        }

        /**
         * [requested] if it is [offered]; else the largest offered mode up to 1920x1080, or, for a
         * monitor whose EDID could not be read ([known] false), 1024x768 if offered, which most
         * VGA monitors show.
         */
        fun choose(offered: List<Fl2000Mode>, requested: DisplayMode?, known: Boolean = true): Fl2000Mode {
            requested?.let { wanted -> offered.firstOrNull { it.displayMode == wanted }?.let { return it } }
            if (!known && XGA_1024x768 in offered) return XGA_1024x768
            return offered.filter { it.width <= 1920 && it.height <= 1080 }
                .maxByOrNull { it.width.toLong() * it.height }
                ?: offered.minBy { it.width.toLong() * it.height }
        }

        /**
         * The modes the adapter test tries, given which modes the monitor [offers]: 640x480 on
         * USB 2; on USB 3, 1280x720 (else 1920x1080, else 640x480) and then 1920x1080 too.
         */
        fun testPlan(superSpeed: Boolean, offers: (Fl2000Mode) -> Boolean): List<Fl2000Mode> {
            if (!superSpeed) return listOf(VGA_640x480)
            val first = listOf(HD_1280x720, FHD_1920x1080).firstOrNull(offers) ?: VGA_640x480
            return if (first != FHD_1920x1080 && offers(FHD_1920x1080)) listOf(first, FHD_1920x1080) else listOf(first)
        }
    }
}

/**
 * The pixel clock PLL (register 0x802C): VCO = 10 MHz × M / P, pixel clock = VCO / D, plus a
 * VCO band field.
 */
object Pll {
    private const val REFERENCE_MHZ = 10.0
    private const val VCO_MIN_MHZ = 62.5
    private const val VCO_MAX_MHZ = 1000.0

    fun multiplier(reg: Int): Int = (reg shr 16) and 0xFF
    fun prescaler(reg: Int): Int = (reg shr 8) and 0x3
    fun divider(reg: Int): Int = reg and 0xFF
    fun band(reg: Int): Int = (reg shr 13) and 0x3

    fun vcoMhz(reg: Int): Double = REFERENCE_MHZ * multiplier(reg) / prescaler(reg)

    fun frequencyHz(reg: Int): Double = vcoMhz(reg) / divider(reg) * 1e6

    /** The band field for a VCO frequency. */
    fun bandFor(vcoMhz: Double): Int = when {
        vcoMhz < 125 -> 0
        vcoMhz < 250 -> 1
        vcoMhz < 500 -> 2
        else -> 3
    }

    fun encode(m: Int, p: Int, d: Int): Int =
        (m shl 16) or (bandFor(REFERENCE_MHZ * m / p) shl 13) or (p shl 8) or d

    /**
     * The register value closest to [targetHz]. Prefers no prescaler (less phase noise), then the
     * smallest multiplier. Table modes should use their table values instead.
     */
    fun synthesize(targetHz: Double): Int {
        val target = targetHz / 1e6
        var best = 0
        var bestP = 0
        var bestM = 0
        var bestError = Double.MAX_VALUE
        for (p in 1..3) {
            for (d in 1..255) {
                val m = (target * p * d / REFERENCE_MHZ).roundToInt()
                if (m !in 1..255) continue
                val vco = REFERENCE_MHZ * m / p
                if (vco < VCO_MIN_MHZ || vco > VCO_MAX_MHZ) continue
                val error = abs(vco / d - target)
                val tie = abs(error - bestError) <= 1e-9
                // p only grows, so a tie with a larger p never wins.
                if ((!tie && error < bestError) || (tie && p == bestP && m < bestM)) {
                    best = encode(m, p, d)
                    bestP = p
                    bestM = m
                    bestError = error
                }
            }
        }
        return best
    }
}
