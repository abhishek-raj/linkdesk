package dev.rajab.linkdesk.input

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection

/**
 * An invisible view that the phone's keyboard types into, and that holds a captured physical
 * mouse. Like Termux's terminal, it asks for raw key input (no suggestions or composing) and
 * passes everything on to [keyboard] at once. Android sends captured mouse events to the focused
 * view, so the same view holds both.
 */
@SuppressLint("ViewConstructor")
class KeyboardInputView(
    context: Context,
    private val keyboard: OnScreenKeyboard,
    private val mouse: CapturedMouse,
    private val onMouseCaptureChanged: (Boolean) -> Unit,
) : View(context) {
    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    /** Takes the physical mouse, if the window has focus; Android releases it when focus goes. */
    fun captureMouse() {
        requestFocus()
        if (hasWindowFocus()) requestPointerCapture()
    }

    override fun onCapturedPointerEvent(event: MotionEvent): Boolean {
        mouse.onEvent(event)
        return true
    }

    override fun onPointerCaptureChange(hasCapture: Boolean) {
        super.onPointerCaptureChange(hasCapture)
        if (!hasCapture) mouse.onCaptureLost(SystemClock.uptimeMillis())
        onMouseCaptureChanged(hasCapture)
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_NULL
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return object : BaseInputConnection(this, true) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                super.commitText(text, newCursorPosition)
                sendEditable()
                return true
            }

            override fun finishComposingText(): Boolean {
                super.finishComposingText()
                sendEditable()
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                repeat(beforeLength) { tapKey(KeyEvent.KEYCODE_DEL) }
                repeat(afterLength) { tapKey(KeyEvent.KEYCODE_FORWARD_DEL) }
                return super.deleteSurroundingText(beforeLength, afterLength)
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                keyboard.sendFromKeyboard(event)
                return true
            }

            override fun performEditorAction(actionCode: Int): Boolean {
                tapKey(KeyEvent.KEYCODE_ENTER)
                return true
            }

            private fun tapKey(keyCode: Int) {
                keyboard.sendFromKeyboard(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
                keyboard.sendFromKeyboard(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            }

            private fun sendEditable() {
                val editable = editable ?: return
                if (editable.isEmpty()) return
                keyboard.type(editable.toString())
                editable.clear()
            }
        }
    }
}
