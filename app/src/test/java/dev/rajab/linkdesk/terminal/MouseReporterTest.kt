package dev.rajab.linkdesk.terminal

import com.termux.terminal.TerminalEmulator
import dev.rajab.linkdesk.input.MouseButton
import dev.rajab.linkdesk.input.PointerAction
import org.junit.Assert.assertEquals
import org.junit.Test

class MouseReporterTest {
    private val tracking = MouseModes(trackingActive = true, alternateBuffer = true)
    private val shell = MouseModes(trackingActive = false, alternateBuffer = false)
    private val pager = MouseModes(trackingActive = false, alternateBuffer = true)
    private val cell = Cell(column = 5, row = 3)
    private val reporter = MouseReporter()

    @Test
    fun `clicks are reported only when the program tracks the mouse`() {
        assertEquals(
            listOf(MouseCommand.Report(TerminalEmulator.MOUSE_LEFT_BUTTON, cell, pressed = true)),
            reporter.translate(PointerAction.Pressed(MouseButton.PRIMARY), cell, tracking),
        )
        assertEquals(
            listOf(MouseCommand.Report(2, cell, pressed = false)),
            reporter.translate(PointerAction.Released(MouseButton.SECONDARY), cell, tracking),
        )
        assertEquals(emptyList<MouseCommand>(), reporter.translate(PointerAction.Pressed(MouseButton.PRIMARY), cell, shell))
    }

    @Test
    fun `left drag reports once per new cell`() {
        reporter.translate(PointerAction.Pressed(MouseButton.PRIMARY), cell, tracking)
        val sameCell = reporter.translate(PointerAction.Moved(1f, 1f), cell, tracking)
        val next = Cell(6, 3)
        val newCell = reporter.translate(PointerAction.Moved(2f, 1f), next, tracking)

        assertEquals(emptyList<MouseCommand>(), sameCell)
        assertEquals(listOf(MouseCommand.Report(TerminalEmulator.MOUSE_LEFT_BUTTON_MOVED, next, pressed = true)), newCell)
    }

    @Test
    fun `moving without a button held reports nothing`() {
        assertEquals(emptyList<MouseCommand>(), reporter.translate(PointerAction.Moved(1f, 1f), cell, tracking))
    }

    @Test
    fun `wheel depends on terminal mode`() {
        assertEquals(
            List(2) { MouseCommand.Report(TerminalEmulator.MOUSE_WHEELDOWN_BUTTON, cell, pressed = true) },
            reporter.translate(PointerAction.Scrolled(-2), cell, tracking),
        )
        assertEquals(listOf(MouseCommand.ArrowKeys(up = true, count = 3)), reporter.translate(PointerAction.Scrolled(1), cell, pager))
        assertEquals(listOf(MouseCommand.ScrollTranscript(rows = 3)), reporter.translate(PointerAction.Scrolled(1), cell, shell))
        assertEquals(listOf(MouseCommand.ScrollTranscript(rows = -6)), reporter.translate(PointerAction.Scrolled(-2), cell, shell))
    }
}
