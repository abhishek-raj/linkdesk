package dev.rajab.linkdesk.displaylink

import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import dev.rajab.linkdesk.R
import dev.rajab.linkdesk.display.DisplayMode
import dev.rajab.linkdesk.display.FrameSink
import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.display.MonitorCard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.TreeMap
import java.util.concurrent.atomic.AtomicInteger

sealed interface DisplayLinkState {
    /** The app was built without the DisplayLink SDK. */
    data object NotInBuild : DisplayLinkState
    data object NoAdapter : DisplayLinkState
    data object PermissionNeeded : DisplayLinkState
    data object WaitingForMonitor : DisplayLinkState

    /** Another app, such as DisplayLink Presenter, holds the adapter; only one app can drive it. */
    data object AdapterBusy : DisplayLinkState

    /** An adapter is connected, but the user stopped sending the terminal to it. */
    data object Stopped : DisplayLinkState
    /**
     * Showing LinkDesk on the first monitor in [mode]; [modes] describes what it supports.
     * [monitorCount] counts all monitors that are on, this one included.
     */
    data class Active(val mode: DisplayMode, val modes: DisplayModes, val monitorCount: Int = 1) : DisplayLinkState
    data class Failed(val message: String) : DisplayLinkState
}

/** A monitor that is on. [number] counts from 1, in [DisplayIds.ORDER]. */
data class MonitorInfo(val id: String, val number: Int, val mode: DisplayMode)

/**
 * Drives every connected DisplayLink adapter and all their monitors. LinkDesk's content goes to
 * the first monitor (in [DisplayIds.ORDER]); the others show their number for now.
 *
 * Adapters come from [UsbManager] (no root needed) and are handed to DisplayLink Direct. Monitors
 * are found through the SDK's hotplug events, with a few checks after attaching in case an event
 * is missed, so plugging a monitor in later works. Nothing runs on a timer while idle, except
 * retrying a busy adapter while LinkDesk is in the foreground. SDK lifecycle calls run on a
 * dedicated thread; frames are shown on the caller's thread, serialised per monitor by the
 * native layer.
 */
class DisplayLinkOutput(private val context: Context) : FrameSink {
    private val _state = MutableStateFlow<DisplayLinkState>(
        if (DisplayLinkNative.available) DisplayLinkState.NoAdapter else DisplayLinkState.NotInBuild,
    )
    val state: StateFlow<DisplayLinkState> = _state.asStateFlow()

    private val _activeSize = MutableStateFlow<FrameSize?>(null)

    /** The first monitor's resolution while it is on; LinkDesk's content should be rendered at it. */
    val activeSize: StateFlow<FrameSize?> = _activeSize.asStateFlow()

    private val _monitors = MutableStateFlow<List<MonitorInfo>>(emptyList())

    /** Every monitor that is on, in order. */
    val monitors: StateFlow<List<MonitorInfo>> = _monitors.asStateFlow()

    private val _adapterNeedsPermission = MutableStateFlow(false)

    /** Whether a connected adapter still needs the user's permission. */
    val adapterNeedsPermission: StateFlow<Boolean> = _adapterNeedsPermission.asStateFlow()

    private val _enabled = MutableStateFlow(true)

    /** Whether LinkDesk should be sent to connected monitors. */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    // The user's chosen mode for the first monitor; null picks one automatically. Read on the
    // displaylink thread.
    @Volatile
    private var requestedMode: DisplayMode? = null

    private val usbManager = context.getSystemService(UsbManager::class.java)
    private val thread = HandlerThread("displaylink").apply { start() }
    private val handler = Handler(thread.looper)
    private val permissionAction = "${context.packageName}.USB_PERMISSION"

    private class AttachedAdapter(
        val deviceName: String,
        val address: UsbAddress,
        val connection: UsbDeviceConnection,
        val serial: String?,
        val description: String,
    )

    // Confined to the displaylink thread.
    private var sdkReady = false
    private val adapters = mutableMapOf<String, AttachedAdapter>()
    private val busyAdapters = mutableSetOf<String>()
    private var failure: String? = null
    private val outputs = TreeMap<String, MonitorOutput>(DisplayIds.ORDER)

    // The monitor LinkDesk's content goes to. Read on frame threads.
    @Volatile
    private var primary: MonitorOutput? = null

    // The attached adapters' USB identities, for diagnostics.
    @Volatile
    private var adapterDescriptions: List<String> = emptyList()

    private val pollForMonitor = Runnable(::findMonitors)

    // Checks left before relying on hotplug events alone. Confined to the displaylink thread.
    private var fallbackPolls = 0

    // Whether LinkDesk is in the foreground. Read on the displaylink thread.
    @Volatile
    private var foreground = false
    private val retryBusyAdapter = Runnable(::scan)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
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
        DisplayLinkNative.hotplugListener = { event, id -> handler.post { onHotplug(event, id) } }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(permissionAction), ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            },
            ContextCompat.RECEIVER_EXPORTED,
        )
        rescan()
    }

    /** Looks for adapters again, e.g. after one was plugged in or permission was granted. */
    fun rescan() {
        if (DisplayLinkNative.available) handler.post(::scan)
    }

    /**
     * Checks again for free adapters and monitors. Called when something may have changed that
     * sends no event, e.g. LinkDesk came to the front or started showing content.
     */
    fun recheck() {
        if (!DisplayLinkNative.available) return
        handler.post {
            scan()
            if (adapters.isNotEmpty() && _enabled.value) waitForMonitor(delayMs = 0)
        }
    }

    /** While LinkDesk is in the foreground, a busy adapter is retried every few seconds. */
    fun setForeground(inForeground: Boolean) {
        if (!DisplayLinkNative.available) return
        foreground = inForeground
        if (inForeground) {
            recheck()
        } else {
            handler.removeCallbacks(retryBusyAdapter)
        }
    }

    /** Shows Android's USB permission dialog for a connected adapter that needs it. */
    fun requestPermission() {
        val device = displayLinkDevices().firstOrNull { !usbManager.hasPermission(it) }
        if (device == null) {
            rescan()
            return
        }
        val intent = Intent(permissionAction).setPackage(context.packageName)
        // Mutable so UsbManager can add the device and the result to the intent.
        val pendingIntent = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_MUTABLE)
        usbManager.requestPermission(device, pendingIntent)
    }

    /** Starts or stops sending LinkDesk to the monitors; the adapters stay connected. */
    fun setEnabled(enabled: Boolean) {
        if (!DisplayLinkNative.available) return
        _enabled.value = enabled
        handler.post {
            if (enabled) {
                scan()
                if (adapters.isNotEmpty()) waitForMonitor(delayMs = 0)
            } else {
                handler.removeCallbacks(pollForMonitor)
                outputs.keys.toList().forEach(::closeMonitor)
                publish()
            }
        }
    }

    /** Uses [mode] (null: automatic) on the first monitor from now on, switching it if it is on. */
    fun setRequestedMode(mode: DisplayMode?) {
        if (!DisplayLinkNative.available || mode == requestedMode) return
        requestedMode = mode
        handler.post {
            val output = primary ?: return@post
            val current = output.mode ?: return@post
            val chosen = output.modes.choose(mode)
            if (chosen != current) switchMode(output, chosen)
        }
    }

    /**
     * Invoked, on an output thread, when the first monitor needs LinkDesk's current frame again,
     * e.g. after one could not be sent: sources only send changes.
     */
    @Volatile
    var onFrameWanted: (() -> Unit)? = null

    override fun onFrame(frame: Bitmap, changed: List<Rect>?) {
        primary?.showContent(frame, changed)
    }

    /** The attached adapters as USB reports them, and the devices and monitors the SDK sees. */
    fun adapterSummary(): String {
        if (!DisplayLinkNative.available) return "not in build"
        val usb = adapterDescriptions.takeIf { it.isNotEmpty() }?.joinToString() ?: return "no adapter attached"
        return "usb $usb | sdk: ${DisplayLinkNative.nativeDescribeDevices()}"
    }

    /** How much of each frame was sent: unchanged frames are skipped, others sent in parts or whole. */
    fun frameSummary(): String {
        if (!DisplayLinkNative.available) return "not in build"
        val stats = DisplayLinkNative.nativeFrameStats() ?: return "no stats"
        val (submitted, unchanged, whole, partial) = stats
        val pixels = stats[4]
        val averagePixels = if (submitted > 0) pixels / submitted else 0
        return "sent=$submitted (whole=$whole partial=$partial) unchanged=$unchanged " +
            "avgPixels=$averagePixels dropped=${stats[5]} monitors=${_monitors.value.joinToString { it.id }}"
    }

    /** Attaches every connected adapter that is allowed and free. */
    private fun scan() {
        handler.removeCallbacks(retryBusyAdapter)
        busyAdapters.clear()
        failure = null
        var needsPermission = false
        var attachedNew = false
        for (device in displayLinkDevices()) {
            if (device.deviceName in adapters) continue
            if (!usbManager.hasPermission(device)) {
                needsPermission = true
                continue
            }
            if (attach(device)) attachedNew = true
        }
        _adapterNeedsPermission.value = needsPermission
        if (busyAdapters.isNotEmpty() && foreground) handler.postDelayed(retryBusyAdapter, BUSY_RETRY_MS)
        // Enumeration of an adapter and its monitors finishes asynchronously.
        if (attachedNew && _enabled.value) waitForMonitor(FIRST_POLL_DELAY_MS)
        publish()
    }

    private fun attach(device: UsbDevice): Boolean {
        if (!initialiseSdk()) return false
        val address = UsbAddress.fromDeviceName(device.deviceName)
            ?: return fail("Unexpected USB device name ${device.deviceName}")
        val connection = usbManager.openDevice(device) ?: return fail("Could not open the DisplayLink adapter")
        if (claimedByAnotherApp(device, connection)) {
            connection.close()
            busyAdapters += device.deviceName
            return false
        }
        val status = DisplayLinkStatus.of(
            DisplayLinkNative.nativeAttach(connection.fileDescriptor, address.busNumber, address.deviceAddress),
        )
        if (status != DisplayLinkStatus.SUCCESS) {
            connection.close()
            return fail("The DisplayLink SDK rejected the adapter ($status)")
        }
        // Readable now that LinkDesk has permission; it ties the adapter to its monitors' ids.
        val serial = runCatching { device.serialNumber }.getOrNull()
        val description = "%04x:%04x %s %s".format(
            device.vendorId, device.productId, device.manufacturerName.orEmpty(), device.productName.orEmpty(),
        ).trim()
        adapters[device.deviceName] = AttachedAdapter(device.deviceName, address, connection, serial, description)
        adapterDescriptions = adapters.values.map { it.description }
        return true
    }

    /**
     * Only one app at a time can claim the adapter's DisplayLink interface, so a refused claim
     * means another app, such as DisplayLink Presenter, is driving it. The claim is released at
     * once; other interfaces, such as HDMI audio, may be held by Android itself and are skipped.
     */
    private fun claimedByAnotherApp(device: UsbDevice, connection: UsbDeviceConnection): Boolean {
        for (index in 0 until device.interfaceCount) {
            val usbInterface = device.getInterface(index)
            if (usbInterface.interfaceClass != UsbConstants.USB_CLASS_VENDOR_SPEC) continue
            if (!connection.claimInterface(usbInterface, false)) return true
            connection.releaseInterface(usbInterface)
        }
        return false
    }

    private fun onHotplug(event: Int, id: String) {
        when (event) {
            DisplayLinkNative.HOTPLUG_DEVICE_ARRIVED, DisplayLinkNative.HOTPLUG_DISPLAY_ARRIVED -> {
                // A monitor that was just plugged in may need a moment before it can be powered on.
                fallbackPolls = MAX_FALLBACK_POLLS
                findMonitors()
            }
            DisplayLinkNative.HOTPLUG_DISPLAY_REMOVED -> if (id in outputs) loseMonitor(id)
            DisplayLinkNative.HOTPLUG_DEVICE_REMOVED ->
                outputs.keys.filter { DisplayIds.deviceOf(it) == id }.forEach(::loseMonitor)
        }
    }

    private fun waitForMonitor(delayMs: Long) {
        fallbackPolls = MAX_FALLBACK_POLLS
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

    /** Turns on every connected monitor that is not on yet, and forgets those that are gone. */
    private fun findMonitors() {
        if (adapters.isEmpty() || !_enabled.value) return
        val ids = DisplayLinkNative.nativeListDisplays()?.toList().orEmpty()
        (outputs.keys - ids.toSet()).forEach(::closeMonitor)
        var missing = ids.isEmpty()
        for (id in ids.sortedWith(DisplayIds.ORDER)) {
            if (id !in outputs && !turnOn(id)) missing = true
        }
        if (missing) pollAgainSoon() else handler.removeCallbacks(pollForMonitor)
        publish()
    }

    private fun turnOn(id: String): Boolean {
        val slot = DisplayLinkNative.nativeOpenDisplay(id)
        if (slot == 0) return false
        val modes = DisplayLinkNative.nativeDisplayModes(slot)?.let(DisplayModes::parse)
        // The user's mode is for the first monitor, which this one is about to be.
        val first = outputs.isEmpty() || DisplayIds.ORDER.compare(id, outputs.firstKey()) < 0
        val mode = modes?.choose(if (first) requestedMode else null)
        val size = mode?.let { DisplayLinkNative.nativePowerOn(slot, it.width, it.height, it.refreshHz) }
        if (modes == null || mode == null || size == null || size.size != 2) {
            DisplayLinkNative.nativeCloseDisplay(slot)
            return false
        }
        outputs[id] = MonitorOutput(id, slot, modes).apply { this.mode = mode.copy(width = size[0], height = size[1]) }
        return true
    }

    private fun switchMode(output: MonitorOutput, mode: DisplayMode) {
        output.mode = null
        handler.removeCallbacks(output.settle)
        val size = DisplayLinkNative.nativePowerOn(output.slot, mode.width, mode.height, mode.refreshHz)
        if (size == null || size.size != 2) {
            loseMonitor(output.id)
            return
        }
        output.reset()
        output.mode = mode.copy(width = size[0], height = size[1])
        publish()
        output.frameWanted()
    }

    // A few checks in case a hotplug event was missed; after that, only events and rechecks.
    private fun pollAgainSoon() {
        if (fallbackPolls <= 0) return
        fallbackPolls--
        handler.removeCallbacks(pollForMonitor)
        handler.postDelayed(pollForMonitor, POLL_INTERVAL_MS)
    }

    private fun closeMonitor(id: String) {
        val output = outputs.remove(id) ?: return
        output.mode = null
        handler.removeCallbacks(output.settle)
        DisplayLinkNative.nativeCloseDisplay(output.slot)
    }

    /** A monitor stopped working or was unplugged; it is looked for again while it may come back. */
    private fun loseMonitor(id: String) {
        Log.w(TAG, "Monitor $id lost")
        closeMonitor(id)
        // Stopping by the user also makes in-flight frames fail; that is not a lost monitor.
        if (adapters.isNotEmpty() && _enabled.value) waitForMonitor(POLL_INTERVAL_MS)
        publish()
    }

    private fun onDetached(deviceName: String) {
        val adapter = adapters.remove(deviceName) ?: return
        adapterDescriptions = adapters.values.map { it.description }
        // Without a serial number, the adapter's monitors cannot be told apart from the others'.
        outputs.keys
            .filter { adapter.serial == null || DisplayIds.isOnAdapter(it, adapter.serial) }
            .forEach(::closeMonitor)
        // The SDK must give the device back before its file descriptor is closed.
        DisplayLinkNative.nativeDetach(adapter.address.busNumber, adapter.address.deviceAddress, adapter.serial)
        adapter.connection.close()
        scan()
        if (adapters.isNotEmpty() && _enabled.value) waitForMonitor(POLL_INTERVAL_MS)
    }

    /** Updates the published state, and decides which monitor shows LinkDesk and which a card. */
    private fun publish() {
        val first = outputs.values.firstOrNull()
        val promoted = first != null && first !== primary
        if (first != null && promoted) {
            first.becomePrimary()
            primary = first
            // The user's mode is for the first monitor; switching publishes again.
            val current = first.mode
            val chosen = current?.let { first.modes.choose(requestedMode) }
            if (chosen != null && chosen != current) {
                switchMode(first, chosen)
                return
            }
        } else if (first == null) {
            primary = null
        }
        // Cards show each monitor's place in the order, which changes as monitors come and go.
        outputs.values.forEachIndexed { index, output ->
            if (index > 0 && output.cardNumber != index + 1) showCard(output, index + 1)
        }
        _monitors.value = outputs.values.mapIndexedNotNull { index, output ->
            output.mode?.let { MonitorInfo(output.id, index + 1, it) }
        }
        val firstMode = first?.mode
        val failed = failure
        _activeSize.value = firstMode?.let { FrameSize(it.width, it.height) }
        _state.value = when {
            first != null && firstMode != null -> DisplayLinkState.Active(firstMode, first.modes, outputs.size)
            adapters.isNotEmpty() && !_enabled.value -> DisplayLinkState.Stopped
            adapters.isNotEmpty() -> DisplayLinkState.WaitingForMonitor
            failed != null -> DisplayLinkState.Failed(failed)
            busyAdapters.isNotEmpty() -> DisplayLinkState.AdapterBusy
            _adapterNeedsPermission.value -> DisplayLinkState.PermissionNeeded
            else -> DisplayLinkState.NoAdapter
        }
        // The first monitor may have changed without changing size: it still needs a frame.
        if (promoted) first?.frameWanted()
    }

    /** Shows [number] on the monitor, for monitors that show nothing else. */
    private fun showCard(output: MonitorOutput, number: Int) {
        val mode = output.mode ?: return
        val card = MonitorCard.draw(mode.width, mode.height, number, context.getString(R.string.monitor_card_caption, number))
        output.showCard(card, number)
        card.recycle()
    }

    private fun displayLinkDevices(): List<UsbDevice> =
        usbManager.deviceList.values.filter { it.vendorId == DISPLAYLINK_VENDOR_ID }

    private fun fail(message: String): Boolean {
        Log.w(TAG, message)
        failure = message
        return false
    }

    /** One monitor: sends frames to it and notices when it stops taking them. */
    private inner class MonitorOutput(val id: String, val slot: Int, val modes: DisplayModes) {
        /** The mode it is on in; null while it is not shown on. */
        @Volatile
        var mode: DisplayMode? = null

        // Guards changing between content and a card, so that a content frame already on its way
        // cannot replace a card drawn meanwhile.
        private val roleLock = Any()

        /** The number its card shows; 0 while it shows LinkDesk's content, -1 before either. */
        @Volatile
        var cardNumber = -1
            private set

        private val consecutiveShowFailures = AtomicInteger()

        // Set whenever the monitor may not hold the previous frame, so the next one is sent whole.
        private val needsFullFrame = AtomicBoolean(true)

        // A frame was not sent; ask for it again once the display recovers.
        private val frameLost = AtomicBoolean(false)

        val settle: Runnable = Runnable { settle() }

        /** The next frame is sent whole, as for a monitor that was just turned on. */
        fun reset() {
            consecutiveShowFailures.set(0)
            needsFullFrame.set(true)
        }

        /** From now on it shows LinkDesk's content. */
        fun becomePrimary() {
            synchronized(roleLock) {
                cardNumber = 0
                reset()
            }
        }

        /** Shows LinkDesk's content, unless the monitor shows a card. */
        fun showContent(frame: Bitmap, changed: List<Rect>?) {
            synchronized(roleLock) {
                if (cardNumber == 0) send(frame, changed)
            }
        }

        /** Shows [card], numbered [number], instead of LinkDesk's content. */
        fun showCard(card: Bitmap, number: Int) {
            synchronized(roleLock) {
                cardNumber = number
                reset()
                send(card, null)
            }
        }

        /** Asks for the current picture again: the card, or LinkDesk's content. On the displaylink thread. */
        fun frameWanted() {
            when {
                cardNumber > 0 -> {
                    val index = outputs.keys.indexOf(id)
                    if (index > 0 && outputs[id] === this) showCard(this, index + 1)
                }
                cardNumber == 0 -> onFrameWanted?.invoke()
            }
        }

        private fun send(frame: Bitmap, changed: List<Rect>?) {
            val mode = mode ?: return
            // Frames of the previous size can still arrive while the content is being resized.
            if (frame.width != mode.width || frame.height != mode.height) {
                needsFullFrame.set(true)
                return
            }
            val status = DisplayLinkStatus.of(
                DisplayLinkNative.nativeShow(slot, frame, changed?.let(::toQuads), needsFullFrame.getAndSet(false), SHOW_TIMEOUT_MS),
            )
            handler.removeCallbacks(settle)
            handler.postDelayed(settle, SETTLE_DELAY_MS)
            if (status == DisplayLinkStatus.SUCCESS) {
                consecutiveShowFailures.set(0)
                return
            }
            frameLost.set(true)
            onShowFailed(status)
        }

        // Frames are not waited for when sent, so once they stop, check that the last one arrived.
        private fun settle() {
            if (mode == null) return
            val status = DisplayLinkStatus.of(DisplayLinkNative.nativeSettle(slot, SHOW_TIMEOUT_MS))
            if (status == DisplayLinkStatus.SUCCESS) {
                if (frameLost.getAndSet(false)) frameWanted()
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
                Log.w(TAG, "Display $id lost ($status)")
                mode = null
                handler.post { if (outputs[id] === this) loseMonitor(id) }
            }
        }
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

    private companion object {
        const val TAG = "DisplayLinkOutput"
        const val DISPLAYLINK_VENDOR_ID = 0x17E9
        const val SHOW_TIMEOUT_MS = 1_000
        const val SETTLE_DELAY_MS = 100L
        const val MAX_SHOW_FAILURES = 3

        const val FIRST_POLL_DELAY_MS = 300L
        const val POLL_INTERVAL_MS = 1_000L
        const val MAX_FALLBACK_POLLS = 5
        const val BUSY_RETRY_MS = 5_000L
    }
}
