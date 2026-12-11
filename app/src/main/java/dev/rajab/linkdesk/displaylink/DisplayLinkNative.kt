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
     * Shows an ARGB_8888 bitmap of exactly the display's size and waits until it is on screen.
     * [changed] lists (x, y, width, height) quads of regions changed since the last shown frame;
     * null updates everything.
     */
    external fun nativeShow(frame: Bitmap, changed: IntArray?, timeoutMs: Int): Int

    external fun nativeTeardown()
}
