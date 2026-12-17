package dev.rajab.linkdesk.fl2000

/**
 * The ITE IT66121 HDMI transmitter on HDMI dongles, reached through the FL2000's I²C master. Its
 * registers are bytes; every access moves the aligned 4-byte group around them.
 */
class It66121(private val device: Fl2000Device) {
    fun read(reg: Int): Int = (device.i2cRead(ADDRESS, reg and 0xFC) ushr (8 * (reg and 3))) and 0xFF

    fun write(reg: Int, value: Int) = device.locked {
        val aligned = reg and 0xFC
        val shift = 8 * (reg and 3)
        val old = device.i2cRead(ADDRESS, aligned)
        device.i2cWrite(ADDRESS, aligned, (old and (0xFF shl shift).inv()) or ((value and 0xFF) shl shift))
    }

    /** Sets the bits of [reg] in [mask] to those of [value]. */
    fun update(reg: Int, mask: Int, value: Int) = device.locked {
        write(reg, (read(reg) and mask.inv()) or (value and mask))
    }

    private fun bank(n: Int) = write(REG_BANK, n)

    /** Software reset, then the power-up table. */
    fun powerUp() {
        update(REG_RESET, 0x20, 0x20)
        Thread.sleep(300)
        for ((reg, mask, value) in POWER_UP) update(reg, mask, value)
    }

    /** SYS_STATUS (0x0E): bit 6 hot-plug, bit 5 RxSense, bit 4 video stable. */
    fun systemStatus(): Int = read(REG_SYS_STATUS)

    fun describeStatus(): String {
        val s = systemStatus()
        return "0x%02X hot-plug=%b rx-sense=%b video-stable=%b".format(s, s and 0x40 != 0, s and 0x20 != 0, s and 0x10 != 0)
    }

    /** Waits up to [timeoutMs] for the monitor's hot-plug signal. */
    fun waitForHotPlug(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            if (systemStatus() and 0x40 != 0) return true
            if (System.currentTimeMillis() > deadline) return false
            Thread.sleep(100)
        }
    }

    /** Block 0 and, if announced, block 1 of the monitor's EDID through the ITE's DDC master. */
    fun readEdid(log: (String) -> Unit): ByteArray? {
        if (!waitForHotPlug(3000)) log("HDMI: no hot-plug signal after 3 s; reading EDID anyway")
        ddcPrepare(log)
        val block0 = EdidAssembly.iteBlock(0, ::ddcBurst)
        val extensions = block0[126].toInt() and 0xFF
        if (extensions == 0) return block0
        if (extensions > 1) log("HDMI EDID: $extensions extension blocks; reading only the first")
        return block0 + EdidAssembly.iteBlock(1, ::ddcBurst)
    }

    private fun ddcPrepare(log: (String) -> Unit) {
        if (read(REG_DDC_HANG) and 0x04 != 0) {
            log("HDMI: DDC bus hung; aborting")
            update(0x20, 0x01, 0x00)
            update(REG_RESET, 0x01, 0x01)
            write(REG_DDC_MASTER, 0x01)
            repeat(2) {
                write(REG_DDC_COMMAND, DDC_ABORT)
                for (attempt in 0 until 200) {
                    if (read(REG_DDC_STATUS) and 0xB8 != 0) break
                    Thread.sleep(50)
                }
            }
        }
        write(REG_DDC_MASTER, 0x01)
        write(REG_DDC_COMMAND, DDC_CLEAR_FIFO)
        bank(0)
    }

    // One EDID burst: count − 3 bytes starting at offset + 3 (the first three are lost).
    private fun ddcBurst(segment: Int, offset: Int, count: Int): ByteArray = device.locked {
        repeat(2) {
            update(REG_DDC_MASTER, 0x01, 0x01)
            write(REG_DDC_COMMAND, DDC_ABORT)
        }
        write(REG_DDC_COMMAND, DDC_CLEAR_FIFO)
        device.i2cWrite(ADDRESS, REG_DDC_MASTER, le(0x01, 0xA0, offset, count))
        device.i2cWrite(ADDRESS, 0x14, le(segment, DDC_EDID_READ, offset, count))
        Thread.sleep(10)
        ByteArray(count - 3) { read(REG_DDC_FIFO).toByte() }
    }

    /** Video on for [mode] after the FL2000 mode set: AVI InfoFrame, input format, AFE, unmute. */
    fun videoOn(mode: Fl2000Mode, hdmiSink: Boolean) {
        device.setAclkBit(25, true)
        try {
            avMute(true)
            bank(1)
            val avi = aviInfoFrame(mode.vic)
            for (k in 0 until 3) {
                device.i2cWrite(ADDRESS, 0x58 + 4 * k, le(avi[4 * k], avi[4 * k + 1], avi[4 * k + 2], avi[4 * k + 3]))
            }
            write(0x64, avi[12].toInt())
            write(0x65, avi[13].toInt())
            bank(0)
            write(0xCD, 0x03)

            write(REG_RESET, 0x09)
            update(0x70, 0xFD, 0x01) // RGB input, no clock divide, 656, embedded sync or DDR
            update(REG_BANK, 0x10, 0x10)
            update(0x72, 0xE3, 0x00) // no colour-space conversion
            write(0xC0, if (hdmiSink) 1 else 0)
            write(0x61, 0x10)
            if (mode.pixelClockHz > 80e6) {
                update(0x62, 0x90, 0x80)
                update(0x64, 0x89, 0x80)
                update(0x68, 0x10, 0x00)
            } else {
                update(0x62, 0x90, 0x10)
                update(0x64, 0x89, 0x09)
                update(0x68, 0x10, 0x10)
            }
            update(REG_RESET, 0x28, 0x00)
            write(0x61, 0x00)
            write(REG_RESET, 0x01)
            bank(0)
            write(0x61, 0x00)
            avMute(false)
        } finally {
            device.setAclkBit(25, false)
        }
    }

    fun videoOff() {
        avMute(true)
        write(0x61, 0x10)
    }

    private fun avMute(on: Boolean) {
        bank(0)
        update(0xC1, 0x01, if (on) 0x01 else 0x00)
        write(0xC6, 0x03)
    }

    companion object {
        const val ADDRESS = 0x4C

        private const val REG_RESET = 0x04
        private const val REG_DDC_HANG = 0x06
        private const val REG_SYS_STATUS = 0x0E
        private const val REG_BANK = 0x0F
        private const val REG_DDC_MASTER = 0x10
        private const val REG_DDC_COMMAND = 0x15
        private const val REG_DDC_STATUS = 0x16
        private const val REG_DDC_FIFO = 0x17
        private const val DDC_EDID_READ = 0x03
        private const val DDC_CLEAR_FIFO = 0x09
        private const val DDC_ABORT = 0x0F

        // (register, mask, value), in order.
        private val POWER_UP = listOf(
            Triple(0x0F, 0x78, 0x38),
            Triple(0x05, 0x01, 0x00),
            Triple(0x61, 0x20, 0x00),
            Triple(0x62, 0x44, 0x00),
            Triple(0x64, 0x40, 0x00),
            Triple(0x61, 0x10, 0x00),
            Triple(0x62, 0x08, 0x08),
            Triple(0x64, 0x04, 0x04),
            Triple(0x6A, 0xFF, 0x70),
            Triple(0x66, 0xFF, 0x1F),
            Triple(0x63, 0xFF, 0x38),
            Triple(0x0F, 0x78, 0x08),
        )

        /** Whether the dword at ITE offset 0 is the IT66121's vendor and device id. */
        fun isIt66121(id: Int): Boolean = id and 0xFFFF == 0x4954 && (id ushr 16) and 0xFFF == 0x612

        /**
         * The AVI InfoFrame bytes for registers 0x58-0x65 (bank 1): DB1-DB5, the checksum, then
         * DB6-DB13. RGB, full range for PC modes, 16:9 BT.709 for 720p and 1080p.
         */
        fun aviInfoFrame(vic: Int): ByteArray {
            val wide = vic == 4 || vic == 16
            val db = IntArray(13)
            db[0] = 0x10
            db[1] = 0x08 or ((if (wide) 2 else 1) shl 4) or ((if (wide) 2 else 1) shl 6)
            db[2] = if (vic == 0) 0x08 else 0x00
            db[3] = vic
            val checksum = (0x100 - (db.sum() + 0x82 + 0x02 + 0x0D)) and 0xFF
            val bytes = db.take(5) + checksum + db.drop(5)
            return ByteArray(bytes.size) { bytes[it].toByte() }
        }

        private fun le(b0: Int, b1: Int, b2: Int, b3: Int): Int =
            (b0 and 0xFF) or ((b1 and 0xFF) shl 8) or ((b2 and 0xFF) shl 16) or ((b3 and 0xFF) shl 24)

        private fun le(b0: Byte, b1: Byte, b2: Byte, b3: Byte): Int = le(b0.toInt(), b1.toInt(), b2.toInt(), b3.toInt())
    }
}
