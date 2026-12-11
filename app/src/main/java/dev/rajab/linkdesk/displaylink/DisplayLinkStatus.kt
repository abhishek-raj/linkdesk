package dev.rajab.linkdesk.displaylink

/** Mirrors `dlsdk_status` in dlsdk.h; the order must match. */
enum class DisplayLinkStatus {
    SUCCESS,
    NOT_ENOUGH_SPACE,
    UNSUCCESSFUL,
    NO_DEVICE,
    NO_MONITOR,
    MONITOR_OFF,
    INVALID_HANDLE,
    INVALID_ARGS,
    TIMEOUT,
    NOT_IMPLEMENTED,
    BUSY,
    UNKNOWN,
    ;

    /** The display or adapter is gone, so the output must be set up again. */
    val displayLost: Boolean get() = this in LOST

    companion object {
        private val LOST = setOf(NO_DEVICE, NO_MONITOR, MONITOR_OFF, INVALID_HANDLE)

        fun of(code: Int): DisplayLinkStatus = entries.getOrNull(code) ?: UNKNOWN
    }
}
