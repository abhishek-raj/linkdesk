package dev.rajab.linkdesk.display

/** How tall the pointer is drawn on monitors, in their pixels; every pointer shape scales with it. */
enum class PointerSize(val heightPx: Int) {
    SMALL(20),
    NORMAL(28),
    LARGE(40),
    EXTRA_LARGE(56),
}
