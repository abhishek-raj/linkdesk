package dev.rajab.linkdesk.desk

import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.input.MouseSample
import org.junit.Assert.assertEquals
import org.junit.Test

class DeskPointerTest {
    private val screens = listOf("a" to FrameSize(1000, 500), "b" to FrameSize(2000, 1000))

    @Test
    fun startsInTheMiddleOfHomeAndStaysOnScreen() {
        val pointer = DeskPointer()
        assertEquals(PointerPosition("b", 1000f, 500f), pointer.move(0f, 0f, screens, home = "b", dragging = false))
        assertEquals(PointerPosition("b", 1999f, 0f), pointer.move(5000f, -5000f, screens, home = "b", dragging = false))
    }

    @Test
    fun crossesToTheNextScreenAtTheSameRelativeHeight() {
        val pointer = DeskPointer()
        pointer.move(0f, 0f, screens, home = "a", dragging = false) // (500, 250)
        val moved = pointer.move(600f, 0f, screens, home = "a", dragging = false)
        assertEquals(PointerPosition("b", 100f, 500f), moved)
    }

    @Test
    fun crossesBackToThePreviousScreen() {
        val pointer = DeskPointer()
        pointer.move(0f, 0f, screens, home = "b", dragging = false) // (1000, 500)
        val moved = pointer.move(-1100f, 0f, screens, home = "b", dragging = false)
        assertEquals(PointerPosition("a", 900f, 250f), moved)
    }

    @Test
    fun dragsStayOnTheirScreenAndOuterEdgesStop() {
        val pointer = DeskPointer()
        pointer.move(0f, 0f, screens, home = "a", dragging = false)
        assertEquals(PointerPosition("a", 999f, 250f), pointer.move(600f, 0f, screens, home = "a", dragging = true))
        assertEquals(PointerPosition("a", 0f, 250f), pointer.move(-5000f, 0f, screens, home = "a", dragging = false))
    }

    @Test
    fun goneScreenSendsThePointerHome() {
        val pointer = DeskPointer()
        pointer.move(0f, 0f, screens, home = "b", dragging = false)
        val moved = pointer.move(10f, 0f, screens.take(1), home = "a", dragging = false)
        assertEquals(PointerPosition("a", 510f, 250f), moved)
    }

    @Test
    fun aScreenThatShrankKeepsThePointerInsideWithoutCrossing() {
        val pointer = DeskPointer()
        pointer.move(5000f, 0f, screens, home = "b", dragging = false) // (1999, 500) on b
        val smaller = listOf("a" to FrameSize(1000, 500), "b" to FrameSize(1280, 720))
        assertEquals(PointerPosition("b", 1279f, 500f), pointer.move(0f, 0f, smaller, home = "b", dragging = false))
    }

    @Test
    fun readsAbsoluteMovementWhenThereIsNoRelative() {
        val pointer = DeskPointer()
        assertEquals(0f to 0f, pointer.delta(MouseSample(0f, 0f, 100f, 100f, 0)))
        assertEquals(5f to -3f, pointer.delta(MouseSample(0f, 0f, 105f, 97f, 0)))
        assertEquals(7f to 1f, pointer.delta(MouseSample(7f, 1f, 0f, 0f, 0, hasAbsolute = false)))
    }
}
