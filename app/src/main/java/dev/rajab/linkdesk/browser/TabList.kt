package dev.rajab.linkdesk.browser

/**
 * The tabs of one browser window, in order, with one selected (none only while empty).
 *
 * A tab opened from a link goes right after the tab that opened it, after any tabs that tab
 * opened just before, as in desktop browsers; other new tabs go at the end. Closing the selected
 * tab selects the one to its right, or to its left if it was the last.
 */
class TabList<T : Any> {
    private class Entry<T>(val tab: T, var opener: T?)

    private val entries = mutableListOf<Entry<T>>()

    var selectedIndex = -1
        private set

    val tabs: List<T> get() = entries.map { it.tab }
    val size: Int get() = entries.size
    val selected: T? get() = entries.getOrNull(selectedIndex)?.tab

    fun indexOf(tab: T): Int = entries.indexOfFirst { it.tab === tab }

    /** Adds [tab], selecting it if [select] or if it is the only tab; returns its index. */
    fun add(tab: T, opener: T? = null, select: Boolean = true, index: Int? = null): Int {
        val at = index?.coerceIn(0, entries.size) ?: insertionIndex(opener)
        entries.add(at, Entry(tab, opener))
        if (selectedIndex >= at) selectedIndex++
        if (select || selectedIndex < 0) selectedIndex = at
        return at
    }

    /** Removes [tab]; returns the index it had, or -1 if it was not here. */
    fun remove(tab: T): Int {
        val index = indexOf(tab)
        if (index < 0) return -1
        entries.removeAt(index)
        entries.forEach { if (it.opener === tab) it.opener = null }
        selectedIndex = when {
            entries.isEmpty() -> -1
            index < selectedIndex -> selectedIndex - 1
            index == selectedIndex -> index.coerceAtMost(entries.lastIndex)
            else -> selectedIndex
        }
        return index
    }

    fun select(index: Int) {
        require(index in entries.indices) { "No tab at $index of ${entries.size}" }
        selectedIndex = index
    }

    /** Selects the tab [offset] places away, wrapping around (Ctrl+Tab, Ctrl+Shift+Tab). */
    fun selectRelative(offset: Int) {
        if (entries.isEmpty()) return
        selectedIndex = Math.floorMod(selectedIndex + offset, entries.size)
    }

    /** Ctrl+1 to Ctrl+8 select that tab if it exists; Ctrl+9 selects the last. */
    fun selectNumber(number: Int) {
        if (entries.isEmpty()) return
        val index = if (number == 9) entries.lastIndex else number - 1
        if (index in entries.indices) selectedIndex = index
    }

    private fun insertionIndex(opener: T?): Int {
        val openerIndex = opener?.let(::indexOf) ?: -1
        if (openerIndex < 0) return entries.size
        var index = openerIndex + 1
        while (index < entries.size && entries[index].opener === opener) index++
        return index
    }
}
