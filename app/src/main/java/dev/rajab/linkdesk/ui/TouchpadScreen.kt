package dev.rajab.linkdesk.ui

import android.content.Context
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rajab.linkdesk.R
import dev.rajab.linkdesk.display.ContentSource
import dev.rajab.linkdesk.input.CaptureHotkey
import dev.rajab.linkdesk.input.KeyboardInputView
import dev.rajab.linkdesk.input.OnScreenKeyboard
import dev.rajab.linkdesk.input.StickyModifiers
import dev.rajab.linkdesk.input.TouchpadGestures
import kotlinx.coroutines.flow.StateFlow

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TouchpadScreen(
    touchpad: TouchpadGestures,
    keyboard: OnScreenKeyboard,
    inputAvailable: StateFlow<Boolean>,
    source: StateFlow<ContentSource?>,
    mouseConnected: Boolean,
    mouseCaptured: Boolean,
    onCaptureMouse: () -> Unit,
    onReleaseMouse: () -> Unit,
    createInputView: (Context) -> KeyboardInputView,
    onClose: () -> Unit,
) {
    val available by inputAvailable.collectAsStateWithLifecycle()
    val shown by source.collectAsStateWithLifecycle()
    var inputView by remember { mutableStateOf<KeyboardInputView?>(null) }
    val keyboardVisible = WindowInsets.isImeVisible

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.touchpad_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = { inputView?.let { toggleKeyboard(it, keyboardVisible) } }) {
                    Text(stringResource(if (keyboardVisible) R.string.action_hide_keyboard else R.string.action_show_keyboard))
                }
                TextButton(onClick = onClose) { Text(stringResource(R.string.action_close)) }
            }
            if (mouseConnected) MouseCaptureBar(mouseCaptured, onCaptureMouse, onReleaseMouse)
            Touchpad(
                touchpad = touchpad,
                status = when {
                    !available -> stringResource(R.string.touchpad_nothing_to_control)
                    shown == ContentSource.BROWSER -> stringResource(R.string.touchpad_controls_browser)
                    shown == ContentSource.PHONE -> stringResource(R.string.touchpad_controls_phone)
                    else -> stringResource(R.string.touchpad_controls_terminal)
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth().height(56.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MouseButton(stringResource(R.string.mouse_left), MotionEvent.BUTTON_PRIMARY, touchpad, Modifier.weight(1f))
                MouseButton(stringResource(R.string.mouse_right), MotionEvent.BUTTON_SECONDARY, touchpad, Modifier.weight(1f))
            }
            ExtraKeys(keyboard)
            // Where the phone's keyboard types; invisible, but it must be laid out to take focus.
            AndroidView(
                factory = { context -> createInputView(context).also { inputView = it } },
                modifier = Modifier.size(1.dp).alpha(0f),
            )
        }
    }
}

/** A physical mouse is connected: whether LinkDesk holds it, and a button to change that. */
@Composable
private fun MouseCaptureBar(captured: Boolean, onCapture: () -> Unit, onRelease: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(if (captured) R.string.mouse_captured else R.string.mouse_not_captured, CaptureHotkey.LABEL),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        if (captured) {
            OutlinedButton(onClick = onRelease) { Text(stringResource(R.string.action_release_mouse)) }
        } else {
            Button(onClick = onCapture) { Text(stringResource(R.string.action_capture_mouse)) }
        }
    }
}

private fun toggleKeyboard(view: KeyboardInputView, visible: Boolean) {
    val inputMethods = view.context.getSystemService(InputMethodManager::class.java)
    if (visible) {
        inputMethods.hideSoftInputFromWindow(view.windowToken, 0)
    } else {
        view.requestFocus()
        view.post { inputMethods.showSoftInput(view, 0) }
    }
}

@Composable
private fun Touchpad(touchpad: TouchpadGestures, status: String, modifier: Modifier) {
    DisposableEffect(touchpad) { onDispose { touchpad.onCancel(SystemClock.uptimeMillis()) } }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .pointerInput(touchpad) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        // A touch taken away, e.g. by the system back gesture, neither clicks nor ends a drag.
                        if (event.changes.any { it.isCancel() }) {
                            touchpad.onCancel(event.changes.first().uptimeMillis)
                            event.changes.forEach { it.consume() }
                            continue
                        }
                        for (change in event.changes) {
                            val x = change.position.x / density
                            val y = change.position.y / density
                            val id = change.id.value
                            val time = change.uptimeMillis
                            when {
                                change.changedToDownIgnoreConsumed() -> touchpad.onDown(id, x, y, time)
                                change.changedToUpIgnoreConsumed() -> touchpad.onUp(id, time)
                                change.pressed && change.position != change.previousPosition ->
                                    touchpad.onMove(id, x, y, time)
                            }
                            change.consume()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
            Text(status, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.touchpad_gestures),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * Whether this lift is really a cancel, e.g. a system back gesture taking the touch: Compose
 * reports a cancel as a lift that arrives already consumed.
 */
internal fun PointerInputChange.isCancel() = !pressed && previousPressed && isConsumed

// The mouse buttons and keys below act on the press; a cancelled press still releases what it
// pressed (waitForUpOrCancellation returns null then), so nothing stays held.
@Composable
private fun MouseButton(label: String, button: Int, touchpad: TouchpadGestures, modifier: Modifier) {
    var pressed by remember { mutableStateOf(false) }
    val view = LocalView.current
    Box(
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(12.dp))
            .background(if (pressed) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
            .pointerInput(touchpad) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    pressed = true
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    touchpad.setButton(button, pressed = true, timeMs = down.uptimeMillis)
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        pressed = false
                        touchpad.setButton(button, pressed = false, timeMs = SystemClock.uptimeMillis())
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) { Text(label) }
}

private sealed interface ExtraKey {
    data class Code(val label: String, val keyCode: Int) : ExtraKey

    data class Sticky(val label: String, val modifier: StickyModifiers.Modifier) : ExtraKey

    data object Fn : ExtraKey

    data object Gap : ExtraKey
}

// Arrow keys line up under each other, as on a keyboard.
private val MAIN_KEYS = listOf(
    listOf(
        ExtraKey.Code("ESC", KeyEvent.KEYCODE_ESCAPE),
        ExtraKey.Sticky("CTRL", StickyModifiers.Modifier.CTRL),
        ExtraKey.Sticky("ALT", StickyModifiers.Modifier.ALT),
        ExtraKey.Code("HOME", KeyEvent.KEYCODE_MOVE_HOME),
        ExtraKey.Code("↑", KeyEvent.KEYCODE_DPAD_UP),
        ExtraKey.Code("END", KeyEvent.KEYCODE_MOVE_END),
        ExtraKey.Code("PGUP", KeyEvent.KEYCODE_PAGE_UP),
    ),
    listOf(
        ExtraKey.Code("TAB", KeyEvent.KEYCODE_TAB),
        ExtraKey.Fn,
        ExtraKey.Gap,
        ExtraKey.Code("←", KeyEvent.KEYCODE_DPAD_LEFT),
        ExtraKey.Code("↓", KeyEvent.KEYCODE_DPAD_DOWN),
        ExtraKey.Code("→", KeyEvent.KEYCODE_DPAD_RIGHT),
        ExtraKey.Code("PGDN", KeyEvent.KEYCODE_PAGE_DOWN),
    ),
)

private val FUNCTION_KEYS = listOf(
    (1..6).map { ExtraKey.Code("F$it", KeyEvent.KEYCODE_F1 + it - 1) } + ExtraKey.Fn,
    (7..12).map { ExtraKey.Code("F$it", KeyEvent.KEYCODE_F1 + it - 1) } + ExtraKey.Gap,
)

@Composable
private fun ExtraKeys(keyboard: OnScreenKeyboard) {
    var functionKeys by rememberSaveable { mutableStateOf(false) }
    val modifierStates by keyboard.modifiers.states.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (row in if (functionKeys) FUNCTION_KEYS else MAIN_KEYS) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (key in row) {
                    val cell = Modifier.weight(1f).height(44.dp)
                    when (key) {
                        is ExtraKey.Code -> KeyCell(key.label, highlight = 0, cell) { down ->
                            if (down) keyboard.pressKey(key.keyCode) else keyboard.releaseKey(key.keyCode)
                        }
                        is ExtraKey.Sticky -> {
                            val highlight = when (modifierStates[key.modifier]) {
                                StickyModifiers.State.ONCE -> 1
                                StickyModifiers.State.LOCKED -> 2
                                else -> 0
                            }
                            KeyCell(key.label, highlight, cell) { down ->
                                if (down) keyboard.modifiers.tap(key.modifier, SystemClock.uptimeMillis())
                            }
                        }
                        ExtraKey.Fn -> KeyCell("FN", highlight = if (functionKeys) 1 else 0, cell) { down ->
                            if (down) functionKeys = !functionKeys
                        }
                        ExtraKey.Gap -> Spacer(cell)
                    }
                }
            }
        }
    }
}

/** A key that reports presses and releases; [highlight] 1 marks it active, 2 locked. */
@Composable
private fun KeyCell(label: String, highlight: Int, modifier: Modifier, onPress: (down: Boolean) -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    val view = LocalView.current
    val colors = MaterialTheme.colorScheme
    // The cell may show another key later (Fn); each press goes to the key shown when it began.
    val currentOnPress by rememberUpdatedState(onPress)
    val background = when {
        highlight == 2 -> colors.primary
        pressed || highlight == 1 -> colors.primaryContainer
        else -> colors.surfaceVariant
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(background)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    val press = currentOnPress
                    pressed = true
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    press(true)
                    // Also when the cell leaves the screen mid-press (Fn), so no key stays held.
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        pressed = false
                        press(false)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = if (highlight == 2) colors.onPrimary else colors.onSurfaceVariant,
        )
    }
}
