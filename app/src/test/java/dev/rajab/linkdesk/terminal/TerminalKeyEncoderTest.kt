package dev.rajab.linkdesk.terminal

import android.view.KeyEvent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TerminalKeyEncoderTest {
    private val normal = KeyModes(cursorKeysApplication = false, keypadApplication = false)
    private val application = KeyModes(cursorKeysApplication = true, keypadApplication = true)

    private fun encode(key: KeyInput, modes: KeyModes = normal): String? =
        TerminalKeyEncoder.encode(key, modes)?.toString(Charsets.UTF_8)

    private fun char(c: Char, ctrl: Boolean = false, alt: Boolean = false) =
        KeyInput(KeyEvent.KEYCODE_UNKNOWN, c.code, ctrl = ctrl, alt = alt)

    @Test
    fun `printable characters are sent as UTF-8`() {
        assertArrayEquals("a".toByteArray(), TerminalKeyEncoder.encode(char('a'), normal))
        assertArrayEquals("é".toByteArray(Charsets.UTF_8), TerminalKeyEncoder.encode(char('é'), normal))
    }

    @Test
    fun `ctrl maps letters and punctuation to control characters`() {
        assertEquals("\u0003", encode(char('c', ctrl = true)))
        assertEquals("\u0003", encode(char('C', ctrl = true)))
        assertEquals("\u001b", encode(char('[', ctrl = true)))
        assertEquals("\u0000", encode(KeyInput(KeyEvent.KEYCODE_SPACE, ' '.code, ctrl = true)))
        assertEquals("\u001f", encode(char('/', ctrl = true)))
    }

    @Test
    fun `left alt prefixes escape`() {
        assertEquals("\u001bx", encode(char('x', alt = true)))
        assertEquals("\u001b\u0018", encode(char('x', ctrl = true, alt = true)))
    }

    @Test
    fun `special keys follow cursor and modifier modes`() {
        val up = KeyInput(KeyEvent.KEYCODE_DPAD_UP, 0)
        assertEquals("\u001b[A", encode(up))
        assertEquals("\u001bOA", encode(up, application))
        assertEquals("\u001b[1;5A", encode(up.copy(ctrl = true)))
        assertEquals("\r", encode(KeyInput(KeyEvent.KEYCODE_ENTER, '\n'.code)))
        assertEquals("\u007f", encode(KeyInput(KeyEvent.KEYCODE_DEL, 0)))
        assertEquals("\u001b[Z", encode(KeyInput(KeyEvent.KEYCODE_TAB, '\t'.code, shift = true)))
        assertEquals("\u001b[15~", encode(KeyInput(KeyEvent.KEYCODE_F5, 0)))
    }

    @Test
    fun `keys without terminal input produce nothing`() {
        assertNull(encode(KeyInput(KeyEvent.KEYCODE_SHIFT_LEFT, 0, shift = true)))
    }
}
