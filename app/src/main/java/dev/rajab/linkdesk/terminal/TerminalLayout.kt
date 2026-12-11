package dev.rajab.linkdesk.terminal

import kotlin.math.floor

/** A 1-based terminal cell position, as used by xterm mouse reporting. */
data class Cell(val column: Int, val row: Int)

/**
 * Fits a character grid into a pixel frame and maps frame pixels back to cells.
 *
 * Any space left over after whole cells is unused at the right/bottom edge.
 */
data class TerminalLayout(
    val widthPx: Int,
    val heightPx: Int,
    val cellWidthPx: Float,
    val cellHeightPx: Int,
) {
    init {
        require(widthPx > 0 && heightPx > 0) { "Frame size must be positive: ${widthPx}x$heightPx" }
        require(cellWidthPx > 0f && cellHeightPx > 0) { "Cell size must be positive" }
    }

    val columns: Int = floor(widthPx / cellWidthPx).toInt().coerceAtLeast(1)
    val rows: Int = (heightPx / cellHeightPx).coerceAtLeast(1)

    fun cellAt(x: Float, y: Float): Cell = Cell(
        column = (floor(x / cellWidthPx).toInt() + 1).coerceIn(1, columns),
        row = (floor(y / cellHeightPx).toInt() + 1).coerceIn(1, rows),
    )
}
