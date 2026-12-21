package dev.rajab.linkdesk.desk

/**
 * What a monitor showed, as saved text: "terminal:2", "browser:0" (the browser window's place
 * among the windows, as window ids change between runs), "phone" (the phone's own screen, which
 * asks for permission again when restored) or "none". A private browser window is saved as
 * "none": it is never restored, and nothing about it is kept.
 */
object SavedDeskItems {
    private const val NONE = "none"
    private const val PHONE = "phone"

    /**
     * [item] as saved text; [windowIds] are the saved (normal) browser windows in order, and
     * [privateWindowIds] the private ones. Null if [item] cannot be saved.
     */
    fun encode(item: DeskItem?, windowIds: List<Int>, privateWindowIds: Set<Int> = emptySet()): String? = when (item) {
        null -> NONE
        is DeskItem.Terminal -> "terminal:${item.number}"
        is DeskItem.BrowserWindow -> if (item.id in privateWindowIds) {
            NONE
        } else {
            windowIds.indexOf(item.id).takeIf { it >= 0 }?.let { "browser:$it" }
        }
        DeskItem.PhoneScreen -> PHONE
    }

    /** What to restore. */
    sealed interface Restore {
        /** Show nothing there. */
        data object Nothing : Restore

        data class Item(val item: DeskItem) : Restore

        /** The browser window at [index], once the browser runs. */
        data class BrowserWindow(val index: Int) : Restore
    }

    /**
     * The window a saved "browser:[index]" means among [windows]: saved indexes count only the
     * windows that are saved, so private ones ([isPrivate]) are skipped, never shown in their place.
     */
    fun <W> savedWindow(windows: List<W>, index: Int, isPrivate: (W) -> Boolean): W? =
        windows.filterNot(isPrivate).getOrNull(index)

    /** The item [text] names, or null if it no longer exists or the text is not understood. */
    fun decode(text: String, terminalNumbers: Collection<Int>): Restore? {
        if (text == NONE) return Restore.Nothing
        if (text == PHONE) return Restore.Item(DeskItem.PhoneScreen)
        val (kind, value) = text.split(':', limit = 2).takeIf { it.size == 2 } ?: return null
        val number = value.toIntOrNull() ?: return null
        return when (kind) {
            "terminal" -> if (number in terminalNumbers) Restore.Item(DeskItem.Terminal(number)) else null
            "browser" -> if (number >= 0) Restore.BrowserWindow(number) else null
            else -> null
        }
    }
}
