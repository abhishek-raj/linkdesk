package dev.rajab.linkdesk.terminal

import com.termux.terminal.TerminalEmulator
import dev.rajab.linkdesk.input.MouseButton
import dev.rajab.linkdesk.input.PointerAction
import kotlin.math.abs

/** Terminal state that decides what the mouse does. */
data class MouseModes(
    /** The remote program asked for mouse reports (e.g. Neovim with `mouse=a`). */
    val trackingActive: Boolean,
    /** A full-screen program owns the screen, so there is no scrollback to show. */
    val alternateBuffer: Boolean,
)

sealed interface MouseCommand {
    /** An xterm mouse report; [button] is one of [TerminalEmulator]'s `MOUSE_*` codes. */
    data class Report(val button: Int, val cell: Cell, val pressed: Boolean) : MouseCommand

    /** Wheel emulation for full-screen programs that do not track the mouse. */
    data class ArrowKeys(val up: Boolean, val count: Int) : MouseCommand

    /** Scrolls the local view of the scrollback; positive shows older output. */
    data class ScrollTranscript(val rows: Int) : MouseCommand
}

/**
 * Turns pointer actions into terminal behaviour, following Termux: mouse reports when the
 * program tracks the mouse, otherwise wheel scrolling of the scrollback or arrow keys.
 */
class MouseReporter {
    private val heldButtons = mutableSetOf<MouseButton>()
    private var lastDragCell: Cell? = null

    fun translate(action: PointerAction, cell: Cell, modes: MouseModes): List<MouseCommand> = when (action) {
        is PointerAction.Pressed -> {
            heldButtons += action.button
            lastDragCell = cell
            reportIf(modes.trackingActive, buttonCode(action.button), cell, pressed = true)
        }
        is PointerAction.Released -> {
            heldButtons -= action.button
            reportIf(modes.trackingActive, buttonCode(action.button), cell, pressed = false)
        }
        is PointerAction.Moved -> drag(cell, modes)
        is PointerAction.Scrolled -> scroll(action.steps, cell, modes)
    }

    private fun drag(cell: Cell, modes: MouseModes): List<MouseCommand> {
        // Termux's emulator only reports motion for the left button.
        if (!modes.trackingActive || MouseButton.PRIMARY !in heldButtons || cell == lastDragCell) return emptyList()
        lastDragCell = cell
        return listOf(MouseCommand.Report(TerminalEmulator.MOUSE_LEFT_BUTTON_MOVED, cell, pressed = true))
    }

    private fun scroll(steps: Int, cell: Cell, modes: MouseModes): List<MouseCommand> {
        val up = steps > 0
        val count = abs(steps) * LINES_PER_WHEEL_STEP
        return when {
            modes.trackingActive -> {
                val button = if (up) TerminalEmulator.MOUSE_WHEELUP_BUTTON else TerminalEmulator.MOUSE_WHEELDOWN_BUTTON
                List(abs(steps)) { MouseCommand.Report(button, cell, pressed = true) }
            }
            modes.alternateBuffer -> listOf(MouseCommand.ArrowKeys(up, count))
            else -> listOf(MouseCommand.ScrollTranscript(if (up) count else -count))
        }
    }

    private fun reportIf(enabled: Boolean, button: Int, cell: Cell, pressed: Boolean): List<MouseCommand> =
        if (enabled) listOf(MouseCommand.Report(button, cell, pressed)) else emptyList()

    private fun buttonCode(button: MouseButton): Int = when (button) {
        MouseButton.PRIMARY -> TerminalEmulator.MOUSE_LEFT_BUTTON
        MouseButton.TERTIARY -> MIDDLE_BUTTON
        MouseButton.SECONDARY -> RIGHT_BUTTON
    }

    private companion object {
        const val MIDDLE_BUTTON = 1
        const val RIGHT_BUTTON = 2
        const val LINES_PER_WHEEL_STEP = 3
    }
}
