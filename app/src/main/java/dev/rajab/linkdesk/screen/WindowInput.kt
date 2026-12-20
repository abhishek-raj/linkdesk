package dev.rajab.linkdesk.screen

import android.content.Context
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.View
import dev.rajab.linkdesk.display.CursorShape
import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.input.MouseSample
import dev.rajab.linkdesk.input.PointerAction
import dev.rajab.linkdesk.input.PointerTracker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where the pointer is on a window's screen, in screen pixels, and whether it is there at all (not on another monitor). */
data class WindowPointer(val x: Float, val y: Float, val shown: Boolean)

/**
 * Delivers the captured mouse and keyboard to the window shown on [screen], the way Android
 * delivers a real mouse and keyboard: button presses as touch events from a mouse, hover and the
 * wheel as generic motion events, and keys to the focused view. The window decides which of its
 * views gets each event, and which pointer icon shows: the page's (which Gecko sets on its view,
 * e.g. a hand over links) or another view's, as Android would for a real mouse. [screen] draws
 * the pointer in that shape.
 *
 * Threading: main thread.
 */
class WindowInput(private val screen: VirtualScreen, private val window: () -> View?) {
    private var pointer = PointerTracker(screen.size.width, screen.size.height)
    private var heldButtons = 0
    private var downTime = 0L

    // The keyboard's modifiers (Ctrl, Shift, Alt) now, which pages read on mouse events too,
    // e.g. for Ctrl+click and Shift+click.
    private var metaState = 0

    // Android's system pointer icons and their types, to tell which one a view asks for.
    private var systemIcons: List<Pair<PointerIcon, Int>>? = null

    /** Where the pointer is, in screen pixels. */
    val pointerX: Float get() = pointer.x
    val pointerY: Float get() = pointer.y

    private val _position = MutableStateFlow(WindowPointer(pointer.x, pointer.y, shown = false))

    /** Where the pointer is, and whether it is on this window's screen, e.g. for the link bubble. */
    val position: StateFlow<WindowPointer> = _position.asStateFlow()

    /** Key presses delivered, and how many the window handled. */
    var keysDelivered = 0
        private set
    var keysHandled = 0
        private set

    fun resize(size: FrameSize) {
        if (size.width == pointer.width && size.height == pointer.height) return
        release()
        // The pointer stays where it was, inside the new size.
        val (x, y) = pointer.x to pointer.y
        pointer = PointerTracker(size.width, size.height).apply { moveTo(x, y) }
        _position.value = _position.value.copy(x = pointer.x, y = pointer.y)
    }

    fun onMouse(sample: MouseSample) {
        for (action in pointer.process(sample)) {
            when (action) {
                is PointerAction.Moved -> {
                    screen.moveCursor(action.x, action.y)
                    _position.value = WindowPointer(action.x, action.y, shown = true)
                    dispatch(if (heldButtons == 0) MotionEvent.ACTION_HOVER_MOVE else MotionEvent.ACTION_MOVE)
                }
                is PointerAction.Pressed -> {
                    val first = heldButtons == 0
                    heldButtons = heldButtons or action.button.androidMask
                    if (first) {
                        downTime = SystemClock.uptimeMillis()
                        dispatch(MotionEvent.ACTION_DOWN)
                    } else {
                        dispatch(MotionEvent.ACTION_MOVE)
                    }
                }
                is PointerAction.Released -> {
                    heldButtons = heldButtons and action.button.androidMask.inv()
                    dispatch(if (heldButtons == 0) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE)
                }
                is PointerAction.Scrolled -> dispatch(MotionEvent.ACTION_SCROLL, action.steps.toFloat())
            }
        }
    }

    fun onKey(original: KeyEvent): Boolean {
        // The on-screen keyboard's sticky Ctrl and Alt apply to the next key only, not to clicks.
        if (original.flags and KeyEvent.FLAG_SOFT_KEYBOARD == 0) metaState = original.metaState
        val target = window() ?: return false
        // A copy: the accessibility service recycles the original once it returns, while views
        // such as GeckoView may still read it later.
        val handled = target.dispatchKeyEvent(KeyEvent(original))
        if (original.action == KeyEvent.ACTION_DOWN) {
            keysDelivered++
            if (handled) keysHandled++
        }
        return handled
    }

    /** Puts the pointer at ([x], [y]) and shows it, e.g. when it comes over from another screen. */
    fun warpTo(x: Float, y: Float) {
        pointer.moveTo(x, y)
        screen.moveCursor(pointer.x, pointer.y)
        _position.value = WindowPointer(pointer.x, pointer.y, shown = true)
        dispatch(if (heldButtons == 0) MotionEvent.ACTION_HOVER_MOVE else MotionEvent.ACTION_MOVE)
    }

    /** Hides the pointer, e.g. when it moves on to another screen. */
    fun hidePointer() {
        // The page is told the pointer left, as for a real mouse leaving a window, so hover
        // state (e.g. the link it shows the address of) is not left behind.
        if (heldButtons == 0 && _position.value.shown) dispatch(MotionEvent.ACTION_HOVER_EXIT)
        screen.hideCursor()
        _position.value = _position.value.copy(shown = false)
    }

    /** Releases held mouse buttons, e.g. when input capture stops mid-drag. */
    fun release() {
        // Modifier releases may not reach here once input stops being captured.
        metaState = 0
        pointer.releaseAll()
        if (heldButtons == 0) return
        heldButtons = 0
        dispatch(MotionEvent.ACTION_UP)
    }

    /** Works out the pointer's shape again, e.g. after the page changed it under a still pointer. */
    fun refreshCursor() {
        val target = window() ?: return
        val event = mouseEvent(MotionEvent.ACTION_HOVER_MOVE, 0f)
        resolveCursor(target, event)
        event.recycle()
    }

    private fun dispatch(action: Int, verticalScroll: Float = 0f) {
        val target = window() ?: return
        val event = mouseEvent(action, verticalScroll)
        // Android's input pipeline routes a mouse's button and drag actions as touch events, and
        // hover and wheel actions as generic motion events.
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> target.dispatchTouchEvent(event)
            else -> target.dispatchGenericMotionEvent(event)
        }
        resolveCursor(target, event)
        event.recycle()
    }

    /** Asks the window's views, as Android does for a real mouse, which icon shows at the pointer. */
    private fun resolveCursor(target: View, event: MotionEvent) {
        val icon = target.onResolvePointerIcon(event, 0)
        screen.setCursorShape(CursorShape.forAndroidType(icon?.let { typeOf(it, target.context) }))
    }

    /** [icon]'s type, if it is a system icon; PointerIcon has no public getter for it. */
    private fun typeOf(icon: PointerIcon, context: Context): Int? {
        val known = systemIcons ?: buildList {
            // Gecko makes its icons with the application's context, Android's views with their own.
            for (source in listOf(context.applicationContext, context)) {
                for (type in CursorShape.ANDROID_TYPES.keys) {
                    runCatching { PointerIcon.getSystemIcon(source, type) }.getOrNull()?.let { add(it to type) }
                }
            }
        }.also { systemIcons = it }
        return known.firstOrNull { it.first == icon }?.second
    }

    private fun mouseEvent(action: Int, verticalScroll: Float): MotionEvent {
        val now = SystemClock.uptimeMillis()
        val properties = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        }
        val coords = MotionEvent.PointerCoords().apply {
            x = pointer.x
            y = pointer.y
            pressure = if (heldButtons != 0) 1f else 0f
            setAxisValue(MotionEvent.AXIS_VSCROLL, verticalScroll)
        }
        val gestureStart = if (heldButtons != 0 || action == MotionEvent.ACTION_UP) downTime else now
        return MotionEvent.obtain(
            gestureStart, now, action, 1, arrayOf(properties), arrayOf(coords),
            metaState, heldButtons, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0,
        )
    }
}
