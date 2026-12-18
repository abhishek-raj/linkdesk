package dev.rajab.linkdesk.fl2000

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import java.io.IOException

class Fl2000Exception(message: String) : IOException(message)

/** Which output the adapter has. */
enum class Dongle { VGA, HDMI_IT66121 }

/** One 4-byte I²C read: [ok] if the operation finished and every byte was acknowledged. */
data class I2cResult(val ok: Boolean, val value: Int, val control: Int)

/**
 * Register, I²C and mode-set access to one FL2000DX (see docs/fl2000-protocol.md). Every EP0
 * access goes through one lock, held across multi-step sequences such as an I²C transaction.
 * Blocking; never call on the main thread.
 */
class Fl2000Device(
    private val connection: UsbDeviceConnection,
    /** Interface 0 alt 1, re-selected after every mode set; null when streaming through interface 1. */
    private val streamInterface: UsbInterface?,
) {
    private val lock = Any()
    private var cachedPll: Int? = null

    // 0x8004's sync polarity bits as found at the first init, i.e. the chip's own default.
    private var defaultPolarityBits: Int? = null

    var dongle: Dongle = Dongle.VGA
        private set

    val ite = It66121(this)

    fun read(reg: Int): Int = synchronized(lock) {
        val buf = ByteArray(4)
        val n = connection.controlTransfer(0xC0, REQUEST_READ, 0, reg, buf, 4, TIMEOUT_MS)
        if (n != 4) throw Fl2000Exception("reading register 0x%04X failed (%d)".format(reg, n))
        (buf[0].toInt() and 0xFF) or ((buf[1].toInt() and 0xFF) shl 8) or
            ((buf[2].toInt() and 0xFF) shl 16) or ((buf[3].toInt() and 0xFF) shl 24)
    }

    fun write(reg: Int, value: Int) = synchronized(lock) {
        val buf = byteArrayOf(value.toByte(), (value shr 8).toByte(), (value shr 16).toByte(), (value shr 24).toByte())
        val n = connection.controlTransfer(0x40, REQUEST_WRITE, 0, reg, buf, 4, TIMEOUT_MS)
        if (n != 4) throw Fl2000Exception("writing register 0x%04X failed (%d)".format(reg, n))
    }

    private fun writeChecked(reg: Int, value: Int) = synchronized(lock) {
        write(reg, value)
        val back = read(reg)
        if (back != value) throw Fl2000Exception("register 0x%04X reads 0x%08X after writing 0x%08X".format(reg, back, value))
    }

    // One bit per read-modify-write, as the chip expects for 0x8004.
    fun setBit(reg: Int, bit: Int) = synchronized(lock) { write(reg, read(reg) or (1 shl bit)) }

    fun clearBit(reg: Int, bit: Int) = synchronized(lock) { write(reg, read(reg) and (1 shl bit).inv()) }

    fun status(): VgaStatus = VgaStatus(read(REG_VGA_STATUS))

    /** Reads 4 bytes from [address] starting at [offset] without throwing on a missing ACK. */
    fun i2cReadRaw(address: Int, offset: Int): I2cResult = synchronized(lock) {
        val control = i2cTransaction(address, offset, isRead = true)
        val ok = control and DONE != 0 && (control ushr 24) and 0xF == 0
        I2cResult(ok, if (ok) read(REG_I2C_READ_DATA) else 0, control)
    }

    fun i2cRead(address: Int, offset: Int): Int {
        val result = i2cReadRaw(address, offset)
        if (!result.ok) throw Fl2000Exception("I2C read 0x%02X+0x%02X failed (0x%08X)".format(address, offset, result.control))
        return result.value
    }

    fun i2cWrite(address: Int, offset: Int, value: Int) = synchronized(lock) {
        write(REG_I2C_WRITE_DATA, value)
        val control = i2cTransaction(address, offset, isRead = false)
        if (control and DONE == 0 || (control ushr 24) and 0xF != 0) {
            throw Fl2000Exception("I2C write 0x%02X+0x%02X failed (0x%08X)".format(address, offset, control))
        }
    }

    // Starts one 4-byte transaction and waits for it; returns the final 0x8020 value.
    private fun i2cTransaction(address: Int, offset: Int, isRead: Boolean): Int {
        var v = read(REG_I2C_CONTROL)
        // Keep bit 30 as it is; bit 28 reads 0 but must be written as 1.
        v = v or (1 shl MONITOR_DETECT_BIT)
        v = v and (DONE or (1 shl 17) or (1 shl 16) or 0xFFFF).inv()
        v = v or (address and 0x7F) or ((offset and 0xFF) shl 8)
        if (isRead) v = v or (1 shl 7)
        write(REG_I2C_CONTROL, v)
        val deadline = System.nanoTime() + I2C_TIMEOUT_NS
        while (true) {
            Thread.sleep(1)
            val now = read(REG_I2C_CONTROL)
            if (now and DONE != 0 || System.nanoTime() > deadline) return now
        }
    }

    /** USB link setup, app reset and dongle detection; the first thing after claiming. */
    fun init(log: (String) -> Unit) {
        rejectLowPowerStates()
        appReset()
        val format = read(REG_FORMAT)
        if (defaultPolarityBits == null) defaultPolarityBits = format and POLARITY_MASK
        log("after reset: 0x8004=0x%08X 0x8020=0x%08X 0x802C=0x%08X status %s".format(
            format, read(REG_I2C_CONTROL), read(REG_PLL), status()))
        val id = i2cReadRaw(It66121.ADDRESS, 0)
        dongle = if (id.ok && It66121.isIt66121(id.value)) Dongle.HDMI_IT66121 else Dongle.VGA
        log("I2C 0x4C+0: ok=${id.ok} value=0x%08X control=0x%08X".format(id.value, id.control))
        when (dongle) {
            Dongle.HDMI_IT66121 -> {
                log("dongle: HDMI (IT66121 revision ${id.value ushr 28})")
                ite.powerUp()
            }
            Dongle.VGA -> {
                log("dongle: VGA (internal DAC)")
                // DRM found these monitor-detect enables necessary for VGA sync and harmful on IT66121 dongles.
                setBit(REG_I2C_CONTROL, EDID_DETECT_BIT)
                Thread.sleep(750)
                setBit(REG_I2C_CONTROL, MONITOR_DETECT_BIT)
            }
        }
        clearBit(REG_CTRL3, 10)
    }

    /** The monitor's EDID (base block plus at most one extension), or null if unreadable. */
    fun readEdid(log: (String) -> Unit): ByteArray? = when (dongle) {
        Dongle.HDMI_IT66121 -> ite.readEdid(log)
        Dongle.VGA -> readVgaEdid(log)
    }

    private fun readVgaEdid(log: (String) -> Unit): ByteArray? {
        val dwords = IntArray(EdidAssembly.BLOCK_SIZE / 4)
        for (i in dwords.indices) {
            val result = i2cReadRaw(VGA_EDID_ADDRESS, i * 4)
            if (!result.ok) {
                log("VGA EDID: no answer at offset ${i * 4} (control 0x%08X)".format(result.control))
                return null
            }
            dwords[i] = result.value
            if (i == 1 && !EdidAssembly.headerOk(dwords[0], dwords[1])) {
                log("VGA EDID: bad header 0x%08X 0x%08X".format(dwords[0], dwords[1]))
                return null
            }
            Thread.sleep(10)
        }
        return EdidAssembly.fromDwords(dwords)
    }

    /** The plug-in steps the reference driver runs before showing anything. */
    fun prepareDisplay() {
        clearBit(REG_USB_CTRL, 17)
        rejectLowPowerStates()
    }

    /**
     * Programs [mode] in [format] (bulk pipe, ZLP end-of-frame) with PLL value [pll] and sync
     * [polarity] (null: the chip's default, as found at [init]), then re-selects the streaming interface. HDMI
     * dongles still need [It66121.videoOn] afterwards.
     *
     * A set polarity bit is taken to mean positive sync; that is unverified on hardware.
     */
    fun setMode(
        mode: Fl2000Mode,
        format: PixelFormat,
        pll: Int = mode.pll,
        polarity: SyncPolarity? = null,
    ) = synchronized(lock) {
        val timing = if (dongle == Dongle.HDMI_IT66121) mode.forHdmi() else mode
        if (cachedPll != pll) {
            write(REG_PLL, pll)
            cachedPll = pll
        }
        appReset()
        val readBack = read(REG_PLL)
        if (readBack != pll) {
            cachedPll = null
            throw Fl2000Exception("PLL reads 0x%08X, expected 0x%08X".format(readBack, pll))
        }
        for (bit in intArrayOf(22, 24, 19, 21, 13, 27, 28, 29)) clearBit(REG_ACLK_CTRL, bit)
        setBit(REG_ACLK_CTRL, 28)
        // Never merge these: combined writes corrupted the format latch on real hardware.
        for (bit in intArrayOf(28, 6, 31, 24, 25, 26, 27, 1)) clearBit(REG_FORMAT, bit)
        setBit(REG_FORMAT, 0)
        if (format == PixelFormat.RGB565) setBit(REG_FORMAT, 6)
        // Without a choice, the bits go back to the chip's default (left alone if unknown).
        val polarityBits = when {
            polarity != null ->
                (if (polarity.hPositive) 1 shl H_POSITIVE_BIT else 0) or (if (polarity.vPositive) 1 shl V_POSITIVE_BIT else 0)
            else -> defaultPolarityBits
        }
        if (polarityBits != null) {
            for (bit in intArrayOf(H_POSITIVE_BIT, V_POSITIVE_BIT)) {
                if (polarityBits and (1 shl bit) != 0) setBit(REG_FORMAT, bit) else clearBit(REG_FORMAT, bit)
            }
        }
        setBit(REG_FORMAT, 7)
        writeChecked(REG_H_TIMING1, timing.hTiming1)
        writeChecked(REG_H_TIMING2, timing.hTiming2)
        writeChecked(REG_V_TIMING1, timing.vTiming1)
        writeChecked(REG_V_TIMING2, timing.vTiming2)
        write(REG_ISOCH, read(REG_ISOCH) and 0xC000FFFF.toInt())
        setBit(REG_USB_LINK, 13)
        clearBit(REG_CTRL3, 10)
        if (streamInterface != null && !connection.setInterface(streamInterface)) {
            throw Fl2000Exception("re-selecting interface 0 alt 1 failed")
        }
    }

    fun formatRegister(): Int = read(REG_FORMAT)

    /** DRM's way to clear the sticky underflow/overflow bits: write the observed status back. */
    fun clearFlagsByWriteBack(observed: VgaStatus) = write(REG_VGA_STATUS, observed.value)

    /** EXT's way: pulse 0x8004 bit 12 ("clear line-buffer status"). Unverified. */
    fun clearFlagsByFormatBit() = synchronized(lock) {
        setBit(REG_FORMAT, 12)
        clearBit(REG_FORMAT, 12)
    }

    /** Stops output: mutes HDMI and resets the chip. Call after the transfers have stopped. */
    fun stop() {
        if (dongle == Dongle.HDMI_IT66121) ite.videoOff()
        appReset()
    }

    private fun rejectLowPowerStates() {
        setBit(REG_USB_LINK, 20)
        setBit(REG_USB_LINK, 19)
    }

    private fun appReset() {
        setBit(REG_RESET, 15)
        Thread.sleep(50)
    }

    internal fun setAclkBit(bit: Int, on: Boolean) = if (on) setBit(REG_ACLK_CTRL, bit) else clearBit(REG_ACLK_CTRL, bit)

    internal fun <T> locked(block: () -> T): T = synchronized(lock, block)

    companion object {
        const val VENDOR_ID = 0x1D5C
        const val PRODUCT_ID = 0x2000

        private const val REQUEST_READ = 0x40
        private const val REQUEST_WRITE = 0x41
        private const val TIMEOUT_MS = 2000
        private const val I2C_TIMEOUT_NS = 100_000_000L

        const val REG_USB_LINK = 0x0070
        const val REG_USB_CTRL = 0x0078
        const val REG_VGA_STATUS = 0x8000
        const val REG_FORMAT = 0x8004
        const val REG_H_TIMING1 = 0x8008
        const val REG_H_TIMING2 = 0x800C
        const val REG_V_TIMING1 = 0x8010
        const val REG_V_TIMING2 = 0x8014
        const val REG_ISOCH = 0x801C
        const val REG_I2C_CONTROL = 0x8020
        const val REG_I2C_READ_DATA = 0x8024
        const val REG_I2C_WRITE_DATA = 0x8028
        const val REG_PLL = 0x802C
        const val REG_ACLK_CTRL = 0x803C
        const val REG_RESET = 0x8048
        const val REG_CTRL3 = 0x8088

        // 0x8004 sync polarity bits; set is assumed to mean positive.
        private const val H_POSITIVE_BIT = 2
        private const val V_POSITIVE_BIT = 3
        private const val POLARITY_MASK = (1 shl H_POSITIVE_BIT) or (1 shl V_POSITIVE_BIT)

        private const val DONE = 1 shl 31
        private const val MONITOR_DETECT_BIT = 28
        private const val EDID_DETECT_BIT = 30
        private const val VGA_EDID_ADDRESS = 0x50
    }
}
