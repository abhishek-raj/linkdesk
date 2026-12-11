package dev.rajab.linkdesk.ssh

import android.content.SharedPreferences
import androidx.core.content.edit

class PreferencesHostKeyStorage(private val preferences: SharedPreferences) : HostKeyStorage {
    override fun read(hostId: String): String? = preferences.getString(hostId, null)

    override fun write(hostId: String, value: String) = preferences.edit { putString(hostId, value) }

    override fun delete(hostId: String) = preferences.edit { remove(hostId) }
}
