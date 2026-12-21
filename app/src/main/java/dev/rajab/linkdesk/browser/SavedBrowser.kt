package dev.rajab.linkdesk.browser

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** A tab to restore: its address and title to show before it loads, and Gecko's saved state. */
data class SavedTab(val url: String, val title: String = "", val state: String? = null)

data class SavedWindow(val tabs: List<SavedTab>, val selected: Int = 0)

/** The browser's windows and tabs, saved so they come back when the browser starts again. */
data class SavedBrowser(val windows: List<SavedWindow>, val activeWindow: Int = 0) {
    fun toJson(): String = JSONObject()
        .put(KEY_VERSION, VERSION)
        .put(KEY_ACTIVE_WINDOW, activeWindow)
        .put(
            KEY_WINDOWS,
            JSONArray(
                windows.map { window ->
                    JSONObject()
                        .put(KEY_SELECTED, window.selected)
                        .put(
                            KEY_TABS,
                            JSONArray(
                                window.tabs.map { tab ->
                                    JSONObject().put(KEY_URL, tab.url).put(KEY_TITLE, tab.title).also { json ->
                                        if (tab.state != null) json.put(KEY_STATE, tab.state)
                                    }
                                },
                            ),
                        )
                },
            ),
        )
        .toString()

    companion object {
        /**
         * What to save of the browser's windows, in order: each window's tabs, or null for a
         * private one, which is never saved. The window at [focused] stays the active one; if it is
         * private, the next normal window after it (else the last). No normal windows: none saved.
         */
        fun of(windows: List<SavedWindow?>, focused: Int): SavedBrowser {
            val kept = windows.filterNotNull()
            val before = windows.take(focused.coerceAtLeast(0)).count { it != null }
            return SavedBrowser(kept, before.coerceAtMost((kept.size - 1).coerceAtLeast(0)))
        }

        private const val VERSION = 1
        private const val KEY_VERSION = "version"
        private const val KEY_ACTIVE_WINDOW = "activeWindow"
        private const val KEY_WINDOWS = "windows"
        private const val KEY_SELECTED = "selected"
        private const val KEY_TABS = "tabs"
        private const val KEY_URL = "url"
        private const val KEY_TITLE = "title"
        private const val KEY_STATE = "state"

        /**
         * Reads what [toJson] wrote. Windows without tabs are dropped and indexes kept in range;
         * returns null if nothing usable is left, e.g. for a damaged file.
         */
        fun fromJson(text: String): SavedBrowser? = try {
            val json = JSONObject(text)
            if (json.optInt(KEY_VERSION) != VERSION) {
                null
            } else {
                val windowsJson = json.getJSONArray(KEY_WINDOWS)
                val windows = (0 until windowsJson.length()).mapNotNull { w ->
                    val windowJson = windowsJson.getJSONObject(w)
                    val tabsJson = windowJson.getJSONArray(KEY_TABS)
                    val tabs = (0 until tabsJson.length()).map { t ->
                        val tab = tabsJson.getJSONObject(t)
                        SavedTab(
                            url = tab.getString(KEY_URL),
                            title = tab.optString(KEY_TITLE),
                            state = if (tab.has(KEY_STATE)) tab.getString(KEY_STATE) else null,
                        )
                    }
                    tabs.takeIf { it.isNotEmpty() }?.let {
                        SavedWindow(it, windowJson.optInt(KEY_SELECTED).coerceIn(0, it.lastIndex))
                    }
                }
                windows.takeIf { it.isNotEmpty() }?.let {
                    SavedBrowser(it, json.optInt(KEY_ACTIVE_WINDOW).coerceIn(0, it.lastIndex))
                }
            }
        } catch (_: JSONException) {
            null
        }
    }
}
