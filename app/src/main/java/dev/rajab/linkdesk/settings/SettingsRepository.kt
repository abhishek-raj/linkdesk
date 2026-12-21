package dev.rajab.linkdesk.settings

import android.content.SharedPreferences
import androidx.core.content.edit
import dev.rajab.linkdesk.display.DisplayMode
import dev.rajab.linkdesk.display.PointerSize
import dev.rajab.linkdesk.fl2000.Fl2000Options
import dev.rajab.linkdesk.fl2000.SyncPolarityChoice
import dev.rajab.linkdesk.terminal.TerminalFontChoice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsRepository(private val preferences: SharedPreferences) {
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<ConnectionSettings> = _settings.asStateFlow()

    fun save(settings: ConnectionSettings) {
        preferences.edit {
            putString(KEY_HOST, settings.host)
            putInt(KEY_PORT, settings.port)
            putString(KEY_USERNAME, settings.username)
            putInt(KEY_TEXT_SIZE, settings.textSizePx)
            putInt(KEY_OUTPUT_WIDTH, settings.outputWidthPx)
            putInt(KEY_OUTPUT_HEIGHT, settings.outputHeightPx)
            putBoolean(KEY_FULL_REDRAW, settings.fullRedraw)
            putBoolean(KEY_SAVE_BATTERY, settings.saveBattery)
            putBoolean(KEY_NATURAL_SCROLL, settings.naturalScroll)
            putBoolean(KEY_SEVERAL_VIDEOS, settings.severalVideos)
            putBoolean(KEY_SHOW_LINK_ADDRESSES, settings.showLinkAddresses)
            putString(KEY_POINTER_SIZE, settings.pointerSize.name)
            putString(KEY_TERMINAL_FONT, settings.terminalFont.name)
            putString(KEY_TERMINAL_FONT_FILE_NAME, settings.terminalFontFileName)
            putString(KEY_FRESCO_SYNC_POLARITY, settings.fresco.syncPolarity.name)
            putBoolean(KEY_FRESCO_PACE_FRAMES, settings.fresco.paceFrames)
            putBoolean(KEY_FRESCO_EXACT_CLOCKS, settings.fresco.exactClocks)
            putBoolean(KEY_FRESCO_READ_STATUS, settings.fresco.readStatus)
        }
        _settings.value = settings
    }

    /** The resolution earlier versions kept for "the monitor", until moved to a monitor's own. */
    var legacyMonitorMode: DisplayMode? = preferences.getString(KEY_MONITOR_MODE, null)?.let(DisplayMode::parse)
        private set

    fun clearLegacyMonitorMode() {
        legacyMonitorMode = null
        preferences.edit { remove(KEY_MONITOR_MODE) }
    }

    private fun load(): ConnectionSettings {
        val defaults = ConnectionSettings()
        return ConnectionSettings(
            host = preferences.getString(KEY_HOST, null) ?: defaults.host,
            port = preferences.getInt(KEY_PORT, defaults.port),
            username = preferences.getString(KEY_USERNAME, null) ?: defaults.username,
            textSizePx = preferences.getInt(KEY_TEXT_SIZE, defaults.textSizePx),
            outputWidthPx = preferences.getInt(KEY_OUTPUT_WIDTH, defaults.outputWidthPx),
            outputHeightPx = preferences.getInt(KEY_OUTPUT_HEIGHT, defaults.outputHeightPx),
            fullRedraw = preferences.getBoolean(KEY_FULL_REDRAW, defaults.fullRedraw),
            saveBattery = preferences.getBoolean(KEY_SAVE_BATTERY, defaults.saveBattery),
            naturalScroll = preferences.getBoolean(KEY_NATURAL_SCROLL, defaults.naturalScroll),
            severalVideos = preferences.getBoolean(KEY_SEVERAL_VIDEOS, defaults.severalVideos),
            showLinkAddresses = preferences.getBoolean(KEY_SHOW_LINK_ADDRESSES, defaults.showLinkAddresses),
            pointerSize = preferences.getString(KEY_POINTER_SIZE, null)
                ?.let { name -> PointerSize.entries.firstOrNull { it.name == name } }
                ?: defaults.pointerSize,
            terminalFont = preferences.getString(KEY_TERMINAL_FONT, null)
                ?.let { name -> TerminalFontChoice.entries.firstOrNull { it.name == name } }
                ?: defaults.terminalFont,
            terminalFontFileName = preferences.getString(KEY_TERMINAL_FONT_FILE_NAME, null),
            fresco = Fl2000Options(
                syncPolarity = preferences.getString(KEY_FRESCO_SYNC_POLARITY, null)
                    ?.let { name -> SyncPolarityChoice.entries.firstOrNull { it.name == name } }
                    ?: defaults.fresco.syncPolarity,
                paceFrames = preferences.getBoolean(KEY_FRESCO_PACE_FRAMES, defaults.fresco.paceFrames),
                exactClocks = preferences.getBoolean(KEY_FRESCO_EXACT_CLOCKS, defaults.fresco.exactClocks),
                readStatus = preferences.getBoolean(KEY_FRESCO_READ_STATUS, defaults.fresco.readStatus),
            ),
        )
    }

    private companion object {
        const val KEY_HOST = "host"
        const val KEY_PORT = "port"
        const val KEY_USERNAME = "username"
        const val KEY_TEXT_SIZE = "text_size_px"
        const val KEY_OUTPUT_WIDTH = "output_width_px"
        const val KEY_OUTPUT_HEIGHT = "output_height_px"
        const val KEY_MONITOR_MODE = "monitor_mode"
        const val KEY_FULL_REDRAW = "full_redraw"
        const val KEY_SAVE_BATTERY = "save_battery"
        const val KEY_NATURAL_SCROLL = "natural_scroll"
        const val KEY_SEVERAL_VIDEOS = "several_videos"
        const val KEY_SHOW_LINK_ADDRESSES = "show_link_addresses"
        const val KEY_POINTER_SIZE = "pointer_size"
        const val KEY_TERMINAL_FONT = "terminal_font"
        const val KEY_TERMINAL_FONT_FILE_NAME = "terminal_font_file_name"
        const val KEY_FRESCO_SYNC_POLARITY = "fresco_sync_polarity"
        const val KEY_FRESCO_PACE_FRAMES = "fresco_pace_frames"
        const val KEY_FRESCO_EXACT_CLOCKS = "fresco_exact_clocks"
        const val KEY_FRESCO_READ_STATUS = "fresco_read_status"
    }
}
