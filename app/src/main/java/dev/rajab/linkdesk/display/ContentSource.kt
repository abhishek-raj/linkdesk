package dev.rajab.linkdesk.display

import android.graphics.Bitmap
import android.graphics.Rect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the monitor and preview show. */
enum class ContentSource { TERMINAL, BROWSER }

/** Chooses which source's frames reach the outputs; the others keep running unseen. */
class SourceSwitch(private val outputs: FrameSink) {
    private val _active = MutableStateFlow(ContentSource.TERMINAL)
    val active: StateFlow<ContentSource> = _active.asStateFlow()

    fun select(source: ContentSource) {
        _active.value = source
    }

    /** The sink a source renders into; frames pass only while that source is selected. */
    fun sinkFor(source: ContentSource): FrameSink = FrameSink { frame: Bitmap, changed: List<Rect>? ->
        if (_active.value == source) outputs.onFrame(frame, changed)
    }
}
