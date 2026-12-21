package dev.rajab.linkdesk.desk

/**
 * What a monitor showed, as saved text: "terminal:2", "browser:0" (the browser window's place
 * among the windows, as window ids change between runs), "phone" (the phone's own screen, which
 * asks for permission again when restored) or "none".
 */
object SavedDeskItems {
    private const val NONE = "none"
    private const val PHONE = "phone"

    fun encode(item: DeskItem?, windowIds: List<Int>): String? = when (item) {
        null -> NONE
        is DeskItem.Terminal -> "terminal:${item.number}"
        is DeskItem.BrowserWindow -> windowIds.indexOf(item.id).takeIf { it >= 0 }?.let { "browser:$it" }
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
