package dev.rajab.linkdesk.fl2000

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
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import dev.rajab.linkdesk.R
import dev.rajab.linkdesk.display.DisplayMode
import dev.rajab.linkdesk.display.FrameSink
import dev.rajab.linkdesk.display.MonitorBackend
import dev.rajab.linkdesk.display.MonitorCard
import dev.rajab.linkdesk.displaylink.DisplayIds
import dev.rajab.linkdesk.displaylink.DisplayModes
import dev.rajab.linkdesk.displaylink.Edid
import dev.rajab.linkdesk.displaylink.MonitorIdentity
import dev.rajab.linkdesk.displaylink.MonitorInfo
import dev.rajab.linkdesk.displaylink.OffMonitor
import dev.rajab.linkdesk.displaylink.UsbAddress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Drives Fresco Logic FL2000DX adapters (USB 1d5c:2000) as monitors, each like a DisplayLink
 * monitor: it shows what is sent to [sinkFor] while [setContent] says it has content, and
 * otherwise its number. See docs/fl2000-protocol.md.
 *
 * Every adapter is opened, initialised and asked for its monitor's EDID on a control thread,
 * which owns all state. The chip has no frame buffer, so each monitor that is on has a thread
 * that streams frames for as long as it is on, sending the latest complete frame again and
 * again; frames from [sinkFor] are converted to the wire format on the caller's thread. While a
 * monitor is on, the control thread reads its status about once a second, for diagnostics and
 * to pace frames by the measured refresh rate. An adapter that fails is closed and tried again
 * a little later.
 */
class Fl2000Output(context: Context) : MonitorBackend {
    private val context = context.applicationContext
    private val usbManager = context.getSystemService(UsbManager::class.java)
    private val controlThread = HandlerThread("fl2000").apply { start() }
    private val handler = Handler(controlThread.looper)
    private val permissionAction = "${context.packageName}.FL2000_OUTPUT_PERMISSION"

    private val _monitors = MutableStateFlow<List<MonitorInfo>>(emptyList())
    override val monitors: StateFlow<List<MonitorInfo>> = _monitors.asStateFlow()

    private val _offMonitors = MutableStateFlow<List<OffMonitor>>(emptyList())
    override val offMonitors: StateFlow<List<OffMonitor>> = _offMonitors.asStateFlow()

    private val _needsPermission = MutableStateFlow(false)

    /** Whether a connected adapter still needs the user's permission. */
    val needsPermission: StateFlow<Boolean> = _needsPermission.asStateFlow()

    private val _onUsb2 = MutableStateFlow(false)

    /** Whether an adapter in use is connected through USB 2, which only fits 640x480. */
    val onUsb2: StateFlow<Boolean> = _onUsb2.asStateFlow()

    @Volatile
    override var onFrameWanted: ((String) -> Unit)? = null

    // The user's chosen modes and the monitors switched off, by monitor key.
    @Volatile
    private var requestedModes: Map<String, DisplayMode> = emptyMap()

    @Volatile
    private var offKeys: Set<String> = emptySet()

    @Volatile
    private var options = Fl2000Options()

    // Confined to the control thread.
    private val adapters = linkedMapOf<String, Adapter>()
    private var numbers: Map<String, Int> = emptyMap()
    private val contentMonitors = mutableSetOf<String>()

    // What a monitor's card says instead of the usual caption, by monitor id. Control thread.
    private val cardNotes = mutableMapOf<String, String>()
    private var identifyUntil = 0L
    private val endIdentify = Runnable { publish() }
    private val pollStatus = Runnable { pollStatus() }
    private var enabled = true

    // While the adapter test runs, it has the adapters.
    private var paused = false

    // The monitors that are on, by id, for frame threads.
    private val live = ConcurrentHashMap<String, Screen>()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_DETACHED ->
                    device?.takeIf(::isFl2000)?.let { handler.post { onDetached(it.deviceName) } }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> if (device == null || isFl2000(device)) rescan()
                // The result is re-checked with hasPermission(), which is authoritative.
                permissionAction -> rescan()
            }
        }
    }

    /** Starts watching for adapters. */
    fun start() {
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
        handler.post(::scan)
    }

    /** Shows Android's USB permission dialog for a connected adapter that needs it. */
    fun requestPermission() {
        val device = fl2000Devices().firstOrNull { !usbManager.hasPermission(it) }
        if (device == null) {
            rescan()
            return
        }
        val intent = Intent(permissionAction).setPackage(context.packageName)
        // Mutable so UsbManager can add the device and the result to the intent.
        val pendingIntent = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_MUTABLE)
        usbManager.requestPermission(device, pendingIntent)
    }

    /** Starts or stops driving the adapters; stopped, they are released. */
    fun setEnabled(enabled: Boolean) {
        handler.post {
            this.enabled = enabled
            if (enabled) scan() else releaseAll()
        }
    }

    /** Releases every adapter, for the adapter test, until [resumeAfterTest]. Blocks; not on the main thread. */
    fun releaseForTest() {
        val released = CountDownLatch(1)
        handler.post {
            paused = true
            releaseAll()
            released.countDown()
        }
        released.await(RELEASE_TIMEOUT_S, TimeUnit.SECONDS)
    }

    /** Takes the adapters back after [releaseForTest]. */
    fun resumeAfterTest() {
        handler.post {
            paused = false
            scan()
        }
    }

    override fun setRequestedModes(modes: Map<String, DisplayMode>) {
        if (modes == requestedModes) return
        requestedModes = modes
        handler.post {
            for (adapter in adapters.values.toList()) {
                val screen = adapter.screen ?: continue
                if (adapter.choose(modes) != screen.mode) restartScreen(adapter)
            }
            publish()
        }
    }

    /** Applies the Fresco Logic troubleshooting settings; monitors that are on start again with them. */
    fun setOptions(options: Fl2000Options) {
        if (options == this.options) return
        this.options = options
        handler.post {
            for (adapter in adapters.values.toList()) if (adapter.screen != null) restartScreen(adapter)
            publish()
        }
    }

    override fun setOffMonitors(keys: Set<String>) {
        if (keys == offKeys) return
        offKeys = keys
        handler.post {
            for (adapter in adapters.values.toList()) {
                val key = adapter.identity?.key ?: continue
                if (key in keys && !adapter.off) {
                    closeLink(adapter)
                    handler.removeCallbacks(adapter.retry)
                    adapter.off = true
                } else if (key !in keys && adapter.off) {
                    adapter.off = false
                    bringUp(adapter)
                }
            }
            publish()
        }
    }

    /** Monitors here are in port order; [setNumbers] gives them their place among all monitors. */
    override fun setOrder(order: List<String>) = Unit

    override fun setNumbers(numbers: Map<String, Int>) {
        handler.post {
            if (numbers != this.numbers) {
                this.numbers = numbers
                publish()
            }
        }
    }

    override fun identify() {
        handler.post {
            identifyUntil = SystemClock.uptimeMillis() + IDENTIFY_MS
            handler.removeCallbacks(endIdentify)
            handler.postDelayed(endIdentify, IDENTIFY_MS)
            publish()
        }
    }

    override fun sinkFor(id: String): FrameSink = FrameSink { frame, changed -> live[id]?.showContent(frame, changed) }

    override fun setContent(id: String, content: Boolean) {
        handler.post {
            val changed = if (content) contentMonitors.add(id) else contentMonitors.remove(id)
            if (changed) publish()
        }
    }

    override fun setCardNote(id: String, note: String?) {
        handler.post {
            val changed = if (note == null) cardNotes.remove(id) != null else cardNotes.put(id, note) != note
            if (changed) publish()
        }
    }

    /** Each adapter: what it is, its mode, frames sent and what converting pictures costs. */
    fun summary(): String {
        var text = "busy"
        val done = CountDownLatch(1)
        handler.post {
            text = adapters.values.joinToString(" | ") { it.describe() }.ifEmpty { "no adapter in use" }
            if (paused) text += " (released for the adapter test)"
            done.countDown()
        }
        done.await(SUMMARY_TIMEOUT_S, TimeUnit.SECONDS)
        return text
    }

    private fun scan() {
        if (!enabled || paused) {
            _needsPermission.value = false
            publish()
            return
        }
        val devices = fl2000Devices()
        val present = devices.map { it.deviceName }.toSet()
        // An adapter unplugged without a broadcast.
        adapters.keys.filter { it !in present }.forEach(::onDetached)
        var needsPermission = false
        for (device in devices) {
            if (device.deviceName in adapters) continue
            if (!usbManager.hasPermission(device)) {
                needsPermission = true
                continue
            }
            val adapter = Adapter(device)
            adapters[device.deviceName] = adapter
            bringUp(adapter)
        }
        _needsPermission.value = needsPermission
        publish()
    }

    /** Opens the adapter if needed and turns its monitor on, unless the user switched it off. */
    private fun bringUp(adapter: Adapter) {
        handler.removeCallbacks(adapter.retry)
        try {
            if (adapter.link == null) connect(adapter)
            val key = adapter.identity?.key
            if (key != null && key in offKeys) {
                closeLink(adapter)
                adapter.off = true
            } else if (adapter.screen == null) {
                startScreen(adapter)
            }
        } catch (e: Exception) {
            fail(adapter, "${e.javaClass.simpleName}: ${e.message}")
        }
        publish()
    }

    /** Opens, claims and initialises the adapter and reads its monitor's EDID. */
    private fun connect(adapter: Adapter) {
        val device = adapter.device
        val connection = usbManager.openDevice(device) ?: throw Fl2000Exception("openDevice failed")
        val claimed = mutableListOf<UsbInterface>()
        val interfaces = (0 until device.interfaceCount).map(device::getInterface)
        val if0Alt0 = interfaces.firstOrNull { it.id == 0 && it.alternateSetting == 0 }
        val if0Alt1 = interfaces.firstOrNull { it.id == 0 && it.alternateSetting == 1 }
        var streamInterface: UsbInterface? = null
        var endpoint: UsbEndpoint? = null
        if (if0Alt1 != null) {
            val first = if0Alt0 ?: if0Alt1
            if (connection.claimInterface(first, true)) {
                claimed += first
                if (connection.setInterface(if0Alt1)) {
                    endpoint = bulkOut(if0Alt1)
                    streamInterface = if0Alt1
                }
            }
        }
        if (endpoint == null) {
            val if1 = interfaces.firstOrNull { it.id == 1 && bulkOut(it) != null }
            if (if1 != null && connection.claimInterface(if1, true)) {
                claimed += if1
                endpoint = bulkOut(if1)
            }
        }
        if (endpoint == null) {
            claimed.forEach { connection.releaseInterface(it) }
            connection.close()
            throw Fl2000Exception("no bulk OUT endpoint to stream to")
        }
        // Keeps the phone's storage driver off the fake driver CD; no I/O on it.
        interfaces.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE }?.let {
            if (connection.claimInterface(it, true)) claimed += it
        }
        val chip = Fl2000Device(connection, streamInterface)
        val link = Link(connection, claimed, streamInterface, if0Alt0, endpoint, chip)
        adapter.link = link
        val raw = connection.rawDescriptors ?: ByteArray(0)
        adapter.superSpeed = UsbDescriptors.bcdUsb(raw) >= 0x0300 || endpoint.maxPacketSize >= 1024
        if (adapter.id.isEmpty()) adapter.id = idFor(device)
        val log: (String) -> Unit = { line -> Log.i(TAG, "${adapter.id}: $line") }
        chip.init(log)
        val edid = try {
            chip.readEdid(log)
        } catch (e: IOException) {
            log("EDID read failed: ${e.message}")
            null
        }?.takeIf { Edid.parse(it) != null }
        adapter.edidKnown = edid != null
        val modes = edid?.let(EdidModes::parse)
        adapter.edidModes = modes
        adapter.hdmiSink = modes?.hdmi ?: true
        adapter.offered = Fl2000Mode.offered(modes, adapter.superSpeed)
        adapter.identity = MonitorIdentity.of(adapter.id, edid).let { found ->
            // Identical monitors may report the same serial number; the adapter tells them apart.
            val taken = adapters.values.any { it !== adapter && it.identity?.key == found.key }
            if (taken) found.copy(key = "${found.key}@${adapter.id}") else found
        }
        log("${chip.dongle}, ${if (adapter.superSpeed) "USB 3" else "USB 2"}, monitor ${adapter.identity}, offers ${adapter.offered}")
    }

    // A name for the adapter, unique among those connected: its USB serial number, else its address.
    private fun idFor(device: UsbDevice): String {
        val serial = runCatching { device.serialNumber }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        val serialTaken = serial != null && adapters.values.any { it.id == "$ID_PREFIX$serial" }
        if (serial != null && !serialTaken) return "$ID_PREFIX$serial"
        val address = UsbAddress.fromDeviceName(device.deviceName)
        return ID_PREFIX + (address?.let { "${it.busNumber}-${it.deviceAddress}" } ?: device.deviceName.substringAfterLast('/'))
    }

    /** Sets the mode and starts streaming; the monitor shows black until a picture arrives. */
    private fun startScreen(adapter: Adapter) {
        val link = adapter.link ?: return
        val mode = adapter.choose(requestedModes)
        val format = Fl2000Mode.formatFor(mode, adapter.superSpeed)
        val options = options
        val pll = mode.pll(options.exactClocks)
        // Only the VGA DAC's sync is in question; HDMI dongles keep the chip's default, which works.
        val polarity = if (link.chip.dongle == Dongle.VGA) {
            options.syncPolarity.resolve(mode.standardPolarity(adapter.edidModes))
        } else {
            null
        }
        val started = SystemClock.elapsedRealtime()
        link.chip.prepareDisplay()
        link.chip.setMode(mode, format, pll, polarity)
        if (link.chip.dongle == Dongle.HDMI_IT66121) link.chip.ite.videoOn(mode, adapter.hdmiSink)
        val frames = WireFrames(mode.width, mode.height, format)
        val stream = Fl2000Stream(link.connection, link.endpoint, frames, mode.refreshHz(pll), options.paceFrames)
        val setup = Setup(pll, polarity)
        val screen = Screen(mode, format, setup, frames, stream) {
            handler.postDelayed({ redrawDropped(adapter) }, REDRAW_DELAY_MS)
        }
        adapter.screen = screen
        live[adapter.id] = screen
        screen.thread = thread(name = "fl2000-${adapter.id}") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            val error = try {
                stream.run()
            } catch (e: Exception) {
                "${e.javaClass.simpleName}: ${e.message}"
            }
            if (error != null) handler.post { if (adapter.screen === screen) fail(adapter, "streaming stopped: $error") }
        }
        handler.removeCallbacks(pollStatus)
        handler.postDelayed(pollStatus, POLL_MS)
        Log.i(TAG, "${adapter.id}: showing $mode $format, $setup, ${stream.describePacing()}, " +
            "after ${SystemClock.elapsedRealtime() - started} ms")
    }

    private fun restartScreen(adapter: Adapter) {
        stopScreen(adapter)
        try {
            startScreen(adapter)
        } catch (e: Exception) {
            fail(adapter, "switching to ${adapter.choose(requestedModes)} failed: ${e.message}")
        }
    }

    // Reads 0x8000 of each adapter that streams, by control transfer: for the frame counter, which
    // gives the real refresh rate, and the line buffer's underflow and overflow flags, which it
    // tries to clear by writing the status back (§10.3). Runs while any monitor is on.
    private fun pollStatus() {
        var streaming = false
        for (adapter in adapters.values) {
            val screen = adapter.screen ?: continue
            val chip = adapter.link?.chip ?: continue
            streaming = true
            val log: (String) -> Unit = { Log.i(TAG, "${adapter.id}: $it") }
            try {
                val before = System.nanoTime()
                val status = chip.status()
                screen.stats.add(status, (before + System.nanoTime()) / 2)?.let(log)
                if (status.underflow || status.overflow) {
                    chip.clearFlagsByWriteBack(status)
                    screen.stats.afterClear(chip.status())?.let(log)
                }
                screen.stats.refreshHz?.let(screen.stream::setMeasuredRefresh)
                screen.pollFailed = false
            } catch (e: IOException) {
                if (!screen.pollFailed) Log.w(TAG, "${adapter.id}: reading the status failed: ${e.message}")
                screen.pollFailed = true
            }
        }
        if (streaming) handler.postDelayed(pollStatus, POLL_MS)
    }

    private fun stopScreen(adapter: Adapter) {
        val screen = adapter.screen ?: return
        adapter.screen = null
        live.remove(adapter.id, screen)
        screen.stream.requestStop()
        screen.frames.close()
        screen.thread?.join(STOP_TIMEOUT_MS)
        Log.i(TAG, "${adapter.id}: stopped; ${screen.describe()}")
    }

    /** Stops the monitor and releases the adapter; it stays listed. */
    private fun closeLink(adapter: Adapter) {
        stopScreen(adapter)
        val link = adapter.link ?: return
        adapter.link = null
        runCatching { link.chip.stop() }.onFailure { Log.w(TAG, "${adapter.id}: stopping failed: ${it.message}") }
        if (link.streamInterface != null && link.if0Alt0 != null) runCatching { link.connection.setInterface(link.if0Alt0) }
        link.claimed.forEach { runCatching { link.connection.releaseInterface(it) } }
        link.connection.close()
    }

    // Logs what went wrong, releases the adapter and tries again later, less often each time.
    private fun fail(adapter: Adapter, message: String) {
        Log.w(TAG, "${adapter.id.ifEmpty { adapter.deviceName }}: $message")
        adapter.lastError = message
        // A monitor that worked for a while starts over with quick retries.
        if ((adapter.screen?.ageMs ?: 0) > WORKED_MS) adapter.failures = 0
        closeLink(adapter)
        adapter.failures++
        val delay = (RETRY_MS shl (adapter.failures - 1).coerceAtMost(4)).coerceAtMost(MAX_RETRY_MS)
        handler.removeCallbacks(adapter.retry)
        handler.postDelayed(adapter.retry, delay)
        publish()
    }

    private fun onDetached(deviceName: String) {
        val adapter = adapters.remove(deviceName) ?: return
        handler.removeCallbacks(adapter.retry)
        closeLink(adapter)
        contentMonitors.remove(adapter.id)
        cardNotes.remove(adapter.id)
        Log.i(TAG, "${adapter.id.ifEmpty { deviceName }}: unplugged")
        publish()
    }

    private fun releaseAll() {
        for (adapter in adapters.values) {
            handler.removeCallbacks(adapter.retry)
            closeLink(adapter)
        }
        adapters.clear()
        live.clear()
        publish()
    }

    /** Updates the published state, and decides which monitor shows content and which a card. */
    private fun publish() {
        val identifying = SystemClock.uptimeMillis() < identifyUntil
        val on = adapters.values.filter { it.screen != null }.sortedWith(compareBy(DisplayIds.ORDER) { it.id })
        on.forEachIndexed { index, adapter ->
            val screen = adapter.screen ?: return@forEachIndexed
            val number = numbers[adapter.id] ?: (index + 1)
            when {
                adapter.id in contentMonitors && !identifying -> if (screen.cardNumber != 0) {
                    screen.showContentFromNowOn()
                    onFrameWanted?.invoke(adapter.id)
                }
                screen.cardNumber != number || screen.cardCaption != caption(adapter, number, identifying) ->
                    showCard(adapter, screen, number, identifying)
            }
        }
        _monitors.value = on.mapIndexedNotNull { index, adapter ->
            val screen = adapter.screen ?: return@mapIndexedNotNull null
            val identity = adapter.identity ?: return@mapIndexedNotNull null
            MonitorInfo(adapter.id, identity, index + 1, screen.mode.displayMode, adapter.displayModes())
        }
        _offMonitors.value = adapters.values
            .filter { it.off && it.identity != null }
            .sortedWith(compareBy(DisplayIds.ORDER) { it.id })
            .map { OffMonitor(it.id, it.identity!!) }
        _onUsb2.value = adapters.values.any { it.identity != null && !it.superSpeed }
    }

    // A picture for [adapter]'s screen was dropped: ask for the content again, or redraw the card.
    private fun redrawDropped(adapter: Adapter) {
        val screen = adapter.screen ?: return
        if (screen.cardNumber == 0) {
            onFrameWanted?.invoke(adapter.id)
        } else {
            screen.forgetCard()
            publish()
        }
    }

    private fun showCard(adapter: Adapter, screen: Screen, number: Int, identifying: Boolean) {
        val caption = caption(adapter, number, identifying)
        val card = MonitorCard.draw(screen.mode.width, screen.mode.height, number, caption)
        screen.showCard(card, number, caption)
        card.recycle()
    }

    // While identifying, a card names the monitor; otherwise it says how to put something on it,
    // or why it no longer shows what it did (a note).
    private fun caption(adapter: Adapter, number: Int, identifying: Boolean): String {
        val name = adapter.identity?.name.orEmpty()
        return when {
            !identifying -> cardNotes[adapter.id] ?: context.getString(R.string.monitor_card_caption, number)
            name.isNotEmpty() -> context.getString(R.string.monitor_card_identify, number, name)
            else -> context.getString(R.string.monitor_card_identify_unnamed, number)
        }
    }

    private fun fl2000Devices(): List<UsbDevice> = usbManager.deviceList.values.filter(::isFl2000)

    private fun isFl2000(device: UsbDevice): Boolean =
        device.vendorId == Fl2000Device.VENDOR_ID && device.productId == Fl2000Device.PRODUCT_ID

    private fun bulkOut(intf: UsbInterface): UsbEndpoint? = (0 until intf.endpointCount).map(intf::getEndpoint).firstOrNull {
        it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_OUT
    }

    /** An open adapter. */
    private class Link(
        val connection: UsbDeviceConnection,
        val claimed: List<UsbInterface>,
        val streamInterface: UsbInterface?,
        val if0Alt0: UsbInterface?,
        val endpoint: UsbEndpoint,
        val chip: Fl2000Device,
    )

    /** A connected adapter and its monitor. Confined to the control thread. */
    private inner class Adapter(val device: UsbDevice) {
        val deviceName: String = device.deviceName
        var id = ""
        var identity: MonitorIdentity? = null
        var edidKnown = false
        var edidModes: EdidModes? = null
        var hdmiSink = true
        var superSpeed = true
        var offered: List<Fl2000Mode> = listOf(Fl2000Mode.VGA_640x480)
        var link: Link? = null
        var screen: Screen? = null
        var off = false
        var failures = 0
        var lastError: String? = null

        val retry = Runnable {
            if (adapters[deviceName] === this && screen == null && !off && enabled && !paused) bringUp(this)
        }

        fun choose(modes: Map<String, DisplayMode>): Fl2000Mode =
            Fl2000Mode.choose(offered, identity?.key?.let(modes::get), edidKnown)

        fun displayModes(): DisplayModes =
            DisplayModes(Fl2000Mode.choose(offered, null, edidKnown).displayMode, offered.map { it.displayMode })

        fun describe(): String = buildString {
            append(id.ifEmpty { deviceName }).append(' ').append(deviceName)
            link?.let { append(' ').append(it.chip.dongle) }
            append(if (superSpeed) " usb3" else " usb2")
            when {
                off -> append(" off")
                screen != null -> append(' ').append(screen?.describe())
                else -> append(" not running (failures=$failures)")
            }
            lastError?.let { append(" lastError=").append(it) }
        }
    }

    /** How a mode was programmed: its PLL value and sync polarity (null: the chip's default). */
    private data class Setup(val pll: Int, val polarity: SyncPolarity?) {
        override fun toString(): String =
            "PLL 0x%08X (%.3f MHz), sync %s".format(pll, Pll.frequencyHz(pll) / 1e6, polarity ?: "chip default")
    }

    /** A monitor that is on: its mode, its frames, the thread streaming them and what its status showed. */
    private class Screen(
        val mode: Fl2000Mode,
        val format: PixelFormat,
        val setup: Setup,
        val frames: WireFrames,
        val stream: Fl2000Stream,
        /** A picture could not be converted: the current one is wanted again. Any thread. */
        private val onDropped: () -> Unit,
    ) {
        var thread: Thread? = null
        private val startedAt = SystemClock.elapsedRealtime()

        /** What reading the status showed; on the control thread. */
        val stats = ScanoutStats()

        /** Whether the last status read failed, so a failure is logged once. */
        var pollFailed = false

        val ageMs: Long get() = SystemClock.elapsedRealtime() - startedAt

        // Guards changing between content and a card, so that a content frame already on its way
        // cannot replace a card drawn meanwhile.
        private val roleLock = Any()

        /** The number its card shows; 0 while it shows content, -1 before either. */
        @Volatile
        var cardNumber = -1
            private set

        /** The text its card shows, while [cardNumber] is above 0. */
        @Volatile
        var cardCaption: String? = null
            private set

        fun showContentFromNowOn() = synchronized(roleLock) {
            cardNumber = 0
            frames.convertWholeNext()
        }

        fun showContent(frame: Bitmap, changed: List<Rect>?) = synchronized(roleLock) {
            if (cardNumber == 0) convert(frame, changed)
        }

        fun showCard(card: Bitmap, number: Int, caption: String) = synchronized(roleLock) {
            cardNumber = number
            cardCaption = caption
            convert(card, null)
        }

        private fun convert(frame: Bitmap, changed: List<Rect>?) {
            val written = try {
                frames.update(frame, changed)
            } catch (e: RuntimeException) {
                Log.w(TAG, "converting a frame failed", e)
                frames.convertWholeNext()
                false
            }
            if (!written) onDropped()
        }

        /** Forgets which card it shows, so the next update draws it again. */
        fun forgetCard() = synchronized(roleLock) {
            if (cardNumber > 0) cardCaption = null
        }

        fun describe(): String {
            val seconds = (SystemClock.elapsedRealtime() - startedAt) / 1000.0
            val sent = stream.framesSent
            val pictures = frames.converted
            val averageMs = if (pictures > 0) frames.convertNanos / pictures / 1e6 else 0.0
            val averagePixels = if (pictures > 0) frames.convertedPixels / pictures else 0
            return ("%s %s %s %.0f s: sent %d frames (%.1f/s), ZLP via %s, %s; %s; " +
                "%d pictures converted, avg %.2f ms max %.2f ms, avg %d px")
                .format(mode, format, setup, seconds, sent, if (seconds > 0) sent / seconds else 0.0, stream.zlpMethod,
                    stream.describePacing(), stats.describe(), pictures, averageMs, frames.maxConvertNanos / 1e6, averagePixels)
        }
    }

    private companion object {
        const val TAG = "Fl2000Output"
        const val ID_PREFIX = "FL2K_"
        const val IDENTIFY_MS = 3_000L
        const val REDRAW_DELAY_MS = 100L
        const val RETRY_MS = 2_000L
        const val MAX_RETRY_MS = 30_000L
        const val WORKED_MS = 60_000L
        const val STOP_TIMEOUT_MS = 5_000L
        const val RELEASE_TIMEOUT_S = 15L
        const val SUMMARY_TIMEOUT_S = 3L
        const val POLL_MS = 1_000L
    }
}
