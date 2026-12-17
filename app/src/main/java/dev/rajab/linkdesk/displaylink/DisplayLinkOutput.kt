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
import android.os.SystemClock
import android.util.Log
import dev.rajab.linkdesk.R
import dev.rajab.linkdesk.display.DisplayMode
import dev.rajab.linkdesk.display.FrameSink
import java.util.concurrent.ConcurrentHashMap
import dev.rajab.linkdesk.display.FrameSize
import dev.rajab.linkdesk.display.MonitorBackend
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

/** A monitor that is connected but switched off by the user. */
data class OffMonitor(val id: String, val identity: MonitorIdentity)

/**
 * A monitor that is on: [id] names its port, [identity] the monitor itself. [number] counts from
 * 1, in the monitors' order; [modes] are what it supports.
 */
data class MonitorInfo(
    val id: String,
    val identity: MonitorIdentity,
    val number: Int,
    val mode: DisplayMode,
    val modes: DisplayModes,
)

/**
 * Drives every connected DisplayLink adapter and all their monitors. Each monitor shows what is
 * sent to [sinkFor] while [setContent] says it has content, and otherwise its number.
 *
 * Adapters come from [UsbManager] (no root needed) and are handed to DisplayLink Direct. Monitors
 * are found through the SDK's hotplug events, with a few checks after attaching in case an event
 * is missed, so plugging a monitor in later works. Nothing runs on a timer while idle, except
 * retrying a busy adapter while LinkDesk is in the foreground. SDK lifecycle calls run on a
 * dedicated thread; frames are shown on the caller's thread, serialised per monitor by the
 * native layer.
 */
class DisplayLinkOutput(private val context: Context) : MonitorBackend {
    private val _state = MutableStateFlow<DisplayLinkState>(
        if (DisplayLinkNative.available) DisplayLinkState.NoAdapter else DisplayLinkState.NotInBuild,
    )
    val state: StateFlow<DisplayLinkState> = _state.asStateFlow()

    private val _activeSize = MutableStateFlow<FrameSize?>(null)

    /** The first monitor's resolution while it is on. */
    val activeSize: StateFlow<FrameSize?> = _activeSize.asStateFlow()

    private val _monitors = MutableStateFlow<List<MonitorInfo>>(emptyList())

    /** Every monitor that is on, in order. */
    override val monitors: StateFlow<List<MonitorInfo>> = _monitors.asStateFlow()

    private val _adapterNeedsPermission = MutableStateFlow(false)

    /** Whether a connected adapter still needs the user's permission. */
    val adapterNeedsPermission: StateFlow<Boolean> = _adapterNeedsPermission.asStateFlow()

    private val _enabled = MutableStateFlow(true)

    /** Whether LinkDesk should be sent to connected monitors. */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    // The user's chosen modes, by monitor id; others get one automatically. Read on the
    // displaylink thread.
    @Volatile
    private var requestedModes: Map<String, DisplayMode> = emptyMap()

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
    // The monitors that are on, left to right. Confined to the displaylink thread.
    private var outputs = TreeMap<String, MonitorOutput>(DisplayIds.ORDER)

    // What each monitor that is on says about itself, by display id. Displaylink thread.
    private val identities = mutableMapOf<String, MonitorIdentity>()

    // Monitors connected but switched off by the user, by display id. Displaylink thread.
    private val offOutputs = sortedMapOf<String, MonitorIdentity>(DisplayIds.ORDER)

    // The monitors the user switched off, by monitor key.
    @Volatile
    private var offKeys: Set<String> = emptySet()

    private val _offMonitors = MutableStateFlow<List<OffMonitor>>(emptyList())

    /** Monitors that are connected but switched off. */
    override val offMonitors: StateFlow<List<OffMonitor>> = _offMonitors.asStateFlow()

    // Show every monitor's number instead of its content until then (uptime ms). Displaylink thread.
    private var identifyUntil = 0L
    private val endIdentify = Runnable { publish() }

    // The numbers cards show, by id, when given (see setNumbers). Confined to the displaylink thread.
    private var numbers: Map<String, Int> = emptyMap()

    // The monitors that show content rather than their number, by id. Confined to the displaylink thread.
    private val contentMonitors = mutableSetOf<String>()

    // Displaylink thread: what a monitor's card says instead of the usual caption, by monitor id.
    private val cardNotes = mutableMapOf<String, String>()

    // The monitors that are on, by id, for frame threads.
    private val liveOutputs = ConcurrentHashMap<String, MonitorOutput>()

    // The first monitor, which the user's mode applies to. Confined to the displaylink thread.
    private var first: MonitorOutput? = null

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
                offOutputs.clear()
                publish()
            }
        }
    }

    /** Uses [modes] (by monitor key; others automatic) from now on, switching monitors that are on. */
    override fun setRequestedModes(modes: Map<String, DisplayMode>) {
        if (!DisplayLinkNative.available || modes == requestedModes) return
        requestedModes = modes
        handler.post {
            for (output in outputs.values.toList()) {
                val current = output.mode ?: continue
                val chosen = output.modes.choose(modes[output.identity.key])
                if (chosen != current && outputs[output.id] === output) switchMode(output, chosen)
            }
        }
    }

    /**
     * Arranges the monitors left to right by [order], a list of monitor keys; monitors not in it
     * come after, in port order.
     */
    override fun setOrder(order: List<String>) {
        if (!DisplayLinkNative.available) return
        handler.post {
            val position = order.withIndex().associate { (index, key) -> key to index }
            // Keys are known for monitors that are on, which are all the map ever holds.
            val comparator = compareBy<String> { id -> identities[id]?.key?.let(position::get) ?: Int.MAX_VALUE }
                .then(DisplayIds.ORDER)
            outputs = TreeMap<String, MonitorOutput>(comparator).apply { putAll(outputs) }
            publish()
        }
    }

    /**
     * Switches off the monitors whose keys are in [keys] (they get no frames, saving USB bandwidth
     * and battery) and on the others.
     */
    override fun setOffMonitors(keys: Set<String>) {
        if (!DisplayLinkNative.available || keys == offKeys) return
        offKeys = keys
        handler.post {
            outputs.values.filter { it.identity.key in keys }.toList().forEach { output ->
                closeMonitor(output.id)
                offOutputs[output.id] = output.identity
            }
            // Those switched back on are turned on again as if just plugged in.
            val back = offOutputs.filterValues { it.key !in keys }.keys
            offOutputs.keys.removeAll(back)
            if (back.isNotEmpty()) findMonitors() else publish()
        }
    }

    /** Shows every monitor's number for a few seconds, to tell them apart. */
    override fun identify() {
        if (!DisplayLinkNative.available) return
        handler.post {
            identifyUntil = SystemClock.uptimeMillis() + IDENTIFY_MS
            handler.removeCallbacks(endIdentify)
            handler.postDelayed(endIdentify, IDENTIFY_MS)
            publish()
        }
    }

    /**
     * Invoked, on the displaylink thread, with a monitor's id when it needs its content's current
     * frame again, e.g. after one could not be sent: sources only send changes.
     */
    @Volatile
    override var onFrameWanted: ((String) -> Unit)? = null

    /** Where content for the monitor with [id] goes; frames are dropped while it shows its number. */
    override fun sinkFor(id: String): FrameSink = FrameSink { frame, changed -> liveOutputs[id]?.showContent(frame, changed) }

    /** Whether the monitor with [id] shows content from [sinkFor] (true) or its number (false). */
    override fun setContent(id: String, content: Boolean) {
        if (!DisplayLinkNative.available) return
        handler.post {
            val changed = if (content) contentMonitors.add(id) else contentMonitors.remove(id)
            if (changed) publish()
        }
    }

    override fun setCardNote(id: String, note: String?) {
        if (!DisplayLinkNative.available) return
        handler.post {
            val changed = if (note == null) cardNotes.remove(id) != null else cardNotes.put(id, note) != note
            if (changed) publish()
        }
    }

    override fun setNumbers(numbers: Map<String, Int>) {
        if (!DisplayLinkNative.available) return
        handler.post {
            if (numbers != this.numbers) {
                this.numbers = numbers
                publish()
            }
        }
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
            DisplayLinkNative.HOTPLUG_DISPLAY_REMOVED -> {
                if (offOutputs.remove(id) != null) publish()
                if (id in outputs) loseMonitor(id)
            }
            DisplayLinkNative.HOTPLUG_DEVICE_REMOVED -> {
                if (offOutputs.keys.removeAll { DisplayIds.deviceOf(it) == id }) publish()
                outputs.keys.filter { DisplayIds.deviceOf(it) == id }.forEach(::loseMonitor)
            }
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
        offOutputs.keys.retainAll(ids.toSet())
        var missing = ids.isEmpty()
        for (id in ids.sortedWith(outputs.comparator())) {
            if (id !in outputs && id !in offOutputs && !turnOn(id)) missing = true
        }
        if (missing) pollAgainSoon() else handler.removeCallbacks(pollForMonitor)
        publish()
    }

    private fun turnOn(id: String): Boolean {
        val slot = DisplayLinkNative.nativeOpenDisplay(id)
        if (slot == 0) return false
        val identity = MonitorIdentity.of(id, DisplayLinkNative.nativeDisplayEdid(slot)).let { found ->
            // Identical monitors may report the same serial number; the port tells them apart.
            val taken = identities.values.any { it.key == found.key } || offOutputs.values.any { it.key == found.key }
            if (taken) found.copy(key = "${found.key}@$id") else found
        }
        if (identity.key in offKeys) {
            DisplayLinkNative.nativeCloseDisplay(slot)
            offOutputs[id] = identity
            return true
        }
        val modes = DisplayLinkNative.nativeDisplayModes(slot)?.let(DisplayModes::parse)
        val mode = modes?.choose(requestedModes[identity.key])
        val size = mode?.let { DisplayLinkNative.nativePowerOn(slot, it.width, it.height, it.refreshHz) }
        if (modes == null || mode == null || size == null || size.size != 2) {
            DisplayLinkNative.nativeCloseDisplay(slot)
            return false
        }
        val output = MonitorOutput(id, slot, modes, identity).apply { this.mode = mode.copy(width = size[0], height = size[1]) }
        // Before adding: the map's order reads it.
        identities[id] = identity
        outputs[id] = output
        liveOutputs[id] = output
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
        // After removing: the map's order reads it.
        identities.remove(id)
        liveOutputs.remove(id)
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
        offOutputs.keys.removeAll { adapter.serial == null || DisplayIds.isOnAdapter(it, adapter.serial) }
        // The SDK must give the device back before its file descriptor is closed.
        DisplayLinkNative.nativeDetach(adapter.address.busNumber, adapter.address.deviceAddress, adapter.serial)
        adapter.connection.close()
        scan()
        if (adapters.isNotEmpty() && _enabled.value) waitForMonitor(POLL_INTERVAL_MS)
    }

    /** Updates the published state, and decides which monitor shows LinkDesk and which a card. */
    private fun publish() {
        val firstOutput = outputs.values.firstOrNull()
        val identifying = SystemClock.uptimeMillis() < identifyUntil
        outputs.values.forEachIndexed { index, output ->
            val number = numberOf(output.id, index)
            when {
                output.id in contentMonitors && !identifying -> if (output.cardNumber != 0) {
                    output.showContentFromNowOn()
                    output.frameWanted()
                }
                // Cards show each monitor's place in the order, which changes as monitors come and go.
                output.cardNumber != number || output.cardCaption != caption(output, number, identifying) ->
                    showCard(output, number)
            }
        }
        _offMonitors.value = offOutputs.map { (id, identity) -> OffMonitor(id, identity) }
        _monitors.value = outputs.values.mapIndexedNotNull { index, output ->
            output.mode?.let { MonitorInfo(output.id, output.identity, index + 1, it, output.modes) }
        }
        val firstMode = firstOutput?.mode
        val failed = failure
        _activeSize.value = firstMode?.let { FrameSize(it.width, it.height) }
        _state.value = when {
            firstOutput != null && firstMode != null -> DisplayLinkState.Active(firstMode, firstOutput.modes, outputs.size)
            adapters.isNotEmpty() && !_enabled.value -> DisplayLinkState.Stopped
            adapters.isNotEmpty() -> DisplayLinkState.WaitingForMonitor
            failed != null -> DisplayLinkState.Failed(failed)
            busyAdapters.isNotEmpty() -> DisplayLinkState.AdapterBusy
            _adapterNeedsPermission.value -> DisplayLinkState.PermissionNeeded
            else -> DisplayLinkState.NoAdapter
        }
    }

    // A monitor's number on its card: the one given by setNumbers, else its place here.
    private fun numberOf(id: String, index: Int): Int = numbers[id] ?: (index + 1)

    /** Shows [number] on the monitor, for monitors that show nothing else and while identifying. */
    private fun showCard(output: MonitorOutput, number: Int) {
        val mode = output.mode ?: return
        val caption = caption(output, number, SystemClock.uptimeMillis() < identifyUntil)
        val card = MonitorCard.draw(mode.width, mode.height, number, caption)
        output.showCard(card, number, caption)
        card.recycle()
    }

    // While identifying, a card names the monitor; otherwise it says how to put something on it.
    private fun caption(output: MonitorOutput, number: Int, identifying: Boolean): String = when {
        !identifying -> cardNotes[output.id] ?: context.getString(R.string.monitor_card_caption, number)
        output.identity.name.isNotEmpty() -> context.getString(R.string.monitor_card_identify, number, output.identity.name)
        else -> context.getString(R.string.monitor_card_identify_unnamed, number)
    }

    private fun displayLinkDevices(): List<UsbDevice> =
        usbManager.deviceList.values.filter { it.vendorId == DISPLAYLINK_VENDOR_ID }

    private fun fail(message: String): Boolean {
        Log.w(TAG, message)
        failure = message
        return false
    }

    /** One monitor: sends frames to it and notices when it stops taking them. */
    private inner class MonitorOutput(val id: String, val slot: Int, val modes: DisplayModes, val identity: MonitorIdentity) {
        /** The mode it is on in; null while it is not shown on. */
        @Volatile
        var mode: DisplayMode? = null

        // Guards changing between content and a card, so that a content frame already on its way
        // cannot replace a card drawn meanwhile.
        private val roleLock = Any()

        /** The number its card shows; 0 while it shows content, -1 before either. */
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

        /** From now on it shows content from [sinkFor]. */
        fun showContentFromNowOn() {
            synchronized(roleLock) {
                cardNumber = 0
                reset()
            }
        }

        /** Shows content, unless the monitor shows a card. */
        fun showContent(frame: Bitmap, changed: List<Rect>?) {
            synchronized(roleLock) {
                if (cardNumber == 0) send(frame, changed)
            }
        }

        /** Shows [card], numbered [number], instead of content. */
        /** The text its card shows, while [cardNumber] is above 0. */
        @Volatile
        var cardCaption: String? = null
            private set

        fun showCard(card: Bitmap, number: Int, caption: String) {
            synchronized(roleLock) {
                cardNumber = number
                cardCaption = caption
                reset()
                send(card, null)
            }
        }

        /** Asks for the current picture again: the card, or the content. On the displaylink thread. */
        fun frameWanted() {
            when {
                cardNumber > 0 -> {
                    val index = outputs.keys.indexOf(id)
                    if (index >= 0 && outputs[id] === this) showCard(this, numberOf(id, index))
                }
                cardNumber == 0 -> onFrameWanted?.invoke(id)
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
            // Not shown: the frame is wanted again once a settle succeeds, which is tried again
            // until repeated failures count the monitor as lost.
            frameLost.set(true)
            if (!status.displayLost) handler.postDelayed(settle, SETTLE_DELAY_MS)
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
        const val IDENTIFY_MS = 3_000L
    }
}
