package dev.rajab.linkdesk.input

import android.view.KeyEvent
import dev.rajab.linkdesk.input.StickyModifiers.Modifier
import dev.rajab.linkdesk.input.StickyModifiers.State
import org.junit.Assert.assertEquals
import org.junit.Test

class OnScreenKeysTest {
    private val modifiers = StickyModifiers(doubleTapMs = 400)

    @Test
    fun `a tapped modifier applies to the next key only`() {
        modifiers.tap(Modifier.CTRL, timeMs = 0)

        assertEquals(Modifier.CTRL.metaState, modifiers.consume())
        assertEquals(0, modifiers.consume())
    }

    @Test
    fun `a quick second tap locks the modifier until tapped again`() {
        modifiers.tap(Modifier.ALT, timeMs = 0)
        modifiers.tap(Modifier.ALT, timeMs = 300)

        assertEquals(Modifier.ALT.metaState, modifiers.consume())
        assertEquals(Modifier.ALT.metaState, modifiers.consume())
        modifiers.tap(Modifier.ALT, timeMs = 5000)
        assertEquals(State.OFF, modifiers.states.value[Modifier.ALT])
    }

    @Test
    fun `a slow second tap turns a one-shot modifier off`() {
        modifiers.tap(Modifier.CTRL, timeMs = 0)
        modifiers.tap(Modifier.CTRL, timeMs = 1000)

        assertEquals(0, modifiers.consume())
    }

    @Test
    fun `typed text becomes key presses, with newlines as Enter and the rest as text`() {
        val keys = mapOf('a'.code to Typed.Key(KeyEvent.KEYCODE_A), 'B'.code to Typed.Key(KeyEvent.KEYCODE_B, KeyEvent.META_SHIFT_ON))

        val plan = planTyping("aB\nä😀a") { keys[it] }

        assertEquals(
            listOf(
                Typed.Key(KeyEvent.KEYCODE_A),
                Typed.Key(KeyEvent.KEYCODE_B, KeyEvent.META_SHIFT_ON),
                Typed.Key(KeyEvent.KEYCODE_ENTER),
                Typed.Text("ä😀"),
                Typed.Key(KeyEvent.KEYCODE_A),
            ),
            plan,
        )
    }
}
