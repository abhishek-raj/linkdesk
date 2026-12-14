package dev.rajab.linkdesk.input

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Decides whether external keyboard and mouse input goes to what the monitor shows.
 *
 * Capture is active only while the user wants it, something can take input (a connected
 * terminal or an open browser page) and the accessibility service is running; it switches
 * off whenever input stops being available.
 */
class InputCaptureController(
    /** Whether what the monitor shows can take input. */
    val inputAvailable: StateFlow<Boolean>,
    scope: CoroutineScope,
) {
    private val requested = MutableStateFlow(false)
    private val _serviceConnected = MutableStateFlow(false)
    val serviceConnected: StateFlow<Boolean> = _serviceConnected.asStateFlow()

    val captureActive: StateFlow<Boolean> = combine(requested, _serviceConnected, inputAvailable) { wanted, service, input ->
        wanted && service && input
    }.stateIn(scope, SharingStarted.Eagerly, false)

    init {
        scope.launch {
            inputAvailable.collect { available -> if (!available) requested.value = false }
        }
    }

    fun setCaptureRequested(enabled: Boolean) {
        requested.value = enabled
    }

    fun toggleCapture() = requested.update { !it }

    /**
     * Set while another part of LinkDesk owns the capture hotkey, e.g. the touchpad screen while it
     * holds the mouse; returns true if it acted on the hotkey. Main thread.
     */
    var hotkeyOverride: (() -> Boolean)? = null

    fun onServiceConnectionChanged(connected: Boolean) {
        _serviceConnected.value = connected
        if (!connected) requested.value = false
    }
}
