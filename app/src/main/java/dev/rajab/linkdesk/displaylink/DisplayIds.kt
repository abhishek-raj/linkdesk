package dev.rajab.linkdesk.displaylink

/**
 * DisplayLink display ids, such as "USB_6015-10096418^1": the adapter's USB product id (hex) and
 * serial number, then the output on that adapter. They stay the same across unplugging and
 * power cycles, so they also name monitors in saved settings.
 */
object DisplayIds {
    /** The adapter part of a display id: "USB_6015-10096418". */
    fun deviceOf(displayId: String): String = displayId.substringBefore('^')

    /** The output on the adapter, 0 for the first; 0 if the id has none. */
    fun outputOf(displayId: String): Int = displayId.substringAfter('^', "0").toIntOrNull() ?: 0

    /** Whether the display is on the adapter with USB serial number [serial]. */
    fun isOnAdapter(displayId: String, serial: String?): Boolean =
        !serial.isNullOrEmpty() && deviceOf(displayId).endsWith("-$serial")

    /** A stable order for monitors: by adapter, then by output. */
    val ORDER: Comparator<String> = compareBy<String> { deviceOf(it) }.thenBy { outputOf(it) }
}
