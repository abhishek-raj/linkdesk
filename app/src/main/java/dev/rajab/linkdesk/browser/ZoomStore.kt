package dev.rajab.linkdesk.browser

import android.content.Context
import androidx.core.content.edit

/** Each site's page zoom, kept across restarts. */
internal class ZoomStore(context: Context) {
    private val preferences = context.getSharedPreferences("browser-zoom", Context.MODE_PRIVATE)

    fun zoomFor(site: String): Float = preferences.getFloat(site, 1f)

    fun setZoom(site: String, zoom: Float) = preferences.edit {
        if (zoom == 1f) remove(site) else putFloat(site, zoom)
    }
}
