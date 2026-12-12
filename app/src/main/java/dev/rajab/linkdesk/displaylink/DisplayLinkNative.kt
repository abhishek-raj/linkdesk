package dev.rajab.linkdesk.displaylink

import android.graphics.Bitmap

/**
 * JNI bindings to DisplayLink Direct (app/src/main/cpp). The native library exists only in
 * builds made after scripts/fetch-displaylink-sdk.sh; check [available] before any other call.
 */
internal object DisplayLinkNative {
    val available: Boolean = runCatching { System.loadLibrary("linkdesk_displaylink") }.isSuccess

    /** @param home a writable app directory where the SDK keeps its settings. */
    external fun nativeInitialise(home: String): Int

    external fun nativeAttach(fileDescriptor: Int, busNumber: Int, deviceAddress: Int): Int

    external fun nativeDetach(busNumber: Int, deviceAddress: Int): Int

    /** Preferred mode then all modes, as (width, height, refreshHz) triples; null if no display. */
    external fun nativeFindDisplay(): IntArray?

    /** Returns (width, height) on success. */
    external fun nativePowerOn(width: Int, height: Int, refreshHz: Int): IntArray?

    external fun nativeReleaseDisplay()

    /**
     * Shows an ARGB_8888 bitmap of exactly the display's size. Only what differs from the previous
     * frame is sent, and the call returns without waiting for the monitor; the next call waits
     * up to [timeoutMs] for this one first. [changed], if not null, lists (x, y, width, height)
     * quads covering every change, which limits the comparison to them. [forceWhole] sends
     * everything.
     *
     * Returns the status of submitting this frame, or of the previous frame if that failed.
     */
    external fun nativeShow(frame: Bitmap, changed: IntArray?, forceWhole: Boolean, timeoutMs: Int): Int

    /**
     * Waits for the last submitted frame and resends everything if the adapter dropped it.
     * Call when frames stop arriving.
     */
    external fun nativeSettle(timeoutMs: Int): Int

    /** {submitted, unchanged, whole, partial, changed pixels, dropped by the adapter}. */
    external fun nativeFrameStats(): LongArray?

    external fun nativeTeardown()
}
