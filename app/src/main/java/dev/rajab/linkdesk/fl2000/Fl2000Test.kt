package dev.rajab.linkdesk.fl2000

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import dev.rajab.linkdesk.displaylink.Edid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException
import java.nio.ByteBuffer
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A self-contained bring-up test for a Fresco Logic FL2000DX adapter: opens it, reports what it
 * is, reads the monitor's EDID, then streams a test picture at 1280x720@60 (and 1920x1080@60 on
 * USB 3) for a while and measures whether the phone keeps up. Produces a plain-text report.
 * [takeOver] is called before the test (on its thread) to get LinkDesk's own use of the adapters
 * out of the way, and [giveBack] after it.
 */
class Fl2000Test(
    context: Context,
    private val takeOver: () -> Unit = {},
    private val giveBack: () -> Unit = {},
) {
    data class State(val running: Boolean = false, val report: String = "")

    private val context = context.applicationContext
    private val usbManager = context.getSystemService(UsbManager::class.java)
    private val permissionAction = "${context.packageName}.FL2000_PERMISSION"

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val lines = mutableListOf<String>()

    /** Starts the test on its own thread, unless it is already running. */
    fun start() {
        synchronized(lines) {
            if (_state.value.running) return
            lines.clear()
            _state.value = State(running = true)
        }
        thread(name = "fl2000-test") {
            try {
                takeOver()
                run()
            } catch (e: Exception) {
                log("FAILED: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                giveBack()
                _state.update { it.copy(running = false) }
            }
        }
    }

    private fun log(line: String) {
        Log.i(TAG, line)
        synchronized(lines) {
            lines += line
            val report = lines.joinToString("\n")
            _state.update { it.copy(report = report) }
        }
    }

    private fun run() {
        log("LinkDesk Fresco Logic FL2000 test, ${Instant.now()}")
        log("phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        val device = usbManager.deviceList.values.firstOrNull {
            it.vendorId == Fl2000Device.VENDOR_ID && it.productId == Fl2000Device.PRODUCT_ID
        }
        if (device == null) {
            log("No Fresco Logic adapter (1d5c:2000) is connected.")
            return
        }
        log("adapter: ${device.deviceName}")
        if (!hasPermission(device)) {
            log("USB permission was not granted.")
            return
        }
        log("strings: ${device.manufacturerName} / ${device.productName} / version ${device.version}")
        val connection = usbManager.openDevice(device)
        if (connection == null) {
            log("openDevice failed.")
            return
        }
        try {
            test(device, connection)
        } finally {
            connection.close()
        }
    }

    private fun hasPermission(device: UsbDevice): Boolean {
        if (usbManager.hasPermission(device)) return true
        log("asking for USB permission…")
        val answered = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = answered.countDown()
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(permissionAction), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val intent = Intent(permissionAction).setPackage(context.packageName)
            // Mutable so UsbManager can add the device and the result to the intent.
            val pendingIntent = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_MUTABLE)
            usbManager.requestPermission(device, pendingIntent)
            answered.await(PERMISSION_TIMEOUT_S, TimeUnit.SECONDS)
        } finally {
            context.unregisterReceiver(receiver)
        }
        // The broadcast's extra can be missing; hasPermission() is authoritative.
        return usbManager.hasPermission(device)
    }

    private fun test(device: UsbDevice, connection: UsbDeviceConnection) {
        val raw = connection.rawDescriptors ?: ByteArray(0)
        val bcdUsb = UsbDescriptors.bcdUsb(raw)
        val bcdDevice = UsbDescriptors.bcdDevice(raw)
        log("bcdUSB=%04X bcdDevice=%04X (%s)".format(bcdUsb, bcdDevice, if (bcdDevice == 0x0200) "FL2000DX" else "not 0x0200: older FL2000?"))
        log("raw descriptors (${raw.size} bytes):")
        UsbDescriptors.describe(raw).forEach(::log)
        val interfaces = (0 until device.interfaceCount).map(device::getInterface)
        log("Android's view:")
        for (intf in interfaces) {
            val endpoints = (0 until intf.endpointCount).map(intf::getEndpoint).joinToString { ep ->
                "%02X %s %d/%d".format(ep.address, TRANSFER_TYPES[ep.type and 3], ep.maxPacketSize, ep.interval)
            }
            log("  interface ${intf.id} alt ${intf.alternateSetting} class %02X/%02X/%02X: %s"
                .format(intf.interfaceClass, intf.interfaceSubclass, intf.interfaceProtocol, endpoints.ifEmpty { "no endpoints" }))
        }

        val claimed = mutableListOf<UsbInterface>()
        fun claim(intf: UsbInterface): Boolean = connection.claimInterface(intf, true).also {
            if (it) claimed += intf else log("claiming interface ${intf.id} failed")
        }
        val if0Alt0 = interfaces.firstOrNull { it.id == 0 && it.alternateSetting == 0 }
        val if0Alt1 = interfaces.firstOrNull { it.id == 0 && it.alternateSetting == 1 }
        var streamInterface: UsbInterface? = null
        var endpoint: UsbEndpoint? = null
        var chip: Fl2000Device? = null
        try {
            if (if0Alt1 != null && claim(if0Alt0 ?: if0Alt1)) {
                if (connection.setInterface(if0Alt1)) {
                    endpoint = bulkOut(if0Alt1)
                    streamInterface = if0Alt1
                } else {
                    log("setInterface(interface 0, alt 1) failed")
                }
            }
            if (endpoint == null) {
                val if1 = interfaces.firstOrNull { it.id == 1 && bulkOut(it) != null }
                if (if1 != null && claim(if1)) {
                    endpoint = bulkOut(if1)
                    log("streaming through interface 1 alt ${if1.alternateSetting} instead")
                }
            }
            if (endpoint == null) {
                log("No bulk OUT endpoint to stream to.")
                return
            }
            log("bulk OUT endpoint %02X, max packet %d".format(endpoint.address, endpoint.maxPacketSize))
            interfaces.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE }?.let { storage ->
                // Keeps the phone's storage driver off the fake driver CD; no I/O on it.
                val started = System.nanoTime()
                if (claim(storage)) log("claimed mass-storage interface ${storage.id} in ${elapsedMs(started)} ms")
            }
            val superSpeed = bcdUsb >= 0x0300 || endpoint.maxPacketSize >= 1024
            log("link: ${if (superSpeed) "SuperSpeed (USB 3)" else "High Speed (USB 2): only 640x480 RGB565 fits"}")

            val fl = Fl2000Device(connection, streamInterface)
            chip = fl
            fl.init(::log)
            when (fl.dongle) {
                Dongle.VGA -> log("monitor status: ${fl.status()}")
                Dongle.HDMI_IT66121 -> log("HDMI status: ${fl.ite.describeStatus()}")
            }

            val edidStarted = System.nanoTime()
            val edid = try {
                fl.readEdid(::log)
            } catch (e: IOException) {
                log("EDID read failed: ${e.message}")
                null
            }
            val modes = edid?.let { describeEdid(it, elapsedMs(edidStarted)) }
            if (modes == null) log("No usable EDID: trying the modes anyway.")
            val plan = Fl2000Mode.testPlan(superSpeed) { modes?.offers(it.width, it.height) ?: true }
            log("plan: ${plan.joinToString { "$it ${Fl2000Mode.formatFor(it, superSpeed)}" }}")
            log("Watch the monitor: eight colour bars, a grey ramp, fine vertical lines along the bottom and an orange box stepping across.")

            val verdicts = plan.map { mode ->
                mode to runPhase(fl, connection, endpoint, mode, Fl2000Mode.formatFor(mode, superSpeed), modes?.hdmi ?: true)
            }
            log("")
            log("== summary ==")
            for ((mode, verdict) in verdicts) log("$mode ${Fl2000Mode.formatFor(mode, superSpeed)}: $verdict")
        } finally {
            chip?.let { runCatching { it.stop() }.onFailure { e -> log("stopping failed: ${e.message}") } }
            if (streamInterface != null && if0Alt0 != null) connection.setInterface(if0Alt0)
            claimed.forEach { connection.releaseInterface(it) }
            log("done")
        }
    }

    private fun describeEdid(edid: ByteArray, ms: Long): EdidModes {
        val blocks = edid.size / EdidAssembly.BLOCK_SIZE
        val checksums = (0 until blocks).joinToString { block ->
            val ok = EdidAssembly.checksumOk(edid.copyOfRange(block * EdidAssembly.BLOCK_SIZE, (block + 1) * EdidAssembly.BLOCK_SIZE))
            if (ok) "ok" else "BAD"
        }
        log("EDID: $blocks block(s) in $ms ms, checksum $checksums")
        edid.toList().chunked(16).forEach { row -> log("  " + row.toByteArray().toHex()) }
        val info = Edid.parse(edid)
        if (info != null) {
            log("monitor: ${info.name ?: "(no name)"}, maker ${info.maker}, product %04X, serial %s"
                .format(info.productCode, info.serialText ?: info.serialNumber.toString()))
        } else {
            log("monitor: EDID header not recognised")
        }
        val modes = EdidModes.parse(edid)
        log("60 Hz modes offered: ${modes.modes.sorted().joinToString().ifEmpty { "none found" }}; HDMI sink: ${modes.hdmi}")
        return modes
    }

    private enum class ClearMethod { UNKNOWN, WRITE_BACK, FORMAT_BIT, NONE }

    private fun runPhase(
        fl: Fl2000Device,
        connection: UsbDeviceConnection,
        endpoint: UsbEndpoint,
        mode: Fl2000Mode,
        format: PixelFormat,
        hdmiSink: Boolean,
    ): String {
        log("")
        log("== $mode $format: %.1f MB/s, pixel clock %.3f MHz (PLL 0x%08X), %.2f Hz by formula ==".format(
            mode.bytesPerSecond(format) / 1e6, mode.pixelClockHz / 1e6, mode.pll, mode.refreshHz))
        var started = System.nanoTime()
        val frames = (0 until PATTERN_FRAMES).map { index ->
            val bytes = TestPattern.frame(mode.width, mode.height, format, index, PATTERN_FRAMES)
            ByteBuffer.allocateDirect(bytes.size).put(bytes).also { it.clear() }
        }
        log("test pattern: $PATTERN_FRAMES frames of ${mode.frameBytes(format)} bytes made in ${elapsedMs(started)} ms")

        started = System.nanoTime()
        fl.prepareDisplay()
        fl.setMode(mode, format)
        log("mode set in ${elapsedMs(started)} ms; 0x8004=0x%08X; status %s".format(fl.formatRegister(), fl.status()))
        if (fl.dongle == Dongle.HDMI_IT66121) {
            started = System.nanoTime()
            fl.ite.videoOn(mode, hdmiSink)
            log("HDMI video on (${if (hdmiSink) "HDMI" else "DVI"}) in ${elapsedMs(started)} ms; ${fl.ite.describeStatus()}")
        }

        val streamer = Fl2000Streamer(connection, endpoint, frames, REPEATS_PER_FRAME)
        var result: Fl2000Streamer.Result? = null
        var failure: Throwable? = null
        val streamThread = thread(name = "fl2000-stream") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            try {
                result = streamer.run(PHASE_MS) { second, s ->
                    log("  %2d s: %d frames, %.1f MB".format(second, s.frames, s.bytes / 1e6))
                }
            } catch (e: Throwable) {
                failure = e
            }
        }

        // Watches 0x8000 meanwhile: the frame counter, line-buffer flags and hot-plug events.
        val counter = StatusCounter()
        var clearMethod = ClearMethod.UNKNOWN
        var firstFlag: String? = null
        var iteChecked = fl.dongle != Dongle.HDMI_IT66121
        val pollStart = System.nanoTime()
        try {
            while (streamThread.isAlive) {
                Thread.sleep(POLL_MS)
                val now = System.nanoTime()
                val status = fl.status()
                if (now - pollStart >= WARM_UP_NS) counter.add(status, now)
                if (status.hdmiChanged || status.externalChanged || status.edidChanged) log("  hot-plug event: $status")
                if (status.underflow || status.overflow) {
                    if (firstFlag == null) firstFlag = "%.1f s: %s".format((now - pollStart) / 1e9, status)
                    clearMethod = clearFlags(fl, status, clearMethod)
                }
                if (!iteChecked && now - pollStart >= ITE_CHECK_NS) {
                    iteChecked = true
                    log("  HDMI after 3 s: ${fl.ite.describeStatus()}")
                }
            }
        } catch (e: IOException) {
            log("  reading status failed: ${e.message}")
        } finally {
            streamer.requestStop()
            streamThread.join()
        }

        val r = result
        if (r == null) {
            log("streaming failed: $failure")
            return "FAILED ($failure)"
        }
        val full = r.perSecond.map { it.frames }
        log("sent %.1f MB/s, %.2f frames/s over %.1f s (per second: %s); ZLP via %s".format(
            r.bytesPerSecond / 1e6, r.framesPerSecond, r.seconds,
            if (full.isEmpty()) "-" else "${full.min()}-${full.max()}", r.zlpMethod))
        if (r.shortWrites > 0) log("short writes: ${r.shortWrites}")
        r.error?.let { log("stopped early: $it") }
        log("hardware frame counter: %.2f frames/s".format(counter.hardwareFps))
        log("0x8000 reads after the first second: ${counter.reads}; underflow ${counter.underflowReads}, " +
            "overflow ${counter.overflowReads}, frame dropped ${counter.droppedReads}, halted ${counter.haltedReads}, " +
            "hot-plug ${counter.hotplugReads}")
        log("first line-buffer flag: ${firstFlag ?: "none"}; clearing it worked by: " + when (clearMethod) {
            ClearMethod.UNKNOWN -> "(not needed)"
            ClearMethod.WRITE_BACK -> "writing 0x8000 back"
            ClearMethod.FORMAT_BIT -> "pulsing 0x8004 bit 12"
            ClearMethod.NONE -> "neither way (the flags may be sticky, so the counts above may be reads, not events)"
        })
        val verdict = verdict(r, counter, mode)
        log("verdict: $mode $format: $verdict")
        return verdict
    }

    // The first time a flag shows up, finds out which clearing method works; then keeps using it.
    private fun clearFlags(fl: Fl2000Device, status: VgaStatus, method: ClearMethod): ClearMethod {
        try {
            when (method) {
                ClearMethod.WRITE_BACK -> fl.clearFlagsByWriteBack(status)
                ClearMethod.FORMAT_BIT -> fl.clearFlagsByFormatBit()
                ClearMethod.NONE -> Unit
                ClearMethod.UNKNOWN -> {
                    fl.clearFlagsByWriteBack(status)
                    if (fl.status().let { !it.underflow && !it.overflow }) return ClearMethod.WRITE_BACK
                    fl.clearFlagsByFormatBit()
                    return if (fl.status().let { !it.underflow && !it.overflow }) ClearMethod.FORMAT_BIT else ClearMethod.NONE
                }
            }
        } catch (e: IOException) {
            log("  clearing line-buffer flags failed: ${e.message}")
        }
        return method
    }

    private fun verdict(r: Fl2000Streamer.Result, counter: StatusCounter, mode: Fl2000Mode): String {
        if (r.frames == 0L) return "FAILED: no frame was sent${r.error?.let { " ($it)" } ?: ""}"
        val hardware = counter.hardwareFps.takeIf { it > 0 } ?: mode.refreshHz
        val ratio = r.framesPerSecond / hardware
        val clean = counter.underflowReads == 0 && counter.droppedReads == 0
        val rates = "%.2f of %.2f frames/s".format(r.framesPerSecond, hardware)
        return when {
            r.error != null || r.shortWrites > 0 -> "FAILED after ${r.frames} frames (${r.error ?: "short writes"})"
            ratio > 1.02 -> "frames went out faster than the chip scans them ($rates): frames are probably not delimited"
            ratio >= 0.99 && clean -> "OK, keeps up ($rates)"
            ratio >= 0.99 -> "keeps up ($rates) but the chip reported underflows or dropped frames"
            ratio >= 0.95 -> "marginal ($rates)"
            else -> "too slow ($rates)"
        }
    }

    private fun bulkOut(intf: UsbInterface): UsbEndpoint? = (0 until intf.endpointCount).map(intf::getEndpoint).firstOrNull {
        it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_OUT
    }

    private fun elapsedMs(startNs: Long): Long = (System.nanoTime() - startNs) / 1_000_000

    private companion object {
        const val TAG = "Fl2000Test"
        const val PERMISSION_TIMEOUT_S = 60L
        const val PHASE_MS = 15_000L
        const val PATTERN_FRAMES = 4
        // Each pattern frame is shown this often, so the box steps four times a second.
        const val REPEATS_PER_FRAME = 15
        const val POLL_MS = 100L
        const val WARM_UP_NS = 1_000_000_000L
        const val ITE_CHECK_NS = 3_000_000_000L
        val TRANSFER_TYPES = arrayOf("control", "isochronous", "bulk", "interrupt")
    }
}
