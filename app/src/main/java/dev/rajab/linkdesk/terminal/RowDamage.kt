package dev.rajab.linkdesk.terminal

/** Compares per-row signatures of two renders to find which rows of the grid changed. */
object RowDamage {
    /**
     * Contiguous bands of changed row indices, in order, or null when the whole grid must be
     * treated as changed (no previous render, or the grid size differs).
     */
    fun changedBands(previous: LongArray?, current: LongArray): List<IntRange>? {
        if (previous == null || previous.size != current.size) return null
        val bands = mutableListOf<IntRange>()
        var start = -1
        for (row in current.indices) {
            val changed = previous[row] != current[row]
            if (changed && start < 0) start = row
            if (!changed && start >= 0) {
                bands += start until row
                start = -1
            }
        }
        if (start >= 0) bands += start until current.size
        return bands
    }
}
