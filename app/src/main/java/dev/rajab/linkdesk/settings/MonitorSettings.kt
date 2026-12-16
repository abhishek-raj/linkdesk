package dev.rajab.linkdesk.settings

import android.content.SharedPreferences
import androidx.core.content.edit
import dev.rajab.linkdesk.display.DisplayMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** The order and content of the monitors in one setup, by monitor key. */
data class SetupSettings(
    /** Monitors from left to right. */
    val order: List<String> = emptyList(),
    /** What each monitor showed last, as [dev.rajab.linkdesk.desk.SavedDeskItems] text. */
    val items: Map<String, String> = emptyMap(),
)

/**
 * What the user set for monitors. Monitors are named by their key (see
 * [dev.rajab.linkdesk.displaylink.MonitorIdentity]), so a monitor's resolution follows it from
 * port to port. Order and content belong to a setup, the set of monitors connected together:
 * the same set gets them back. A set not seen before takes them from the most recent setup that
 * had all of its monitors (e.g. one monitor of three unplugged), and otherwise starts afresh.
 */
data class MonitorSettings(
    /** Chosen modes by monitor; others get an automatic mode. */
    val modes: Map<String, DisplayMode> = emptyMap(),
    /** Setups by [setupKey], least recently used first. */
    val setups: Map<String, SetupSettings> = emptyMap(),
    /** Monitors switched off by the user, by monitor key. */
    val off: Set<String> = emptySet(),
) {
    fun setup(monitors: Collection<String>): SetupSettings {
        setups[setupKey(monitors)]?.let { return it }
        val wanted = monitors.toSet()
        val larger = setups.entries.lastOrNull { (key, _) -> key.split('|').toSet().containsAll(wanted) }?.value
            ?: return SetupSettings()
        return SetupSettings(larger.order.filter { it in wanted }, larger.items.filterKeys { it in wanted })
    }

    fun withSetup(monitors: Collection<String>, change: (SetupSettings) -> SetupSettings): MonitorSettings {
        if (monitors.isEmpty()) return this
        val key = setupKey(monitors)
        // A setup saved for the first time starts from what it was given (see setup()).
        val updated = change(setups[key] ?: setup(monitors))
        // Only the setups used last are kept.
        val others = setups.filterKeys { it != key }.entries.toList().takeLast(MAX_SETUPS - 1)
        return copy(setups = others.associate { it.key to it.value } + (key to updated))
    }

    companion object {
        const val MAX_SETUPS = 20

        fun setupKey(monitors: Collection<String>): String = monitors.sorted().joinToString("|")

        /** [monitors] ([key] to natural position pairs) arranged by [order], the rest after in natural order. */
        fun arrange(monitors: List<String>, order: List<String>): List<String> {
            val position = order.withIndex().associate { (index, key) -> key to index }
            return monitors.withIndex()
                .sortedWith(compareBy<IndexedValue<String>> { position[it.value] ?: Int.MAX_VALUE }.thenBy { it.index })
                .map { it.value }
        }

        /** [shown] (left to right) with [key] moved one place left ([offset] -1) or right (+1). */
        fun move(shown: List<String>, key: String, offset: Int): List<String> {
            val index = shown.indexOf(key)
            val target = index + offset
            if (index < 0 || target !in shown.indices) return shown
            return shown.toMutableList().apply { add(target, removeAt(index)) }
        }
    }
}

class MonitorSettingsStore(private val preferences: SharedPreferences) {
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<MonitorSettings> = _settings.asStateFlow()

    fun update(change: (MonitorSettings) -> MonitorSettings) {
        val current = _settings.value
        val updated = change(current)
        // Map equality ignores order, which records which setups were used last.
        if (updated == current && updated.setups.keys.toList() == current.setups.keys.toList()) return
        _settings.value = updated
        preferences.edit { putString(KEY, toJson(updated).toString()) }
    }

    private fun load(): MonitorSettings =
        runCatching { preferences.getString(KEY, null)?.let { fromJson(JSONObject(it)) } }.getOrNull() ?: MonitorSettings()

    private fun toJson(settings: MonitorSettings) = JSONObject()
        .put("modes", JSONObject(settings.modes.mapValues { it.value.serialize() }))
        .put("off", JSONArray(settings.off.toList()))
        // A list, to keep which setups were used last.
        .put(
            "setups",
            JSONArray(
                settings.setups.map { (key, setup) ->
                    JSONObject().put("key", key).put("order", JSONArray(setup.order)).put("items", JSONObject(setup.items))
                },
            ),
        )

    private fun fromJson(json: JSONObject): MonitorSettings {
        val modes = json.optJSONObject("modes")?.let { modes ->
            modes.keys().asSequence().mapNotNull { key -> DisplayMode.parse(modes.getString(key))?.let { key to it } }.toMap()
        }.orEmpty()
        val setups = json.optJSONArray("setups")?.let { setups ->
            (0 until setups.length()).associate { index ->
                val setup = setups.getJSONObject(index)
                val order = setup.optJSONArray("order")?.let { array -> List(array.length()) { array.getString(it) } }.orEmpty()
                val items = setup.optJSONObject("items")?.let { items ->
                    items.keys().asSequence().associateWith { items.getString(it) }
                }.orEmpty()
                setup.getString("key") to SetupSettings(order, items)
            }
        }.orEmpty()
        val off = json.optJSONArray("off")?.let { array -> List(array.length()) { array.getString(it) }.toSet() }.orEmpty()
        return MonitorSettings(modes, setups, off)
    }

    private companion object {
        const val KEY = "monitor_settings"
    }
}
