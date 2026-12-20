package dev.rajab.linkdesk.browser

import dev.rajab.linkdesk.display.FrameRatePolicy
import dev.rajab.linkdesk.display.FrameSize
import org.mozilla.geckoview.GeckoRuntimeSettings
import java.io.File

/**
 * Makes pages treat the monitor as a desktop computer's screen instead of a phone's. Android
 * builds of Gecko otherwise report a touchscreen without hover, a phone-sized screen and dense
 * pixels, so sites switch to touch layouts, hide hover menus or zoom in.
 *
 * Applied once, when the browser engine starts.
 */
internal object DesktopProfile {
    private const val POINTER_FINE = 1 shl 1
    private const val POINTER_HOVER = 1 shl 2

    /** One CSS pixel per monitor pixel, as on a desktop at 100% scaling. */
    private const val DENSITY = 1.0f

    /**
     * Gecko preferences, which GeckoView only accepts through a config file. With
     * [severalVideos], videos in several windows play at once, as on a desktop; otherwise
     * starting one pauses the others, as Firefox on Android does.
     */
    fun prefs(frameRate: Int, severalVideos: Boolean = true): Map<String, Any> = linkedMapOf<String, Any>(
        // CSS `(pointer: fine)` and `(hover: hover)`: a mouse rather than a finger.
        "ui.primaryPointerCapabilities" to (POINTER_FINE or POINTER_HOVER),
        "ui.allPointerCapabilities" to (POINTER_FINE or POINTER_HOVER),
        // No touch events or touch points, which sites use to pick touch layouts.
        "dom.w3c_touch_events.enabled" to 0,
        "dom.maxtouchpoints.testing.value" to 0,
        // Pages lay out as wide as the window, as on a desktop, whatever their meta viewport
        // says; otherwise windows narrower than 980 CSS pixels get a 980-pixel-wide layout.
        "dom.meta-viewport.enabled" to false,
        // Scrollbars that stay visible instead of mobile overlay scrollbars.
        "ui.useOverlayScrollbars" to 0,
    ).apply {
        // How often Gecko draws, animations included; -1 follows the display.
        if (frameRate < FrameRatePolicy.NORMAL_FPS) put("layout.frame_rate", frameRate)
        if (severalVideos) put("media.audioFocus.management", false)
    }

    fun configYaml(frameRate: Int, severalVideos: Boolean = true): String = buildString {
        appendLine("prefs:")
        prefs(frameRate, severalVideos).forEach { (name, value) -> appendLine("  $name: $value") }
    }

    /**
     * [screen] is reported to pages as the screen size, Gecko draws at most [frameRate] times a
     * second, and [severalVideos] lets videos play at once; all stay fixed until the app restarts.
     */
    fun apply(
        builder: GeckoRuntimeSettings.Builder,
        configDir: File,
        screen: FrameSize,
        frameRate: Int,
        severalVideos: Boolean,
    ): GeckoRuntimeSettings.Builder {
        val config = File(configDir, "geckoview-config.yaml").apply { writeText(configYaml(frameRate, severalVideos)) }
        return builder
            .configFilePath(config.absolutePath)
            .displayDensityOverride(DENSITY)
            .screenSizeOverride(screen.width, screen.height)
            // Phone conveniences that feel like unwanted zooming on a monitor.
            .inputAutoZoomEnabled(false)
            .doubleTapZoomingEnabled(false)
            .fontInflation(false)
    }
}
