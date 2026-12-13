package dev.rajab.linkdesk.input

import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The on-screen keyboard's Ctrl and Alt keys, sticky like Termux's: a tap applies the modifier
 * to the next key, a quick second tap locks it until tapped again. Main thread.
 */
class StickyModifiers(private val doubleTapMs: Long = 400) {
    enum class Modifier(val metaState: Int) {
        CTRL(KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON),
        ALT(KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON),
    }

    enum class State { OFF, ONCE, LOCKED }

    private val _states = MutableStateFlow(Modifier.entries.associateWith { State.OFF })
    val states: StateFlow<Map<Modifier, State>> = _states.asStateFlow()
    private val lastTapMs = mutableMapOf<Modifier, Long>()

    fun tap(modifier: Modifier, timeMs: Long) {
        val quickSecondTap = lastTapMs[modifier]?.let { timeMs - it <= doubleTapMs } == true
        lastTapMs[modifier] = timeMs
        _states.update { states ->
            val next = when (states.getValue(modifier)) {
                State.OFF -> State.ONCE
                State.ONCE -> if (quickSecondTap) State.LOCKED else State.OFF
                State.LOCKED -> State.OFF
            }
            states + (modifier to next)
        }
    }

    /** The meta state for the next key; one-shot modifiers are used up. */
    fun consume(): Int {
        val current = _states.value
        _states.value = current.mapValues { (_, state) -> if (state == State.ONCE) State.OFF else state }
        return current.filterValues { it != State.OFF }.keys.fold(0) { meta, modifier -> meta or modifier.metaState }
    }
}

/** What the on-screen keyboard sends for typed text: key presses where a key exists, else text. */
sealed interface Typed {
    data class Key(val keyCode: Int, val metaState: Int = 0) : Typed

    data class Text(val text: String) : Typed
}

/**
 * Splits [text] into key presses, using [keyFor] (the key and meta state that type a code point,
 * or null) and plain text for the rest, such as emoji. A newline is the Enter key.
 */
fun planTyping(text: CharSequence, keyFor: (codePoint: Int) -> Typed.Key?): List<Typed> {
    val plan = mutableListOf<Typed>()
    val pendingText = StringBuilder()
    fun flushText() {
        if (pendingText.isEmpty()) return
        plan += Typed.Text(pendingText.toString())
        pendingText.clear()
    }
    text.codePoints().forEach { codePoint ->
        val key = if (codePoint == '\n'.code) Typed.Key(KeyEvent.KEYCODE_ENTER) else keyFor(codePoint)
        if (key == null) {
            pendingText.appendCodePoint(codePoint)
        } else {
            flushText()
            plan += key
        }
    }
    flushText()
    return plan
}
