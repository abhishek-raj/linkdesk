package dev.rajab.linkdesk.settings

import android.content.SharedPreferences
import androidx.core.content.edit
import dev.rajab.linkdesk.display.DisplayMode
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
            val monitorMode = settings.monitorMode
            if (monitorMode == null) remove(KEY_MONITOR_MODE) else putString(KEY_MONITOR_MODE, monitorMode.serialize())
            putBoolean(KEY_FULL_REDRAW, settings.fullRedraw)
            putBoolean(KEY_SAVE_BATTERY, settings.saveBattery)
            putBoolean(KEY_NATURAL_SCROLL, settings.naturalScroll)
        }
        _settings.value = settings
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
            monitorMode = preferences.getString(KEY_MONITOR_MODE, null)?.let(DisplayMode::parse),
            fullRedraw = preferences.getBoolean(KEY_FULL_REDRAW, defaults.fullRedraw),
            saveBattery = preferences.getBoolean(KEY_SAVE_BATTERY, defaults.saveBattery),
            naturalScroll = preferences.getBoolean(KEY_NATURAL_SCROLL, defaults.naturalScroll),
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
    }
}
