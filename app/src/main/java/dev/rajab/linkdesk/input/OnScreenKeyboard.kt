package dev.rajab.linkdesk.input

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.ViewConfiguration

/**
 * Sends the on-screen keyboard to what the monitor shows: text typed on the phone's keyboard,
 * the keys it sends, and the extra keys row. Ctrl and Alt from [modifiers] apply to the next
 * key. Main thread.
 */
class OnScreenKeyboard(private val router: InputRouter, val modifiers: StickyModifiers) {
    private val keyMap = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
    private val handler = Handler(Looper.getMainLooper())

    // Meta state applied to each held key's press, so its release matches.
    private val heldMeta = mutableMapOf<Int, Int>()

    private val repeater = KeyRepeater<KeyEvent>(
        scheduler = object : KeyRepeater.Scheduler {
            override fun schedule(delayMs: Long, task: Runnable) {
                handler.postDelayed(task, delayMs)
            }

            override fun cancel(task: Runnable) = handler.removeCallbacks(task)
        },
        timeoutMs = { ViewConfiguration.getKeyRepeatTimeout().toLong() },
        delayMs = { ViewConfiguration.getKeyRepeatDelay().toLong() },
    ) { event, repeatCount ->
        val flags = if (repeatCount == 1) event.flags or KeyEvent.FLAG_LONG_PRESS else event.flags
        router.onKey(KeyEvent.changeTimeRepeat(event, SystemClock.uptimeMillis(), repeatCount, flags))
    }

    /** Text committed by the phone's keyboard. */
    fun type(text: CharSequence) {
        for (typed in planTyping(text, ::keyFor)) {
            when (typed) {
                is Typed.Key -> {
                    val meta = typed.metaState or modifiers.consume()
                    router.onKey(keyEvent(KeyEvent.ACTION_DOWN, typed.keyCode, meta))
                    router.onKey(keyEvent(KeyEvent.ACTION_UP, typed.keyCode, meta))
                }
                is Typed.Text -> {
                    modifiers.consume()
                    router.onText(typed.text)
                }
            }
        }
    }

    /** A key event sent by the phone's keyboard, such as Backspace or Enter; it repeats keys itself. */
    fun sendFromKeyboard(event: KeyEvent) {
        if (KeyEvent.isModifierKey(event.keyCode)) return
        val meta = when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) {
                (event.metaState or modifiers.consume()).also { heldMeta[event.keyCode] = it }
            } else {
                heldMeta[event.keyCode] ?: event.metaState
            }
            KeyEvent.ACTION_UP -> heldMeta.remove(event.keyCode) ?: event.metaState
            else -> return
        }
        router.onKey(
            KeyEvent(
                event.downTime, event.eventTime, event.action, event.keyCode, event.repeatCount, meta,
                event.deviceId, event.scanCode, event.flags, event.source,
            ),
        )
    }

    /** An extra key pressed; it repeats while held, like a physical key. */
    fun pressKey(keyCode: Int) {
        val meta = modifiers.consume()
        heldMeta[keyCode] = meta
        val down = keyEvent(KeyEvent.ACTION_DOWN, keyCode, meta)
        router.onKey(down)
        repeater.onKeyDown(KeyCharacterMap.VIRTUAL_KEYBOARD, keyCode, down, repeatable = true)
    }

    fun releaseKey(keyCode: Int) {
        val meta = heldMeta.remove(keyCode) ?: return
        repeater.onKeyUp(KeyCharacterMap.VIRTUAL_KEYBOARD)
        router.onKey(keyEvent(KeyEvent.ACTION_UP, keyCode, meta))
    }

    /** Releases held extra keys, e.g. when the touchpad screen closes. */
    fun releaseAll() {
        repeater.stop()
        heldMeta.keys.toList().forEach(::releaseKey)
    }

    private fun keyFor(codePoint: Int): Typed.Key? {
        if (Character.isSupplementaryCodePoint(codePoint)) return null
        val events = keyMap.getEvents(charArrayOf(codePoint.toChar())) ?: return null
        val press = events.firstOrNull { it.action == KeyEvent.ACTION_DOWN && !KeyEvent.isModifierKey(it.keyCode) }
        return press?.let { Typed.Key(it.keyCode, it.metaState) }
    }

    private fun keyEvent(action: Int, keyCode: Int, metaState: Int): KeyEvent {
        val now = SystemClock.uptimeMillis()
        return KeyEvent(
            now, now, action, keyCode, 0, metaState, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
            KeyEvent.FLAG_SOFT_KEYBOARD, InputDevice.SOURCE_KEYBOARD,
        )
    }
}
