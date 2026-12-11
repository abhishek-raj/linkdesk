package dev.rajab.linkdesk.input

import dev.rajab.linkdesk.session.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Decides whether external keyboard and mouse input goes to the remote terminal.
 *
 * Capture is active only while the user wants it, a session is connected and the
 * accessibility service is running; it switches off whenever the session ends.
 */
class InputCaptureController(sessionState: StateFlow<SessionState>, scope: CoroutineScope) {
    private val requested = MutableStateFlow(false)
    private val _serviceConnected = MutableStateFlow(false)
    val serviceConnected: StateFlow<Boolean> = _serviceConnected.asStateFlow()

    val sessionConnected: StateFlow<Boolean> = sessionState
        .map { it is SessionState.Connected }
        .stateIn(scope, SharingStarted.Eagerly, false)

    val captureActive: StateFlow<Boolean> = combine(requested, _serviceConnected, sessionConnected) { wanted, service, session ->
        wanted && service && session
    }.stateIn(scope, SharingStarted.Eagerly, false)

    init {
        scope.launch {
            sessionConnected.collect { connected -> if (!connected) requested.value = false }
        }
    }

    fun setCaptureRequested(enabled: Boolean) {
        requested.value = enabled
    }

    fun toggleCapture() = requested.update { !it }

    fun onServiceConnectionChanged(connected: Boolean) {
        _serviceConnected.value = connected
        if (!connected) requested.value = false
    }
}
