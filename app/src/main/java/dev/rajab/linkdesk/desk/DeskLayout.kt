package dev.rajab.linkdesk.desk

/** Something a screen can show. Items keep running while no screen shows them. */
sealed interface DeskItem {
    data class Terminal(val number: Int) : DeskItem

    data class BrowserWindow(val id: Int) : DeskItem

    /** The phone's own screen, mirrored; only on a monitor, never in the phone's preview. */
    data object PhoneScreen : DeskItem
}

/**
 * Which item each screen shows, and which screen gets the keyboard. The screens are the
 * monitors, in order, or the phone's preview alone ([PHONE]) while there is no monitor. Each item
 * is on at most one screen; a screen may show nothing. Putting an item on a screen hides the one
 * that was there.
 */
class DeskLayout {
    var screens: List<String> = listOf(PHONE)
        private set

    var focused: String = PHONE
        private set

    private val shown = mutableMapOf<String, DeskItem>()

    val focusedItem: DeskItem? get() = shown[focused]

    fun itemOn(screen: String): DeskItem? = shown[screen]

    fun screenOf(item: DeskItem): String? = shown.entries.firstOrNull { it.value == item }?.key

    /**
     * The connected monitors are now [monitorIds], in order. Items on monitors that are gone are
     * hidden, except the focused one, which moves to the first screen if that shows nothing.
     */
    fun setMonitors(monitorIds: List<String>) {
        val newScreens = monitorIds.ifEmpty { listOf(PHONE) }
        if (newScreens == screens) return
        val focusedItem = focusedItem
        screens = newScreens
        shown.keys.retainAll(newScreens.toSet())
        if (focused !in newScreens) {
            focused = newScreens.first()
            if (focusedItem != null && focused !in shown && screenOf(focusedItem) == null &&
                !(focusedItem == DeskItem.PhoneScreen && focused == PHONE)
            ) {
                shown[focused] = focusedItem
            }
        }
    }

    /** Shows [item] on [screen], taking it off the screen it was on and hiding what [screen] showed. */
    fun show(item: DeskItem, screen: String = focused) {
        if (screen !in screens || (item == DeskItem.PhoneScreen && screen == PHONE)) return
        screenOf(item)?.let(shown::remove)
        shown[screen] = item
    }

    /** Takes [item] off its screen, which then shows nothing; returns that screen. */
    fun remove(item: DeskItem): String? = screenOf(item)?.also(shown::remove)

    /** Moves the keyboard to the screen [offset] places away, wrapping around. */
    fun moveFocus(offset: Int) {
        focused = neighbour(offset)
    }

    fun focus(screen: String) {
        if (screen in screens) focused = screen
    }

    /** Moves the focused screen's item to the screen [offset] places away; the keyboard follows it. */
    fun moveFocusedItem(offset: Int) {
        val item = focusedItem ?: return
        val target = neighbour(offset)
        if (target == focused) return
        show(item, target)
        focused = target
    }

    private fun neighbour(offset: Int): String {
        val index = screens.indexOf(focused).coerceAtLeast(0)
        return screens[Math.floorMod(index + offset, screens.size)]
    }

    companion object {
        /** The phone's preview, the only screen while no monitor is connected. */
        const val PHONE = "phone"
    }
}
