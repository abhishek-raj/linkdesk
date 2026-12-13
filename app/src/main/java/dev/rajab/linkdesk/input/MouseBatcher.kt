package dev.rajab.linkdesk.input

/**
 * Merges mouse samples that arrive faster than they can be processed. Consecutive samples with
 * the same buttons pressed are combined (movement and scrolling add up), so a click is never
 * lost or reordered while a burst of moves costs one update. Thread-safe.
 */
class MouseBatcher {
    private val pending = ArrayDeque<MouseSample>()

    /** Queues [sample]; returns true if the queue was empty, so the caller should schedule [drain]. */
    @Synchronized
    fun add(sample: MouseSample): Boolean {
        val wasEmpty = pending.isEmpty()
        val last = pending.lastOrNull()
        if (last != null && last.buttonState == sample.buttonState) {
            pending[pending.lastIndex] = merge(last, sample)
        } else {
            pending.addLast(sample)
        }
        return wasEmpty
    }

    @Synchronized
    fun drain(): List<MouseSample> = pending.toList().also { pending.clear() }

    private fun merge(earlier: MouseSample, later: MouseSample) = MouseSample(
        relativeX = earlier.relativeX + later.relativeX,
        relativeY = earlier.relativeY + later.relativeY,
        absoluteX = if (later.hasAbsolute) later.absoluteX else earlier.absoluteX,
        absoluteY = if (later.hasAbsolute) later.absoluteY else earlier.absoluteY,
        buttonState = later.buttonState,
        verticalScroll = earlier.verticalScroll + later.verticalScroll,
        // The oldest event time, so latency measurements include the merged wait.
        eventTimeMs = earlier.eventTimeMs,
        hasAbsolute = earlier.hasAbsolute || later.hasAbsolute,
    )
}
