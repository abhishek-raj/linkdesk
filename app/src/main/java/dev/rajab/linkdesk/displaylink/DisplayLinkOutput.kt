package dev.rajab.linkdesk.displaylink

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import dev.rajab.linkdesk.display.DisplayMode
import dev.rajab.linkdesk.display.FrameSink
import dev.rajab.linkdesk.display.FrameSize
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

sealed interface DisplayLinkState {
    /** The app was built without the DisplayLink SDK. */
    data object NotInBuild : DisplayLinkState
    data object NoAdapter : DisplayLinkState
    data object PermissionNeeded : DisplayLinkState
    data object WaitingForMonitor : DisplayLinkState

    /** An adapter is connected, but the user stopped sending the terminal to it. */
    data object Stopped : DisplayLinkState
    /** Showing the terminal in [mode]; [modes] describes what the monitor supports. */
    data class Active(val mode: DisplayMode, val modes: DisplayModes) : DisplayLinkState
    data class Failed(val message: String) : DisplayLinkState
}

/**
 * Drives one DisplayLink adapter and its first monitor, and shows terminal frames on it.
 *
 * Adapters come from [UsbManager] (no root needed) and are handed to DisplayLink Direct. While an
 * adapter is attached and no monitor is active, monitors are polled for, so plugging the monitor
 * in later works. SDK lifecycle calls run on a dedicated thread; frames are shown on the caller's
 * thread, serialised with those calls by the native layer.
 */
class DisplayLinkOutput(private val context: Context) : FrameSink {
    private val _state = MutableStateFlow<DisplayLinkState>(
        if (DisplayLinkNative.available) DisplayLinkState.NoAdapter else DisplayLinkState.NotInBuild,
    )
    val state: StateFlow<DisplayLinkState> = _state.asStateFlow()

    private val _activeSize = MutableStateFlow<FrameSize?>(null)

    /** The monitor's resolution while it is active; terminal frames should be rendered at it. */
    val activeSize: StateFlow<FrameSize?> = _activeSize.asStateFlow()

    private val _enabled = MutableStateFlow(true)

    /** Whether the terminal should be sent to a connected monitor. */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    // The user's chosen monitor mode; null picks one automatically. Read on the displaylink thread.
    @Volatile
    private var requestedMode: DisplayMode? = null

    private val usbManager = context.getSystemService(UsbManager::class.java)
    private val thread = HandlerThread("displaylink").apply { start() }
    private val handler = Handler(thread.looper)
    private val permissionAction = "${context.packageName}.USB_PERMISSION"

    // Confined to the displaylink thread.
    private var sdkReady = false
    private var attached: AttachedAdapter? = null

    private val consecutiveShowFailures = AtomicInteger()

    // Set whenever the monitor may not hold the previous frame, so the next one is sent whole.
    private val needsFullFrame = AtomicBoolean(true)

    @Volatile
    private var showing: DisplayMode? = null

    private class AttachedAdapter(val deviceName: String, val address: UsbAddress, val connection: UsbDeviceConnection)

    private val pollForMonitor = Runnable(::findMonitor)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_DETACHED -> device?.let { handler.post { onDetached(it.deviceName) } }
                // The permission result is re-checked with hasPermission(), which is authoritative.
                UsbManager.ACTION_USB_DEVICE_ATTACHED, permissionAction -> rescan()
            }
        }
    }

    /** Starts watching for adapters. Does nothing in builds without the SDK. */
    fun start() {
        if (!DisplayLinkNative.available) return
        context.registerReceiver(receiver, IntentFilter(permissionAction), Context.RECEIVER_NOT_EXPORTED)
        context.registerReceiver(
            receiver,
            IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            },
            Context.RECEIVER_EXPORTED,
        )
        rescan()
    }

    /** Looks for an adapter again, e.g. after it was plugged in or permission was granted. */
    fun rescan() {
        if (DisplayLinkNative.available) handler.post(::scan)
    }

    /** Shows Android's USB permission dialog for the connected adapter. */
    fun requestPermission() {
        val device = findAdapter()
        if (device == null) {
            rescan()
            return
        }
        val intent = Intent(permissionAction).setPackage(context.packageName)
        // Mutable so UsbManager can add the device and the result to the intent.
        val pendingIntent = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_MUTABLE)
        usbManager.requestPermission(device, pendingIntent)
    }

    /** Starts or stops sending the terminal to the monitor; the adapter stays connected. */
    fun setEnabled(enabled: Boolean) {
        if (!DisplayLinkNative.available) return
        _enabled.value = enabled
        handler.post {
            if (enabled) {
                if (attached == null) scan() else waitForMonitor(delayMs = 0)
            } else {
                handler.removeCallbacks(pollForMonitor)
                showing = null
                DisplayLinkNative.nativeReleaseDisplay()
                _activeSize.value = null
                if (attached != null) setState(DisplayLinkState.Stopped)
            }
        }
    }

    /** Uses [mode] (null: automatic) from now on, switching a monitor that is already on. */
    fun setRequestedMode(mode: DisplayMode?) {
        if (!DisplayLinkNative.available || mode == requestedMode) return
        requestedMode = mode
        handler.post {
            val active = _state.value as? DisplayLinkState.Active ?: return@post
            if (active.modes.choose(mode) == active.mode) return@post
            showing = null
            DisplayLinkNative.nativeReleaseDisplay()
            waitForMonitor(delayMs = 0)
        }
    }

    /**
     * Invoked, on this output's thread, when a frame could not be sent and the display is usable
     * again, so the owner can send the current frame once more: sources only send changes.
     */
    @Volatile
    var onFrameWanted: (() -> Unit)? = null

    // A frame was not sent; ask for it again once the display recovers.
    private val frameLost = AtomicBoolean(false)

    override fun onFrame(frame: Bitmap, changed: List<Rect>?) {
        val mode = showing ?: return
        // Frames of the previous size can still arrive while the terminal is being resized.
        if (frame.width != mode.width || frame.height != mode.height) {
            needsFullFrame.set(true)
            return
        }
        val status = DisplayLinkStatus.of(
            DisplayLinkNative.nativeShow(frame, changed?.let(::toQuads), needsFullFrame.getAndSet(false), SHOW_TIMEOUT_MS),
        )
        if (status == DisplayLinkStatus.SUCCESS) {
            consecutiveShowFailures.set(0)
            handler.removeCallbacks(settle)
            handler.postDelayed(settle, SETTLE_DELAY_MS)
            return
        }
        frameLost.set(true)
        handler.removeCallbacks(settle)
        handler.postDelayed(settle, SETTLE_DELAY_MS)
        onShowFailed(status)
    }

    private val settle: Runnable = Runnable { settle() }

    // Frames are not waited for when sent, so once they stop, check that the last one arrived.
    private fun settle() {
        if (showing == null) return
        val status = DisplayLinkStatus.of(DisplayLinkNative.nativeSettle(SHOW_TIMEOUT_MS))
        if (status == DisplayLinkStatus.SUCCESS) {
            if (frameLost.getAndSet(false)) onFrameWanted?.invoke()
            return
        }
        // Still not shown: try again, until repeated failures count the monitor as lost.
        if (status == DisplayLinkStatus.BUSY || status == DisplayLinkStatus.TIMEOUT) {
            handler.postDelayed(settle, SETTLE_DELAY_MS)
        }
        onShowFailed(status)
    }

    private fun onShowFailed(status: DisplayLinkStatus) {
        needsFullFrame.set(true)
        if (status.displayLost || consecutiveShowFailures.incrementAndGet() >= MAX_SHOW_FAILURES) {
            Log.w(TAG, "Display lost ($status)")
            showing = null
            handler.post(::onMonitorLost)
        }
    }

    /** How much of each frame was sent: unchanged frames are skipped, others sent in parts or whole. */
    fun frameSummary(): String {
        if (!DisplayLinkNative.available) return "not in build"
        val stats = DisplayLinkNative.nativeFrameStats() ?: return "no stats"
        val (submitted, unchanged, whole, partial) = stats
        val pixels = stats[4]
        val averagePixels = if (submitted > 0) pixels / submitted else 0
        return "sent=$submitted (whole=$whole partial=$partial) unchanged=$unchanged " +
            "avgPixels=$averagePixels dropped=${stats[5]}"
    }

    private fun scan() {
        if (attached != null) return
        val device = findAdapter()
        when {
            device == null -> setState(DisplayLinkState.NoAdapter)
            !usbManager.hasPermission(device) -> setState(DisplayLinkState.PermissionNeeded)
            else -> attach(device)
        }
    }

    private fun attach(device: UsbDevice) {
        if (!initialiseSdk()) return
        val address = UsbAddress.fromDeviceName(device.deviceName)
            ?: return fail("Unexpected USB device name ${device.deviceName}")
        val connection = usbManager.openDevice(device) ?: return fail("Could not open the DisplayLink adapter")
        val status = DisplayLinkStatus.of(
            DisplayLinkNative.nativeAttach(connection.fileDescriptor, address.busNumber, address.deviceAddress),
        )
        if (status != DisplayLinkStatus.SUCCESS) {
            connection.close()
            return fail("The DisplayLink SDK rejected the adapter ($status)")
        }
        attached = AttachedAdapter(device.deviceName, address, connection)
        // Enumeration of the adapter and its monitors finishes asynchronously.
        if (_enabled.value) waitForMonitor(FIRST_POLL_DELAY_MS) else setState(DisplayLinkState.Stopped)
    }

    private fun waitForMonitor(delayMs: Long) {
        setState(DisplayLinkState.WaitingForMonitor)
        handler.removeCallbacks(pollForMonitor)
        handler.postDelayed(pollForMonitor, delayMs)
    }

    private fun initialiseSdk(): Boolean {
        if (sdkReady) return true
        val home = context.getDir("displaylink", Context.MODE_PRIVATE).absolutePath
        val status = DisplayLinkStatus.of(DisplayLinkNative.nativeInitialise(home))
        sdkReady = status == DisplayLinkStatus.SUCCESS
        if (!sdkReady) fail("Could not start the DisplayLink SDK ($status)")
        return sdkReady
    }

    private fun findMonitor() {
        if (attached == null || showing != null || !_enabled.value) return
        val modes = DisplayLinkNative.nativeFindDisplay()?.let(DisplayModes::parse)
        if (modes == null) {
            handler.postDelayed(pollForMonitor, POLL_INTERVAL_MS)
            return
        }
        val mode = modes.choose(requestedMode)
        val size = DisplayLinkNative.nativePowerOn(mode.width, mode.height, mode.refreshHz)
        if (size == null || size.size != 2) {
            handler.postDelayed(pollForMonitor, POLL_INTERVAL_MS)
            return
        }
        val active = mode.copy(width = size[0], height = size[1])
        consecutiveShowFailures.set(0)
        needsFullFrame.set(true)
        showing = active
        setState(DisplayLinkState.Active(active, modes))
        _activeSize.value = FrameSize(active.width, active.height)
    }

    private fun onMonitorLost() {
        DisplayLinkNative.nativeReleaseDisplay()
        _activeSize.value = null
        // Stopping by the user also makes in-flight frames fail; that is not a lost monitor.
        if (attached != null && _enabled.value) waitForMonitor(POLL_INTERVAL_MS)
    }

    private fun onDetached(deviceName: String) {
        val adapter = attached?.takeIf { it.deviceName == deviceName } ?: return
        handler.removeCallbacks(pollForMonitor)
        showing = null
        _activeSize.value = null
        // The SDK must give the device back before its file descriptor is closed.
        DisplayLinkNative.nativeDetach(adapter.address.busNumber, adapter.address.deviceAddress)
        adapter.connection.close()
        attached = null
        scan()
    }

    private fun toQuads(regions: List<Rect>): IntArray {
        val quads = IntArray(regions.size * 4)
        regions.forEachIndexed { index, region ->
            quads[index * 4] = region.left
            quads[index * 4 + 1] = region.top
            quads[index * 4 + 2] = region.width()
            quads[index * 4 + 3] = region.height()
        }
        return quads
    }

    private fun findAdapter(): UsbDevice? = usbManager.deviceList.values.firstOrNull { it.vendorId == DISPLAYLINK_VENDOR_ID }

    private fun fail(message: String) {
        Log.w(TAG, message)
        setState(DisplayLinkState.Failed(message))
    }

    private fun setState(state: DisplayLinkState) {
        _state.value = state
    }

    private companion object {
        const val TAG = "DisplayLinkOutput"
        const val DISPLAYLINK_VENDOR_ID = 0x17E9
        const val SHOW_TIMEOUT_MS = 1_000
        const val SETTLE_DELAY_MS = 100L
        const val MAX_SHOW_FAILURES = 3

        const val FIRST_POLL_DELAY_MS = 300L
        const val POLL_INTERVAL_MS = 1_000L
    }
}
