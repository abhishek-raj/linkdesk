package dev.rajab.linkdesk.displaylink

import android.graphics.Bitmap
import androidx.annotation.Keep

/**
 * JNI bindings to DisplayLink Direct (app/src/main/cpp). The native library exists only in
 * builds made after scripts/fetch-displaylink-sdk.sh; check [available] before any other call.
 */
internal object DisplayLinkNative {
    val available: Boolean = runCatching { System.loadLibrary("linkdesk_displaylink") }.isSuccess

    // dlsdk_hotplug_event values.
    const val HOTPLUG_DEVICE_ARRIVED = 0
    const val HOTPLUG_DEVICE_REMOVED = 1
    const val HOTPLUG_DISPLAY_ARRIVED = 2
    const val HOTPLUG_DISPLAY_REMOVED = 3

    /**
     * Receives the SDK's hotplug events on an SDK thread; must return quickly. [id] is the
     * display's id for display events and the device's for device events.
     */
    @Volatile
    var hotplugListener: ((event: Int, id: String) -> Unit)? = null

    /** Called from native code for each hotplug event. */
    @Keep
    @JvmStatic
    fun onHotplug(event: Int, id: String?) {
        hotplugListener?.invoke(event, id.orEmpty())
    }

    /** @param home a writable app directory where the SDK keeps its settings. */
    external fun nativeInitialise(home: String): Int

    external fun nativeAttach(fileDescriptor: Int, busNumber: Int, deviceAddress: Int): Int

    /**
     * Closes the adapter's monitors, found by its USB [serial] number (all monitors if null), and
     * gives the adapter back.
     */
    external fun nativeDetach(busNumber: Int, deviceAddress: Int, serial: String?): Int

    /** Ids of all connected displays, e.g. "USB_6015-10096418^0" (product, serial, output). */
    external fun nativeListDisplays(): Array<String>?

    /** Looks a display up by id, without powering it on; returns its slot, or 0 if not found. */
    external fun nativeOpenDisplay(displayId: String): Int

    /** The display's EDID: its make, model, serial number and modes; null if it is gone. */
    external fun nativeDisplayEdid(slot: Int): ByteArray?

    /** Powers the display off and forgets the slot. */
    external fun nativeCloseDisplay(slot: Int)

    /** Preferred mode then all modes, as (width, height, refreshHz) triples; null if it is gone. */
    external fun nativeDisplayModes(slot: Int): IntArray?

    /** Powers the display on, or switches its mode. Returns (width, height) on success. */
    external fun nativePowerOn(slot: Int, width: Int, height: Int, refreshHz: Int): IntArray?

    /**
     * Shows an ARGB_8888 bitmap of exactly the display's size on the display in [slot]. Only
     * what differs from the previous frame is sent, and the call returns without waiting for the
     * monitor; the next call waits up to [timeoutMs] for this one first. [changed], if not null,
     * lists (x, y, width, height) quads covering every change, which limits the comparison to
     * them. [forceWhole] sends everything.
     *
     * Returns the status of submitting this frame, or of the previous frame if that failed.
     */
    external fun nativeShow(slot: Int, frame: Bitmap, changed: IntArray?, forceWhole: Boolean, timeoutMs: Int): Int

    /**
     * Waits for the last submitted frame and resends everything if the adapter dropped it.
     * Call when frames stop arriving.
     */
    external fun nativeSettle(slot: Int, timeoutMs: Int): Int

    /** What the SDK sees: each device's id, firmware version and number of monitors. */
    external fun nativeDescribeDevices(): String?

    /** {submitted, unchanged, whole, partial, changed pixels, dropped by the adapter}, all monitors. */
    external fun nativeFrameStats(): LongArray?

    external fun nativeTeardown()
}
