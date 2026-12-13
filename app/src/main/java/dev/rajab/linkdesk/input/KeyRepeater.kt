package dev.rajab.linkdesk.input

/**
 * Repeats the held key while input is captured. Android only auto-repeats keys it delivers to a
 * window, so a key the capture service consumes arrives once, however long it is held.
 *
 * Like Android, only the most recently pressed key repeats: any other key press stops it, and so
 * does any key release on the same keyboard (letting go of Shift must not keep repeating "A").
 * [T] is the pressed key's event, handed back to [onRepeat] with the repeat count (1, 2, ...).
 *
 * Not thread-safe; accessibility key callbacks all arrive on the main thread.
 */
class KeyRepeater<T>(
    private val scheduler: Scheduler,
    private val timeoutMs: () -> Long,
    private val delayMs: () -> Long,
    private val onRepeat: (event: T, repeatCount: Int) -> Unit,
) {
    interface Scheduler {
        fun schedule(delayMs: Long, task: Runnable)
        fun cancel(task: Runnable)
    }

    private class Held<T>(val deviceId: Int, val keyCode: Int, val event: T)

    private var held: Held<T>? = null
    private var repeatCount = 0
    private val tick = Runnable { repeatHeldKey() }

    /** A newly pressed key (not an auto-repeat). */
    fun onKeyDown(deviceId: Int, keyCode: Int, event: T, repeatable: Boolean) {
        stop()
        if (!repeatable) return
        held = Held(deviceId, keyCode, event)
        scheduler.schedule(timeoutMs(), tick)
    }

    fun onKeyUp(deviceId: Int) {
        if (held?.deviceId == deviceId) stop()
    }

    /** A keyboard that disconnects while a key is held never sends its release. */
    fun onDeviceRemoved(deviceId: Int) {
        if (held?.deviceId == deviceId) stop()
    }

    fun stop() {
        if (held == null) return
        held = null
        repeatCount = 0
        scheduler.cancel(tick)
    }

    private fun repeatHeldKey() {
        val key = held ?: return
        repeatCount++
        onRepeat(key.event, repeatCount)
        if (held === key) scheduler.schedule(delayMs(), tick)
    }
}
