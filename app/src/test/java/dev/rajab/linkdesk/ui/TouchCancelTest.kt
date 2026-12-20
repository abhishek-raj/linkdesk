package dev.rajab.linkdesk.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchCancelTest {
    private fun change(pressed: Boolean, previousPressed: Boolean, consumed: Boolean) = PointerInputChange(
        id = PointerId(1),
        uptimeMillis = 100,
        position = Offset(10f, 10f),
        pressed = pressed,
        previousUptimeMillis = 90,
        previousPosition = Offset(10f, 10f),
        previousPressed = previousPressed,
        isInitiallyConsumed = consumed,
    )

    @Test
    fun `a lift that arrives already consumed is a cancel, as when the back gesture takes the touch`() {
        assertTrue(change(pressed = false, previousPressed = true, consumed = true).isCancel())
    }

    @Test
    fun `a normal lift, a held finger or a move are not`() {
        assertFalse(change(pressed = false, previousPressed = true, consumed = false).isCancel())
        assertFalse(change(pressed = true, previousPressed = true, consumed = true).isCancel())
        assertFalse(change(pressed = true, previousPressed = false, consumed = true).isCancel())
    }
}
