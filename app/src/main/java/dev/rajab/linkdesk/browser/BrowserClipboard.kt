package dev.rajab.linkdesk.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock

/**
 * The text to paste in the browser. Android lets only the app on the phone's screen read the
 * clipboard, and LinkDesk is usually behind another app while the monitor is used, so LinkDesk
 * keeps the latest text itself: what was copied in its pages, or what was on the phone's
 * clipboard the last time LinkDesk was on screen. Writing the clipboard is always allowed, so
 * copies from the browser reach other apps too. Main thread.
 */
class BrowserClipboard(private val context: Context) {
    private val manager = context.getSystemService(ClipboardManager::class.java)

    var text: String? = null
        private set

    // The phone clipboard's own timestamp when last read, to notice new copies there.
    private var phoneClipTime = -1L

    /** Text copied in a page; the page already put it on the phone's clipboard. */
    fun onCopiedInPage(copied: String) {
        text = copied
        // Our own copy, so reading the phone's clipboard later does not count it as new.
        phoneClipTime = manager.primaryClipDescription?.timestamp ?: phoneClipTime
    }

    /** Copies [value] (e.g. a link address) to the phone's clipboard and for pasting here. */
    fun copy(value: String) {
        text = value
        runCatching { manager.setPrimaryClip(ClipData.newPlainText("LinkDesk", value)) }
        phoneClipTime = manager.primaryClipDescription?.timestamp ?: SystemClock.elapsedRealtime()
    }

    /**
     * Takes newer text from the phone's clipboard. Works only while LinkDesk is on the phone's
     * screen (Android returns nothing otherwise), e.g. when one of its screens gains focus.
     */
    fun refreshFromPhone() {
        val description = manager.primaryClipDescription ?: return
        if (description.timestamp == phoneClipTime) return
        val clip = manager.primaryClip ?: return
        val value = clip.getItemAt(0)?.coerceToText(context)?.toString()?.takeIf { it.isNotEmpty() } ?: return
        phoneClipTime = description.timestamp
        text = value
    }
}
