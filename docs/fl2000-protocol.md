# Fresco Logic FL2000DX (USB 1d5c:2000): host-side protocol notes

These notes describe how a USB host drives an FL2000DX USB-to-VGA/HDMI adapter.
They are written for a new userspace driver inside an Android app that uses
`UsbDeviceConnection` (control, bulk, and interrupt transfers), with optional C++/JNI.

## 0. Provenance, licensing, and confidence labels

All three sources are GPL-licensed:

| Tag | Source (under `/data/data/com.termux/files/usr/tmp/fl2k/`) | Licence |
|---|---|---|
| **REF** | `ref/`: Fresco Logic's official Linux driver (kernel 3.10 era) | GPL-2.0 (`ref/LICENSE`) |
| **DRM** | `drm/`: fl2000drm, a from-scratch KMS driver plus `notes/` and a pyusb `probe/` harness | **GPL-2.0** (`drm/COPYING`, `drm/COPYRIGHT`; its protocol knowledge is explicitly derived from REF) |
| **OSMO** | `fl2k/`: osmo-fl2k, which uses the chip as a free-running DAC | GPL-2.0-or-later |
| **EXT** | `klogg/fl2000_drm` on GitHub (not cloned), cited for a few facts only | GPL-2.0 |

I wrote this document in my own words. It contains only functional facts: register
offsets, bit positions, values, sequences, and formulas. It contains no code or
comments from those projects. The pseudocode is my own. For an Apache-2.0
implementation, treat this file as the specification. Do not open or copy the GPL
sources while writing the implementation.

Each claim carries a confidence label:

- **[REF]**: the reference driver does this. Fresco presumably tested it, but the comments are often vague.
- **[HW]**: fl2000drm reports that it validated this on real hardware (VGA-only dongles, some IT66121 HDMI dongles).
- **[EXT]**: comes from klogg's register header (`fl2000_registers.h`), which says it is based on Fresco's register manual. Not in the clone.
- **[INF]**: my inference from the code. Not verified on hardware.

File references use the form `path:line`, relative to the clone root above.

---

## 1. What the chip is (and isn't)

- It is a USB 3.0 SuperSpeed device. On a USB 2.0 port it enumerates at High Speed.
- **It has no frame buffer.** There is only a small line buffer. The host must stream
  every pixel of every frame, 60 times a second, for as long as the display is on
  (`ref/README.md` §5). The chip runs its own timing generator from its PLL. The USB
  data must keep up with the scan-out.
- Output is either:
  - the chip's internal VGA DAC (VGA dongles), or
  - a parallel RGB bus to an external transmitter. On HDMI dongles this is an **ITE
    IT66121** at I²C address 0x4C.
- `bcdDevice` = 0x0200 identifies the FL2000DX; 0x0100 is the older FL2000
  (`ref/src/fl2000_def.h:19-20`, `ref/src/fl2000_desc.c:27-31`). REF treats every
  unit as DX anyway.

---

## 2. USB descriptors, interfaces and endpoints

No raw descriptor dump exists in the sources. The layout below is pieced together from
the drivers' behaviour. **Dump `getRawDescriptors()` on first use and confirm it.**

| Interface | Role | Notes |
|---|---|---|
| 0 | AV control (class 0x10, Audio/Video) | **Alt setting 1 exposes bulk OUT EP 0x01. This is the pixel pipe.** Alt 0 has no usable endpoint [HW] (`drm/notes/PROTOCOL.md:126-127`, `drm/driver/fl2000_drv.c:1016`, `ref/src/fl2000_dev.c:70-91`). |
| 1 | AV streaming (class 0x10, subclass 0x02) | REF's probe matches this subclass (`ref/src/fl2000_module.c:26-34`). Before Linux 5.0, REF streamed through IF1's current alt setting (`ref/src/fl2000_dev.c:79-84`). IF1 and IF2 both declare endpoint number 1. That violates USB rules, and Linux ≥5 drops the duplicates (`ref/src/fl2000_dev.c:70-78`). EXT says IF1 alt 0 allows 15×1024-byte bursts. |
| 2 | Interrupt | **Interrupt IN EP 0x83.** The payload is 1 byte; DRM notes `bInterval` 6 (4 ms at SuperSpeed) (`drm/notes/PROTOCOL.md:211-213`, `ref/src/fl2000_interrupt.c:51-54`). |
| 3 | Mass storage (a fake "driver CD", present on adapters with an SPI flash) | Leave it alone. Polling it during streaming caused device resets on Linux [HW] (`drm/notes/PROTOCOL.md:172-174`). OSMO detaches the kernel driver from IF3 before use and warns that this can take more than 10 s (`fl2k/src/libosmo-fl2k.c:430-440`). |

### Transfer type

- **Use bulk.** REF only ever streams over bulk; its isochronous fields are dead code.
- Isochronous mode needs different PLL settings (an "isoch" PLL column in the table).
  klogg tried it and went back to bulk (EXT, commit history).
- Android's Java API has no isochronous support anyway.

### Max packet size and speed detection

- Expect a bulk max packet of 1024 bytes at SuperSpeed and 512 at High Speed.
- REF decides "USB 3 link" when the device descriptor reports `bcdUSB == 0x0300`;
  anything else is treated as USB 2 (`ref/src/fl2000_def.h:60-72`).
- On Android, read `bcdUSB` from bytes 2–3 (little-endian) of
  `UsbDeviceConnection.getRawDescriptors()`. Treat ≥ 0x0300 as SuperSpeed. You can
  also check the bulk endpoint's `getMaxPacketSize()`.

### Android claim sequence [INF; mirrors what the drivers do]

1. `openDevice()`, then `claimInterface(if0, true)`.
2. Find the `UsbInterface` with `id == 0 && alternateSetting == 1` and call
   `setInterface()` on it (API 21+). Take OUT endpoint 0x01 from it.
3. If setting the alt fails, OSMO falls back to claiming interface 1
   (`fl2k/src/libosmo-fl2k.c:442-456`).
4. Optional: `claimInterface(if2, true)` for interrupt EP 0x83.
5. Optional: `claimInterface(if3, true)` only to evict a kernel mass-storage driver.
   Never do I/O on it.
6. On teardown, REF puts the streaming interface back to alt 0 (`ref/src/fl2000_module.c:205-212`).

---

## 3. Register access over EP0 (vendor control transfers)

All chip registers are 32 bits wide, little-endian, and addressed by a 16-bit byte
offset. One register is accessed per control transfer [REF][HW]
(`ref/src/fl2000_i2c.c:13-57`, `ref/src/fl2000_i2c.h:22-24`, `drm/driver/fl2000_hw.c:22-45`).

| Op | bmRequestType | bRequest | wValue | wIndex | wLength | Data stage |
|---|---|---|---|---|---|---|
| Read | 0xC0 (IN, vendor, device) | 0x40 (64) | 0 | register offset | 4 | device → host, 4 bytes LE |
| Write | 0x40 (OUT, vendor, device) | 0x41 (65) | 0 | register offset | 4 | host → device, 4 bytes LE |

**Timeouts:** REF uses 2000 ms (`ref/src/fl2000_def.h:104`); OSMO uses 300 ms.

**Android:**

- Read: `controlTransfer(0xC0, 64, 0, reg, buf, 4, 2000)`; it must return 4.
- Write: `controlTransfer(0x40, 65, 0, reg, buf, 4, 2000)`.
- Pack and unpack the 4 bytes as little-endian.

**Read-modify-write discipline:** REF changes one bit at a time with
read → modify → write (`ref/src/fl2000_register.c`). For most registers that is
just style. **For 0x8004 it matters** (see §8.3).

**Serialising EP0:** I²C sequences take several register operations. Put every EP0
access behind one mutex, as DRM does with `hw_lock`.

### 3.1 Known registers

Sources are [REF] unless noted. "RSC" means the bit self-clears on read.

| Reg | Name / use | Bits |
|---|---|---|
| **0x0070** | USB link control | **19** = reject U2. **20** = reject U1. Both are set (link power states rejected) during init and on monitor plug-in (`ref/src/fl2000_dongle.c:61-77`). **13** is set at the end of every mode set; its meaning is unknown (`ref/src/fl2000_monitor.c:470`). |
| **0x0078** | USB control | **17** is a workaround switch for a U1/U2 wake bug. It is **cleared** when a monitor is plugged in and **set** when it is unplugged (`ref/src/fl2000_monitor.c:630,708`). |
| **0x8000** | VGA status (**reading it consumes events**) | See the table below. |
| **0x8004** | Pixel-clock-domain control (format latch) | **0** = reset the colour-conversion / line-buffer watermark logic (REF "reset VGA CCS"; EXT "clear watermark"). **1** = frame_sync; leave it clear (see §10). **2 / 3** = H / V sync polarity [EXT]; never touched by REF. **6** = RGB565. **7** = DAC/external output enable; REF always sets it. **12** = clear line-buffer status [EXT]. **24** = compression enable. **25** = 8-bit (EXT: RGB332). **26** = palette enable. **27** = "first byte" encoding/mask. **28** is cleared by REF as a default (EXT: clear 125 µs counter). **31** = RGB555. |
| **0x8008** | H timing 1 | `hactive << 16 \| htotal` (12-bit fields per EXT). |
| **0x800C** | H timing 2 | `hsync_width << 16 \| (hsync_width + hback_porch + 1)`. |
| **0x8010** | V timing 1 | `vactive << 16 \| vtotal`. |
| **0x8014** | V timing 2 | `start_latency << 20 \| vsync_width << 16 \| (vsync_width + vback_porch + 1)`. `start_latency` equals the low field in every table row. EXT gives field widths of bits 29:20, 18:16, and 11:0; bit 31 = buffer-error enable. |
| 0x8018 | Test pattern [EXT] | bit 0 = enable, bits 3:1 = pattern. Untested; possibly handy for bring-up without streaming. |
| **0x801C** | Isoch config | REF clears bits 29:16 (mask with 0xC000FFFF) on every mode set. |
| **0x8020** | I²C master control/status | See §4. Bit **28** = "external monitor detect" enable; it **always reads back 0 but must be written as 1**. Bit **30** = "EDID / I²C detect" enable. |
| 0x8024 | I²C read data | 4 bytes, LE. |
| 0x8028 | I²C write data | 4 bytes, LE. |
| **0x802C** | PLL | See §8.2. Survives the 0x8048 app reset. |
| 0x8030 | Line-buffer watermark | DRM saw no effect from changing it (`drm/notes/PROTOCOL.md:267`). |
| **0x803C** | Aclk-domain control | **28** = end-of-frame by zero-length packet (ZLP). **29** = end-of-frame by "pending bit"; do not use (§9). **27** = zero-TD [EXT]. **22** = BIA/BIAC enable; cleared. **24, 21, 19, 13** = isoch / error / feedback interrupt and recovery enables; cleared for bulk. **25** = force "connected"; REF sets it only while programming the IT66121 (`ref/src/fl2000_hdmi.c:2026-2030`). **26** = force PLL on; cleared by REF on unplug (`ref/src/fl2000_monitor.c:698`). EXT: **2/3** = EDID / external-monitor interrupt enables. |
| **0x8048** | Reset control | **15** = application (soft) reset; it self-clears (`ref/src/fl2000_dongle.c:79-88`). |
| 0x805C / 0x8060 | Palette RAM write data / read address [EXT] | REF never programs the palette. |
| 0x8064 | Ctrl2 [EXT] | bit 19 = HDMI interrupt enable, bit 20 = HDMI interrupt active-high. Not used by REF or DRM. |
| **0x8088** | Ctrl3 | **10** is cleared at init (EXT: "wakeup clear enable"). REF's comment hints that it relates to interrupt packets piling up (`ref/src/fl2000_dongle.c:42`). |

**0x8000 VGA status** (bit layout from `ref/src/fl2000_interrupt.h`):

| Bit(s) | Meaning |
|---|---|
| 0 | Monitor connected |
| 1 | Frame dropped (EXT: VGA error, RSC) |
| 2 | Line buffer halted |
| 3 | Isoch ACK (RSC) |
| 4 | Feedback / TD drop (RSC) |
| 5 | Interrupt pending (RSC) |
| 6 | PLL powered |
| 7 | DAC powered |
| **8** | **Line-buffer underflow** |
| **9** | **Line-buffer overflow** |
| **25:10** | **16-bit hardware frame counter** |
| 26 | HDMI connection changed (RSC) |
| 27 | HDMI enabled (EXT: a pin level) |
| 28 | EDID connected |
| 29 | External monitor connected |
| 30 | External-monitor connection changed (RSC) |
| 31 | EDID connection changed (RSC) |

The underflow/overflow assignment comes from `ref/src/fl2000_def.h:58-59` and
`ref/src/fl2000_interrupt.h:28-29`, and EXT agrees. DRM has them swapped; see §12.

**Practical consequence:** every read of 0x8000 can swallow a hot-plug event. If you
poll 0x8000 for the frame counter, run the event decoding on *every* read, not only
the read triggered by the interrupt.

---

## 4. The FL2000 I²C master (DDC, EDID, IT66121)

### 4.1 Register 0x8020 layout

| Bits | Field |
|---|---|
| 6:0 | 7-bit slave address |
| 7 | 1 = read, 0 = write |
| 15:8 | 8-bit sub-address / register offset in the slave |
| 16 | SPI operation (0 for I²C) |
| 17 | SPI erase |
| 23:16 | EXT calls this "VGA status" (read-only) |
| 27:24 | Per-byte status; 0 = ACKed, non-zero = failed |
| 28 | Monitor-detect enable (reads as 0, write as 1) |
| 29 | Ready [EXT] |
| 30 | EDID-detect enable |
| 31 | Done. Write 0 to start an operation; the chip sets it to 1 when finished. |

Sources: `ref/src/fl2000_i2c.h:26-42`, EXT.

### 4.2 Transactions

Every transaction moves **exactly 4 bytes**. They come from or go to
consecutive sub-addresses `offset .. offset+3`.

**Read 4 bytes** [REF] (`ref/src/fl2000_i2c.c:64-182`):

1. `v = rd(0x8020)`.
2. `v |= 1<<28`.
3. Clear bits 31, 17, 16, and 15:0.
4. `v |= addr | 1<<7 | offset<<8`.
5. `wr(0x8020, v)`.
6. Wait about 3 ms.
7. Poll `rd(0x8020)` until bit 31 is set. REF polls 10 times, 10 ms apart. DRM
   polls faster: a 0.5–0.8 ms first wait, then 0.2–0.4 ms steps.
8. Check bits 27:24 are 0 to confirm an ACK. DRM checks this; REF ignores it.
9. Result = `rd(0x8024)`. Byte `offset+0` is in bits 7:0.

**Write 4 bytes:** write the data word to 0x8028 **first**. Then do the same control
dance with bit 7 = 0, then poll for done (`ref/src/fl2000_i2c.c:184-293`).

**Byte access to 8-bit slave registers** (the IT66121):

- Read: read the aligned dword and pick out byte `off & 3`.
- Write: read the aligned dword, replace that byte, and write the dword back.

Every read-modify-write of 0x8020 keeps bit 30 and re-asserts bit 28. Otherwise each
I²C operation would switch off monitor detection.

**Fixed slave addresses** (`ref/src/fl2000_i2c.h:11-13`):

- 0x4C: IT66121 HDMI transmitter.
- 0x50: monitor EDID on VGA dongles (DDC wired straight through).
- 0x54: on-board EEPROM.

**Speed:** about 100 kHz. A 128-byte EDID takes roughly 0.5 s even with tight
polling (`drm/notes/PROTOCOL.md:183-190`). **Never do I²C on a latency-sensitive
thread.**

---

## 5. Initialisation / reset sequence

### 5.1 REF order (`ref/src/fl2000_dev.c:101-129`, `ref/src/fl2000_dongle.c:343-362,15-54`)

1. Select the streaming interface/alt (§2).
2. Reject U1/U2: set 0x0070 bit 20, then bit 19.
3. **App reset:** set 0x8048 bit 15. It self-clears.
4. Probe for the IT66121 (§6). If present:
   - Set ITE reg 0x04 bit 5 (software reset), then wait 300 ms.
   - Run the ITE power-up table (§7.1).
5. Set 0x8020 bit 30, then **wait 750 ms**, then set 0x8020 bit 28.
6. Clear 0x8088 bit 10.
7. Read 0x8000. If bit 0 (connected) is set, run the plug-in handler (§5.3).

### 5.2 DRM order and the bits 28/30 conflict

DRM does the same, with one change. It sets the 0x8020 bit 30/28 enables **only on
VGA-only dongles** (`drm/driver/fl2000_drv.c:1016-1037`, `drm/driver/fl2000_hw.c:174-182`).

- On VGA-only dongles, the DAC produced no sync until these bits were set [HW].
- On an IT66121 dongle, setting them corrupted the 0x8004 latch and stalled bulk
  transfers at 1080p [HW] (`drm/notes/PROTOCOL.md:57-67`).

REF sets them on every dongle. See §12.

### 5.3 Plug-in handler (REF `ref/src/fl2000_monitor.c:612-655`)

1. Clear 0x0078 bit 17.
2. Reject U1/U2 (0x0070 bits 20 and 19).
3. Read the EDID.
4. Mark the monitor present.

DRM does the first two steps immediately before every mode set
(`drm/driver/fl2000_hw.c:360-371`).

### 5.4 Stopping

- REF: app reset (0x8048 bit 15) after killing transfers (`ref/src/fl2000_dongle.c:90-101`).
- DRM also mutes the ITE and switches off its TMDS driver, then resets.

### 5.5 Unplug handler (REF)

- Stop streaming.
- Forget the cached PLL value, so the next mode set rewrites 0x802C.
- Clear 0x803C bit 26.
- Set 0x0078 bit 17.

---

## 6. VGA-only vs HDMI dongle

Do one I²C read of slave 0x4C at offset 0 (`ref/src/fl2000_hdmi.c:969-987`,
`drm/driver/fl2000_ite.c:57-65`):

- If the op completes with per-byte status 0, the low 16 bits are 0x4954 ("IT"), and
  bits 27:16 are 0x612, it is an **IT66121** HDMI dongle.
  - Bits 31:28 are the chip revision (`drm/probe/fl2000_probe.py:251-253`).
- If the slave does not ACK or the ID differs, treat it as **VGA via the internal DAC**.
- Other transmitter chips may exist. Neither driver knows any; the product string
  says "VGA/DVI/HDMI". Log the raw dword.

Do this right after the app reset. It works before 0x8020 bits 28/30 are set (REF
does it in that order).

---

## 7. IT66121 HDMI transmitter setup (over the FL2000 I²C master)

The ITE has byte-wide registers and two banks:

- Select a bank by writing ITE reg 0x0F with 0 or 1. REF and DRM write the **whole
  byte**, not just bit 0.
- All accesses go through the 4-byte I²C engine (§4), so a byte write is a dword
  read-modify-write.

### 7.1 Reset and power-up [REF][HW]

(`ref/src/fl2000_hdmi.c:989-1045,1113-1126`, `drm/driver/fl2000_ite.c:68-107`)

1. Set ITE 0x04 bit 5 (software reset), then wait 300 ms.
2. Run the masked writes below in order. Each one computes `new = (old & ~mask) | (value & mask)`.
   A mask of 0xFF means a plain write.

| # | Reg | Mask | Value | Purpose (REF label) |
|---|---|---|---|---|
| 1 | 0x0F | 0x78 | 0x38 | Clock gating: GRCLK on |
| 2 | 0x05 | 0x01 | 0x00 | PCLK on |
| 3 | 0x61 | 0x20 | 0x00 | Driver power on |
| 4 | 0x62 | 0x44 | 0x00 | XPLL power on |
| 5 | 0x64 | 0x40 | 0x00 | IPLL power on |
| 6 | 0x61 | 0x10 | 0x00 | Driver reset released |
| 7 | 0x62 | 0x08 | 0x08 | XPLL reset released |
| 8 | 0x64 | 0x04 | 0x04 | IPLL reset released |
| 9 | 0x6A | 0xFF | 0x70 | |
| 10 | 0x66 | 0xFF | 0x1F | |
| 11 | 0x63 | 0xFF | 0x38 | |
| 12 | 0x0F | 0x78 | 0x08 | IACLK on |

### 7.2 Hot-plug and status

ITE reg 0x0E (SYS_STATUS):

- bit 6 = HPD (sink present)
- bit 5 = RxSense
- bit 4 = video stable. It goes high while the FL2000 is streaming valid timing [HW].

REF and DRM **poll** HPD. The FL2000's HDMI-interrupt routing (0x8064 bits 19/20,
EXT) is never enabled by either driver.

### 7.3 Enabling video for a mode [REF][HW]

Do this after the FL2000 mode set (§8). REF brackets the sequence by setting 0x803C
bit 25 before it and clearing it afterwards (`ref/src/fl2000_hdmi.c:2005-2035`); DRM
does not.

Sources: `ref/src/fl2000_hdmi.c:457-475,736-967`, `drm/driver/fl2000_ite.c:281-426`.

**1. AV mute on**

- Select bank 0.
- ITE 0xC1 bit 0 = 1.
- ITE 0xC6 = 0x03 (general control packet: enable + repeat).

**2. AVI InfoFrame**

- Select bank 1 and write bytes to regs:
  - 0x58..0x5C = DB1..DB5
  - 0x5D = checksum
  - 0x5E..0x65 = DB6..DB13
- REF and DRM write these as four dwords at 0x58, 0x5C, 0x60, 0x64.
- Select bank 0 and write 0xCD = 0x03 (AVI packet enable + repeat).
- Byte values:
  - DB1 = 0x10 (RGB, active-format field present).
  - DB2 = 0x08 | aspect<<4 | colorimetry<<6. Use aspect 2 (16:9) and colorimetry 2
    (BT.709) for VIC 4 or 16; otherwise aspect 1 (4:3) and colorimetry 1 (BT.601).
  - DB3 = 0 in REF. For non-CEA modes DRM writes 0x08 (explicit full-range RGB).
  - DB4 = VIC: 640x480 → 1, 1280x720 → 4, 1920x1080 → 16, anything else → 0.
  - DB5..DB13 = 0.
- Checksum = (0x100 − (ΣDB + 0x82 + 0x02 + 0x0D)) mod 256.

**3. Video on**

1. ITE 0x04 = 0x09 (video reset + HDCP reset).
2. Input mode, reg 0x70: clear bits 7:6 (input = RGB), 5, 4, 3, 2 (no clock÷2, no
   656, no embedded sync, no DDR). Set bit 0.
3. CSC bypass:
   - Set ITE 0x0F bit 4 (masked).
   - Reg 0x72: clear bits 1:0 and 7:5.
4. 0xC0 = 1 for HDMI, 0 for DVI. REF never actually selects DVI. Choose DVI when
   the EDID lacks an HDMI vendor-specific block.
5. AFE setup:
   1. 0x61 = 0x10 (driver reset).
   2. If the pixel clock is **> 80 MHz**: in 0x62 clear bit 4 and set bit 7; in 0x64
      clear bits 0 and 3 and set bit 7; in 0x68 clear bit 4.
   3. Otherwise: in 0x62 set bit 4 and clear bit 7; in 0x64 set bits 0 and 3 and clear
      bit 7; in 0x68 set bit 4. These are the effective results of REF's mask/value
      pairs.
   4. Clear 0x04 bits 5 and 3.
   5. 0x61 = 0x00.
6. 0x04 = 0x01. This leaves only HDCP held in reset.
7. "Fire" the AFE: select bank 0 (0x0F = 0x00), then write 0x61 = 0x00.

**4. AV mute off:** as step 1, with bit 0 = 0.

REF also configures audio InfoFrames and audio here. DRM skips audio and works [HW].

### 7.4 Turning video off (DRM)

AV mute on, then ITE 0x61 = 0x10 (TMDS driver held in reset).

### 7.5 HDMI-dongle timing tweaks [REF] (`ref/src/fl2000_hdmi.c:1967-1986`)

The FL2000 table puts some front porch into the back porch, so REF replaces two
timing registers on HDMI dongles to match CEA-861 exactly:

| Mode | Register | Table value | HDMI value | CEA timing |
|---|---|---|---|---|
| 640x480@60 | 0x800C | 0x00600089 | **0x00600091** | hbp 48 |
| 640x480@60 | 0x8014 | 0x01C2001C | **0x02420024** | vbp 33 |
| 1280x720@60 | 0x8014 | 0x01F5001F | **0x01A5001A** | vfp 5 / vsync 5 / vbp 20 |

---

## 8. Mode setting

### 8.1 Timing registers: how to derive them

Inputs per mode: hactive, htotal, hsync, hbp; vactive, vtotal, vsync, vbp. Front
porches are implied by the totals.

```
0x8008 = hactive << 16 | htotal
0x800C = hsync   << 16 | (hsync + hbp + 1)
0x8010 = vactive << 16 | vtotal
0x8014 = (vsync + vbp + 1) << 20 | vsync << 16 | (vsync + vbp + 1)
```

I checked these four formulas against **all 438 rows** of REF's six tables
(`ref/src/fl2000_big_table.c`, column layout in `ref/src/fl2000_ctx.h:24-53`).
Every row matches exactly. DRM also validated a self-synthesised 2560x1080 mode
(`drm/driver/fl2000_hw.c:205-216`).

**Sync polarity:** REF never sets 0x8004 bits 2/3, so the hardware default is used.
Open question 3 in §13 covers checking whether that default is correct.

LinkDesk (VGA dongles only) sets each mode's standard polarity: DMT or CEA-861 for its
table modes (640x480 and 1024x768 −/−, the others +/+), or the polarity of an EDID detailed
timing with the same size and totals ("digital separate sync" descriptors only). It assumes
that a set bit means positive sync; that is unverified, so the Troubleshooting setting
"Sync polarity" also offers "Chip default" (the bits as read at init, which LinkDesk never wrote before) and
"Opposite of standard". After the format bit and before bit 7, each is set or cleared
on its own (one bit per read-modify-write); with "Chip default" they go back to the value
read at init. HDMI dongles keep the chip's default.

### 8.2 Pixel clock PLL (0x802C)

| Bits | Field |
|---|---|
| 7:0 | D, the post-divider |
| 9:8 | P, the pre-scaler (1..3) |
| 14:13 | B, the VCO band |
| 23:16 | M, the multiplier |
| other | 0 (EXT: 25 = DAC power-down, 26 = force DAC power-up) |

```
VCO  = 10 MHz × M / P
pclk = VCO / D
B    = 0 if VCO < 125 MHz, 1 if < 250, 2 if < 500, else 3
```

- I checked the band rule and formula against all 63 distinct bulk-PLL values in REF's
  table; every one matches. The table's VCO values span 80–1000 MHz. DRM states a
  legal range of 62.5–1000 MHz (`drm/notes/PROTOCOL.md:221-226`).
- OSMO describes the same register in a different form (a 160 MHz base, a 4-bit
  multiplier, and a 4-bit fraction in bits 23:16). Its formula reduces to the same
  `10 MHz × M / (D × P)` when P is 1–3 (`fl2k/src/libosmo-fl2k.c:207-226`).
- OSMO's notes say a pre-scaler > 1 adds phase noise (`fl2k/src/libosmo-fl2k.c:234-241`),
  so prefer P = 1.

**To synthesise a clock** (own pseudocode):

```
best = none
for P in 1..3:
  for D in 1..255:
    M = round(f_target_MHz * P * D / 10)
    if M < 1 or M > 255: continue
    vco = 10 * M / P
    if vco < 62.5 or vco > 1000: continue
    err = |vco / D - f_target|
    keep the triple with the smallest err (tie-break: P = 1, then smallest M)
reg = M<<16 | band(vco)<<13 | P<<8 | D
```

For the modes listed in §8.4, the table values are known to work. LinkDesk's "Exact pixel
clocks" setting (on by default) instead runs this search for each mode's standard clock and
uses the result where it is closer than the table's value:

| Mode | Standard | Table | Exact |
|---|---|---|---|
| 1280x720 | 74.25 MHz | 74.286 (52/1/7) | 0x00F5630B → 74.242 (245/3/11) |
| 1280x1024, 1600x900 | 108.0 | 107.778 (97/1/9) | 0x00366105 → 108.000 (54/1/5) |
| 1366x768 | 85.5 | 85.833 (103/2/6) | 0x00AB620A → 85.500 (171/2/10) |

640x480 (CEA-861's 25.2 MHz), 800x600 and 1024x768 are exact in the table already.
**148.5 MHz (1080p) cannot be made** within M ≤ 255, P ≤ 3 and a VCO of at most 1000 MHz:
148.333 (the table's 89/1/6) and 148.667 are equally close, so 1080p keeps the table value.
Whether P = 3 (720p) adds visible jitter is unverified.

**Real rate vs formula:** the formula's 10 MHz reference is slightly off. The real
frame rate differs from the computed one by a mode-dependent 0.1–0.6%. To measure
the true rate, read the hardware frame counter (0x8000 bits 25:10) over a few
seconds (`drm/notes/PROTOCOL.md:253-256`).

### 8.3 Programming order [REF][HW]

Sources: `ref/src/fl2000_monitor.c:274-474`, `drm/driver/fl2000_hw.c:234-357`.
This is "bulk pipe, ZLP end-of-frame".

1. **PLL:** write 0x802C. Do it only if the value changed; REF caches it because PLL
   changes are slow.
2. **App reset:** set 0x8048 bit 15. The DRM python harness then waits about 50 ms.
3. **Verify PLL:** read 0x802C back and compare. Abort on mismatch.
4. **0x803C**, one bit per read-modify-write:
   - Clear bits 22, 24, 19, 21, 13, 27, 28, 29.
   - Then set bit 28 (end-of-frame = ZLP).
5. **0x8004**, strictly one bit per read-modify-write, in this order:
   1. Clear 28, 6, 31, 24, 25, 26, 27. DRM also clears bit 1, because frame_sync
      survives the app reset.
   2. Set bit 0.
   3. If compressing, set bit 24.
   4. Set the format bit: 6 (RGB565), 31 (RGB555), or 25 (8-bit). RGB24 sets none.
   5. Set bit 7.

   ⚠ Do not merge these writes. DRM saw the format latch come up corrupted (phantom
   readback bits, wrong pixel width, a bulk pipe stuck NAKing) when it combined them
   [HW] (`drm/notes/PROTOCOL.md:159-168`, `drm/driver/fl2000_hw.c:268-326`).
6. Write 0x8008, 0x800C, 0x8010, 0x8014. REF reads each one back and aborts on
   mismatch.
7. 0x801C &= 0xC000FFFF.
8. Set 0x0070 bit 13.
9. Clear 0x8088 bit 10. REF does this at init; DRM and the harness repeat it here.
10. Select interface 0 / alt 1 again. REF does this after every mode set
    (`ref/src/fl2000_dongle.c:226-236`). Then start streaming.
11. HDMI dongles: run §7.3.

### 8.4 Values for common 60 Hz modes

All timings are standard VESA DMT or CEA-861 and give the register values below. The
640x480 and 720p rows are the VGA-table variants; for HDMI use the §7.5 overrides.
H and V columns are active / front porch / sync / back porch, with the total in
brackets.

| Mode | H | V | 0x8008 | 0x800C | 0x8010 | 0x8014 | 0x802C → pclk |
|---|---|---|---|---|---|---|---|
| 640x480 | 640/24/96/40 (800) | 480/18/2/25 (525) | 0x02800320 | 0x00600089 | 0x01E0020D | 0x01C2001C | 0x003F6119 → 25.200 MHz (M=63, P=1, D=25) |
| 800x600 | 800/40/128/88 (1056) | 600/1/4/23 (628) | 0x03200420 | 0x008000D9 | 0x02580274 | 0x01C4001C | 0x00080102 → 40.000 (8/1/2) |
| 1024x768 | 1024/24/136/160 (1344) | 768/3/6/29 (806) | 0x04000540 | 0x00880129 | 0x03000326 | 0x02460024 | 0x000D2102 → 65.000 (13/1/2) |
| 1280x720 | 1280/110/40/220 (1650) | 720/0/5/25 (750) | 0x05000672 | 0x00280105 | 0x02D002EE | 0x01F5001F | 0x00346107 → 74.286 (52/1/7) |
| 1280x1024 | 1280/48/112/248 (1688) | 1024/1/3/38 (1066) | 0x05000698 | 0x00700169 | 0x0400042A | 0x02A3002A | 0x00616109 → 107.778 (97/1/9) |
| 1366x768 | 1366/70/143/213 (1792) | 768/3/3/24 (798) | 0x05560700 | 0x008F0165 | 0x0300031E | 0x01C3001C | 0x00676206 → 85.833 (103/2/6) |
| 1600x900 (DMT reduced blanking) | 1600/24/80/96 (1800) | 900/1/3/96 (1000) | 0x06400708 | 0x005000B1 | 0x038403E8 | 0x06430064 | 0x00616109 → 107.778 |
| 1920x1080 | 1920/88/44/148 (2200) | 1080/4/5/36 (1125) | 0x07800898 | 0x002C00C1 | 0x04380465 | 0x02A5002A | 0x00596106 → 148.333 (89/1/6) |

Sources for each row: `ref/src/fl2000_big_table.c:12,20,26,27,40,33,75,48`. The 16-bit
and 8-bit tables give identical values for these rows, except 800x600 in the 8-bit
tables, which uses PLL 0x007F6210 → 39.69 MHz.

**1360x768:** many VGA panels advertise 1360x768. REF has a separate row for it
(`ref/src/fl2000_big_table.c:34`). DRM instead reuses the 1366 timings with hactive
set to 1360, and found that this works [HW] (`drm/driver/fl2000_hw.c:194-199`).

---

## 9. Pixel formats and the wire byte order

### 9.1 Basic layout

- Frames are sent as **tightly packed rows**, top to bottom: pitch = width × bytes
  per pixel. There are no headers, no line padding, and no per-line markers. REF
  rejects any other pitch (`ref/src/fl2000_surface.c:284-310`).
- On Android, `ImageReader`/`Bitmap` rows usually have a padded stride. Strip it.
- **RGB24 (3 bytes/px, 0x8004 format bits all clear):** memory order per pixel is
  **B, G, R** (`ref/include/fl2000_ioctl.h:203-204`; REF's sample writes BMP rows directly).
- **RGB565 (bit 6):** a 16-bit little-endian word holding R in bits 15:11, G in 10:5,
  and B in 4:0. That is the same as Android `Bitmap.Config.RGB_565` memory.
- **RGB555 (bit 31):** a 16-bit LE word holding R in 14:10, G in 9:5, B in 4:0; bit 15
  unused (`ref/include/fl2000_ioctl.h:206-218`).
- **8-bit (bit 25), optionally with palette (bit 26):** the table entries exist, but
  no driver has ever used this mode. EXT calls it RGB332; the palette RAM is at
  0x805C/0x8060. Untested.

### 9.2 ⚠ The 64-bit word swap (mandatory, all formats)

The chip reads the stream in 8-byte units with the two 4-byte halves exchanged.
**Before sending, swap bytes 0–3 with bytes 4–7 in every 8-byte group of the whole
frame.** Equivalently, view each group as a little-endian u64 and rotate it by 32.
In C++ with NEON, use `vrev64q_u32`.

Sources: `ref/src/fl2000_ioctl.c:160-176` (applied in the upload path); DRM [HW]
`drm/driver/fl2000_drv.c:762-775`, `drm/notes/PROTOCOL.md:144-157`; OSMO's
per-channel byte placement in `fl2k/src/libosmo-fl2k.c:802-860` encodes the same
permutation.

Without the swap, solid colours look right, which fools colour-bar tests. Fine detail
is scrambled.

**Worked example, RGB24, pixels p0..p7, first 8-byte group:**

| Before swap | B0 G0 R0 B1 G1 R1 B2 G2 |
|---|---|
| **On the wire** | **G1 R1 B2 G2 B0 G0 R0 B1** |

I checked this ordering against OSMO's sample placement for p0..p2.

**RGB565:** each 8-byte group holds p0 p1 p2 p3 and goes out as **p2 p3 p0 p1**.

Pad the frame to a multiple of 8 bytes. REF rounds to 8 when swapping; klogg pads
its buffers to 8 (EXT). Every mode in §8.4 is already a multiple of 8 in both
depths.

### 9.3 Bandwidth (payload only)

Payload = width × height × 60 × bytes per pixel.

| Mode | RGB24 | RGB565 |
|---|---|---|
| 640x480 | 55.3 MB/s | 36.9 MB/s |
| 800x600 | 86.4 | 57.6 |
| 1024x768 | 141.6 | 94.4 |
| 1280x720 | 165.9 | 110.6 |
| 1366x768 | 188.8 | 125.9 |
| 1280x1024 | 235.9 | 157.3 |
| 1600x900 | 259.2 | 172.8 |
| 1920x1080 | 373.2 | 248.8 |

DRM's policy [HW] (`drm/driver/fl2000_drv.c:77-113`):

- RGB888 up to 220 MB/s, RGB565 above. Reason: 1080p RGB888 overran a 5 Gb/s link and
  got the device reset, and two adapters at 1280x1024 RGB888 underran.
- Budget of 400 MB/s on USB 3 and 38 MB/s on USB 2.

### 9.4 RLE compression (bit 24), as REF uses it

REF uses compression on USB 2, where it forces RGB555 + compression, and optionally on
USB 3 (`ref/src/fl2000_dongle.c:309-325`, `ref/src/fl2000_compression.c`).

**Format, 16-bit (with RGB555):** a sequence of LE 16-bit tokens.

- Bit 15 = 1: a **literal pixel** in RGB555 (bits 14:0).
- Bit 15 = 0: a **repeat count** N (1..0x7FFF). The chip outputs N more copies of the
  most recent literal.

**Encoder rules from REF:**

- The stream must **end with a literal pixel**. REF calls this a hardware bug, so a run
  that reaches the end of the frame is closed as count + one more literal.
- Pad the byte length to a multiple of 4 with 0x80 bytes. The pad forms a dummy literal
  past the frame end, which REF accepts.
- Apply the 64-bit swap to the compressed stream.
- Send the length rounded up to a multiple of 8.
- RGB565 cannot be combined with compression, because the literal flag needs bit 15
  (`ref/sample/main.c:35-39`).
- REF's encoder is lossy-adaptive. It compares pixels after OR-ing in a mask that
  ignores low bits, and steps the mask up or down until the frame fits a budget. On
  USB 2 the budget is 384–640 KB per frame (`ref/src/fl2000_dongle.c:155-169`).
- REF has 24-bit and 8-bit variants:
  - 24-bit: literal = B, G, (R>>1)|0x80; count is 23-bit.
  - 8-bit: literal = (v>>1)|0x80; count is 7-bit.

  REF only uses the 16-bit variant in practice.

**Status: [REF] only.** DRM never enabled compression and limits USB 2 to 640x480.

---

## 10. Sending frames

### 10.1 Transfer structure [REF][HW]

One frame = the swapped pixel bytes on bulk OUT 0x01, **followed by a zero-length
packet (ZLP)**. The ZLP is the end-of-frame marker, selected by 0x803C bit 28.

- **REF:** one big transfer for the whole frame, then a separate 0-length transfer
  (`ref/src/fl2000_bulk.c:242-265`, `ref/src/fl2000_render.c:49-110`).
- **DRM:** splits the frame into 64 KiB transfers, then submits one 0-length transfer.
  It keeps up to 16 transfers in flight (`drm/driver/fl2000_drv.c:143-176,208-224`).
- **Pending-bit EOF** (0x803C bit 29) was tested by DRM over bulk: the chip NAKs
  everything. Don't use it (`drm/notes/PROTOCOL.md:231-233`).
- **Short packets:** klogg (EXT) dropped the explicit ZLP and relies on the
  zero-packet flag, so a frame that isn't a multiple of 1024 bytes ends in a short
  packet. That suggests a short final packet may also end a frame. Unverified;
  **always send the explicit ZLP.**
- **Chunking:** make every chunk except the last a multiple of the max packet size
  (1024). Then no short packet appears mid-frame [INF; DRM's 64 KiB chunks satisfy this].

### 10.2 Flow control

The chip **NAK-paces the bulk pipe to its scan-out rate.** Writes block until the
line buffer has room. REF says the chip refuses data during vertical blanking
(`ref/src/fl2000_dongle.c:155-166`). Streaming 640x480 RGB565 flat out sustained
exactly 60.0 fps [HW] (`drm/notes/PROTOCOL.md:128-131`).

**Bulk timeouts:** must comfortably exceed a frame period. Use ≥ 1000 ms; OSMO uses
infinite.

### 10.3 Keep streaming forever, and resend the last frame

The chip cannot repeat a frame on its own.

- **REF** always keeps at least 2 frames queued. When no new frame is available it
  resubmits the last surface (`ref/src/fl2000_ctx.h:22`,
  `ref/src/fl2000_render.c:426-505`).
- **DRM** keeps sending its current frame buffer every period.
- **OSMO** notes the device stops outputting and hangs if transfers are not
  resubmitted (`fl2k/src/libosmo-fl2k.c:554-561`).

**If the host is late:** the timing generator keeps running from the PLL, and the
frame counter keeps counting. The line buffer underflows (0x8000 bit 8, maybe bit 1),
and the monitor shows black or garbled lines. DRM saw "blinks" (whole black frames).
Recovery is automatic once data flows again. After errors, DRM sends an extra ZLP to
re-align the frame boundary (`drm/driver/fl2000_drv.c:238-240`).

**Clearing the underflow/overflow flags:** DRM writes the observed 0x8000 value back.
EXT says that has no effect and that 0x8004 bit 12 clears them instead. Unverified.

LinkDesk reads 0x8000 about once a second while a monitor streams (control transfers on
its control thread, not the streaming thread). It reports, in the diagnostics line, the
refresh rate the frame counter gives since streaming began (allowing for the counter
wrapping) and how many samples had bit 8 or 9 set. Changes go to logcat (tag
`Fl2000Output`). It never writes 0x8000 or pulses 0x8004 bit 12 while streaming: with
the overflow flag set on every read, writing the status back once a second coincided
with a VGA monitor blanking every second or two at 1080p and at a lower mode
[HW, unconfirmed cause]. A setting turns the reads off too, to rule them out.

### 10.4 Pacing and blinks [HW, DRM only]

If you keep the queue saturated (NAK-locked), the chip occasionally races its
end-of-frame latch against vsync. It then drains a frame quickly while showing
black: about 20 blinks/min at 1080p.

DRM's fix (`drm/notes/PROTOCOL.md:238-271`, `drm/driver/fl2000_drv.c:50-66,246-271`):

- Submit one frame per measured scan-out period on an absolute deadline chain.
- Measure the period from the hardware frame counter.
- Add a small proportional correction based on how many transfers are still queued,
  sampled *before* submitting.

The remaining blinks are bandwidth-margin underflows.

**LinkDesk's pacing** (setting "Pace frames", on by default; off sends frames back to back
as before), my own design along those lines:

- Each frame's chunks and ZLP are queued as requests free up, but the next frame is only
  started at its deadline. The first deadline is one period after streaming starts.
- The period starts from the PLL formula's refresh rate and switches to the frame
  counter's once it has been measured over at least 10 s (and is within 5% of nominal).
- Just before starting a frame, the backlog *b* (bytes of earlier frames queued but not
  finished, in frames) is sampled. Next deadline = this deadline + period × (1 + c), with
  c = 0.1 × (*b* − 0.25), limited to ±0.05. So about a quarter of a frame is still queued
  when the next one starts: one frame ahead of scan-out, with a few ms of slack.
- If the next deadline has already passed (the thread was held up for a period or more),
  the chain restarts from now instead of sending frames back to back.
- Chunks are a 16th of a frame (whole 1 KiB packets, 64–256 KiB) so the backlog is known
  finely enough; at most 4 MiB is in flight per adapter.

Whether this removes blinks on real hardware is unverified.

**frame_sync (0x8004 bit 1)** makes scan-out wait for delivery, which in principle is
a "repeat-free" mode. DRM tried it: the refresh rate wobbles with host jitter and the
ITE loses video-stable. It was rejected. (OSMO writes 0x8004 = 0x00000002 at the end
of its DAC init, `fl2k/src/libosmo-fl2k.c:190`; that is a different use case.)

### 10.5 Tearing and vsync

- There is no vblank interrupt; the interrupt endpoint does not fire per frame. The
  only sync sources are the ZLP-delimited frame and the frame counter.
- Tearing happens only if the buffer being sent changes during the transfer. Send
  from immutable buffers: render or convert into a free buffer, then hand it to the
  USB thread. DRM uses triple buffering; klogg uses 3 in flight + latest + spare.
- Updates are always full frames. There is no partial or "damage" update, because the
  chip has no addressable memory.

### 10.6 Android specifics [INF]

**Sync path**

- `bulkTransfer(ep, buf, off, len, timeout)` per chunk, then
  `bulkTransfer(ep, null/empty, 0, 0, timeout)` for the ZLP.
- Before API 28 a single bulk transfer was capped at 16 KiB.

**Async path (recommended)**

- One `UsbRequest` per ring slot, each with a direct `ByteBuffer` (any size since
  API 28). `queue(null)` is documented as allowed and gives the ZLP; verify on the
  wire.
- **`requestWait()` returns completions for *all* requests on the connection**,
  including the interrupt endpoint's. Dispatch on the returned object.

**JNI path**

- Use `getFileDescriptor()` with usbfs `USBDEVFS_SUBMITURB`/`REAPURB`, or
  `libusb_wrap_sys_device`. This gives the lowest overhead and allows a deep ring.

**usbfs memory cap:** the kernel limits all outstanding usbfs buffers to
`usbfs_memory_mb`, 16 MiB by default and not changeable on stock Android.

- Three 1080p RGB24 frames already exceed that (EXT).
- Use chunked rings of a few MiB, for example 16 × 256 KiB.

**Pixel conversion:** `MediaProjection`/`ImageReader` delivers RGBA_8888 (R,G,B,A
bytes) with a stride. Convert to B,G,R or RGB565, strip the stride, and apply the
64-bit swap in one NEON pass.

---

## 11. Monitor detection and hot-plug

### 11.1 Interrupt endpoint 0x83 (interface 2)

Sources: `ref/src/fl2000_interrupt.c:101-271`, `drm/driver/fl2000_drv.c:420-510`.

- Keep one interrupt IN request queued, sized to `getMaxPacketSize()` (1 byte).
- REF ignores the byte's value. `ref/src/fl2000_def.h:48-50` defines 0 = error,
  1 = VGA event, 2 = isoch adjust, but nothing uses them.
- On each completion: read 0x8000, handle it, then re-queue.

**REF handling of the 0x8000 value:**

- If bit 31 or bit 30 (change events) is set:
  - Bit 0 = 1 and not yet attached → plug-in handler (§5.3), which reads the EDID.
  - Bit 0 = 0 and attached → unplug handler (§5.5).
- Otherwise, bit 1 set → log "frame dropped".
- At start-up, REF also reads 0x8000 once and runs the same handler, because no
  interrupt arrives for an already-connected monitor (`ref/src/fl2000_monitor.c:766-777`).

**DRM:**

- Also logs underflow/overflow/halt.
- Treats bits 26, 30, 31 as "something changed, re-probe".
- Uses ITE HPD for HDMI dongles.
- Reports VGA dongles as always connected.

**Recommendation:**

- VGA: use 0x8000 bits 0/28/29 and the interrupt.
- HDMI: poll ITE 0x0E bit 6 about once a second while idle.
- Always offer a "force connected" override. Some VGA monitors have no DDC, and REF
  refuses to stream unless bit 0 says connected.

### 11.2 Reading EDID

**VGA dongle** [REF] (`ref/src/fl2000_monitor.c:208-264`):

- Do I²C reads at slave 0x50, offsets 0, 4, … 124, 4 bytes each.
- REF first checks offset 0 = 0xFFFFFF00 and offset 4 = 0x00FFFFFF (the EDID header
  as little-endian dwords) and waits 10 ms between reads.
- Only block 0 is read. The 8-bit offset field could reach 128–255 for block 1. Higher
  segments would need the DDC segment pointer (0x30), which this engine probably
  cannot do. DRM never reads VGA EDID; it offers built-in modes.

**IT66121 dongle** [REF][HW] (`ref/src/fl2000_hdmi.c:223-432,1864-1965`,
`drm/driver/fl2000_ite.c:123-258`). The connector's DDC goes through the ITE's DDC
master. Read it 32 bytes at a time with a quirk.

*Prepare once per block:*

1. If ITE 0x06 bit 2 (DDC bus hang) is set, run the abort sequence:
   1. Clear 0x20 bit 0.
   2. Set 0x04 bit 0.
   3. 0x10 = 0x01.
   4. Twice: write 0x15 = 0x0F, then poll 0x16 (up to 200 × 50 ms) until bit 7 (done)
      or any of bits 5/4/3 (error).
2. Clear the FIFO: 0x10 = 0x01, then 0x15 = 0x09.
3. Select bank 0.

*One DDC burst (segment s, offset o, count n ≤ 32):*

1. Twice: set 0x10 bit 0, then write 0x15 = 0x0F.
2. 0x15 = 0x09.
3. Write the dword at 0x10 as bytes [0x01, 0xA0, o, n].
4. Write the dword at 0x14 as bytes [s, 0x03, o, n]; 0x03 = EDID read.
5. Wait about 5–10 ms. Polling 0x16 bit 7 should also work [INF].
6. Pop **n − 3** bytes by reading byte 0x17 n − 3 times.

**Quirk:** a burst requested at offset o returns bytes o+3 … o+n−1. The first three
are lost; the mechanism is unexplained.

*So for block b (s = b/2, base = (b%2)·128), each 32-byte quarter at q = 0, 32, 64, 96:*

- Bytes q+3..q+31: burst at (base+q) with n = 32. Take the 29 bytes.
- Bytes q..q+2:
  - Block 0, quarter 0: use the fixed header bytes 00 FF FF.
  - Otherwise: burst at (base+q−3) with n = 6. Take the 3 bytes.

**Known gap:** for even blocks ≥ 2, quarter 0 would need offset −3. REF leaves those
three bytes zero; DRM's 8-bit offset wraps. Read the extension count from byte 126.
REF caps it at 7, DRM at 3.

**Timing:** EDID is slow (seconds). A hung DDC can block for tens of seconds. Do it on
a background thread, cache the result, and never during streaming start-up on the
UI path (`drm/notes/PROTOCOL.md:183-190`).

REF post-processes the EDID: it filters out modes the table lacks, and on USB 2 forces
800x600 only (`ref/src/fl2000_monitor.c:533-603`). That is policy, not protocol.

---

## 12. Quirks, limits, and disagreements between sources

### 12.1 USB 2.0

- At High Speed (bcdUSB 0x0210), practical bulk throughput is about 35–40 MB/s.
- 640x480@60 RGB565 (36.9 MB/s) works [HW]. Everything bigger needs REF's
  RGB555 + RLE compression (REF allows up to 800x600 on USB 2) or the untested
  8-bit mode.
- Fresco's README says USB 2 is "not supported" (`ref/README.md` §5).
- **Many Android phones have USB 2-only Type-C ports.** Check for SuperSpeed at
  runtime.

### 12.2 Multiple adapters and hubs

- Fresco deprecates more than one FL2000 per bus (`ref/README.md` §5).
- DRM ran two adapters at 1280x1024 on one xHCI, but only in RGB565 [HW]
  (`drm/README.md`).
- A USB 2 hub drops the adapter to High Speed.

### 12.3 Power

The adapter is bus-powered. No current figures appear in the sources; measure it.
Phone OTG supplies vary.

### 12.4 Other quirks

- **LPM:** keep U1/U2 rejected while displaying (0x0070 bits 19/20). REF also toggles
  0x0078 bit 17 to work around a U1/U2 wake bug.
- **Fake CD interface 3:** claim or ignore it, but keep the OS away from it.
- **0x8020 bit 28** reads 0; always write it as 1.
- **0x8004** must be programmed one bit at a time, in REF's order.
- **The 64-bit swap is mandatory.**
- **PLL** survives the app reset; so does 0x8004 bit 1. REF and DRM write the PLL
  *before* the app reset.
- On Linux the host-side DMA path needed persistent buffers at high transfer rates;
  per-transfer mapping caused IOMMU trouble. On Android, prefer long-lived direct
  buffers.

### 12.5 Source disagreements

| Topic | REF | DRM | Other | Suggestion |
|---|---|---|---|---|
| 0x8000 bits 8/9 | 8 = underflow, 9 = overflow (`ref/src/fl2000_def.h:58-59`, `ref/src/fl2000_interrupt.h:28-29`) | 8 = overflow, 9 = underflow (`drm/driver/fl2000_drv.c:72-73`, `drm/notes/PROTOCOL.md:206-210`) | EXT agrees with REF | Trust REF/EXT. |
| 0x8004 high bits | 24 compression, 25 8-bit, 26 palette, 27 first-byte, 31 RGB555 (`ref/src/fl2000_monitor.c:349-404`) | Notes list 22 compress, 24 palette, 27 disable_halt, 28 force_de, 29 vga555 (`drm/notes/PROTOCOL.md:214-220`); its code uses REF's bits | EXT agrees with REF | The DRM note is stale; trust REF. |
| 0x8020 bits 30/28 at init | Set on all dongles, with a 750 ms wait between (`ref/src/fl2000_dongle.c:15-42`) | VGA only; said to corrupt 0x8004 on IT66121 dongles (`drm/driver/fl2000_hw.c:164-182`) | — | Follow DRM. Note that DRM still writes bit 28 on every I²C op (`drm/driver/fl2000_hw.c:103`), so bit 30 (or the missing wait) is the real suspect. |
| Interface for bulk | IF1 current alt on kernels < 5.0; IF0 alt 1 on ≥ 5.0 (`ref/src/fl2000_dev.c:70-91`) | IF0 alt 1 | OSMO: IF0 alt 1, falling back to IF1 | Use IF0 alt 1. |
| End-of-frame marker | Separate ZLP transfer after each frame | Same, after chunked data | klogg: zero-packet flag only (short-packet end) | Always send a ZLP. |
| Clearing lbuf flags | — | Write 0x8000 back | EXT: write-back fails; use 0x8004 bit 12 | Test both. |
| 0x8088 bit 10 | Cleared once at init | Cleared at every mode set | — | Harmless to do both. |
| AVI DB3 for non-CEA modes | 0 | 0x08 (full range) | — | Use 0x08 for PC modes. |
| ITE setup bracket | Sets 0x803C bit 25 around it | Does not | — | Optional. |
| VGA EDID | Read at 0x50 | Not read | — | Use REF's method. |
| Final 0x8004 bit 7 | Always set (DAC/external enable) | Always set | OSMO ends with 0x8004 = 0x2 (bit 7 clear) and still drives its DAC | Keep bit 7 set for display use. |

---

## 13. Open questions (verify on hardware)

1. The exact descriptor layout: endpoints per interface and alt setting, `bMaxBurst`,
   and the interrupt endpoint's packet size and interval.
2. Whether a short final packet without a ZLP ends a frame. Whether the frame length
   must be a multiple of 8. Whether non-final short chunks break frames.
3. The default and required sync polarity (0x8004 bits 2/3) for VGA monitors that
   care, for example 640x480 −/−, 1024x768 −/−, 720p +/+. Read 0x8004 after reset
   to see the default. LinkDesk assumes set = positive; its "Sync polarity" setting
   lets a user compare (§8.1).
4. Whether VGA EDID at 0x50 works before 0x8020 bits 28/30 are set, and whether those
   bits survive the app reset that the mode set performs.
5. What the 1-byte interrupt payload encodes.
6. Clearing underflow/overflow flags: 0x8000 write-back vs 0x8004 bit 12. LinkDesk no
   longer writes 0x8000 while streaming (§10.3); the adapter test still compares both.
7. Whether RGB555+RLE (REF) or 8-bit mode actually displays correctly on USB 2.
   Nobody but Fresco has tested either.
8. The cause of the IT66121 DDC "lost first 3 bytes" quirk, and a correct way to read
   even extension blocks ≥ 2.
9. Whether Android `UsbRequest.queue(null)` / 0-length `bulkTransfer` really emits a
   ZLP on every vendor kernel.
10. Behaviour behind Android-side USB 3 hubs, and the power draw.
11. The meaning of 0x0070 bit 13 and 0x8088 bit 10. Both are carried over blindly.

---

## 14. Minimal recipe: plug in → init → EDID → 1280x720@60 → stream

Notation:

- `rd/wr(reg)`: §3 control transfers.
- `set/clr(reg, bit)`: one read-modify-write per bit.
- `i2c_rd/i2c_wr(addr, off)`: §4.
- `ite_*`: byte access to slave 0x4C.

**1. Enumerate**

1. Filter on VID 0x1D5C / PID 0x2000 and get permission.
2. `openDevice`.
3. Read `bcdUSB` from the raw descriptors. If < 0x0300, you are on USB 2: offer only
   640x480 RGB565.
4. Claim IF0 with force. Select IF0 alt 1 and find bulk OUT 0x01.
5. Optional: claim IF2 (interrupt IN 0x83). Claim IF3 with force to evict mass
   storage; no I/O on it.

**2. Base init**

1. set(0x0070, 20); set(0x0070, 19).
2. set(0x8048, 15) (app reset), then sleep 50 ms.

**3. Dongle type**

1. `id = i2c_rd(0x4C, 0)`. HDMI if the status is OK, `(id & 0xFFFF) == 0x4954`, and
   `((id >> 16) & 0xFFF) == 0x612`.
2. HDMI: set ITE 0x04 bit 5, sleep 300 ms, run the power-up table (§7.1).
3. VGA: set(0x8020, 30), sleep 750 ms, set(0x8020, 28). REF also does this for HDMI;
   DRM says don't.
4. clr(0x8088, 10).

**4. Monitor / EDID** (background thread)

- VGA:
  1. `st = rd(0x8000)`; bit 0 means connected.
  2. Read 128 bytes from slave 0x50 in 4-byte steps.
  3. Validate the header and checksum.
- HDMI:
  1. Wait for ITE 0x0E bit 6 (HPD). DRM polls up to 3 s at probe.
  2. Read block 0 with the §11.2 procedure. Read extensions if byte 126 > 0.
- Confirm 1280x720@60 is offered (DTD or CEA VIC 4), or let the user force it.

**5. Pre-display**

1. clr(0x0078, 17).
2. set(0x0070, 20); set(0x0070, 19).

**6. Mode set 1280x720@60**

Choose the wire format: RGB24 (165.9 MB/s) on USB 3, or RGB565 (110.6 MB/s) for
extra margin.

1. wr(0x802C, 0x00346107).
2. set(0x8048, 15), then sleep 50 ms.
3. Assert rd(0x802C) == 0x00346107.
4. For b in [22, 24, 19, 21, 13, 27, 28, 29]: clr(0x803C, b). Then set(0x803C, 28).
5. For b in [28, 6, 31, 24, 25, 26, 27, 1]: clr(0x8004, b).
6. set(0x8004, 0).
7. If RGB565: set(0x8004, 6). RGB24 sets nothing.
8. set(0x8004, 7).
9. Write and read back:
   - wr(0x8008, 0x05000672)
   - wr(0x800C, 0x00280105)
   - wr(0x8010, 0x02D002EE)
   - wr(0x8014, VGA ? 0x01F5001F : 0x01A5001A)
10. wr(0x801C, rd(0x801C) & 0xC000FFFF).
11. set(0x0070, 13); clr(0x8088, 10).
12. `setInterface(IF0 alt 1)` again.
13. HDMI only, §7.3:
    1. Optionally set(0x803C, 25).
    2. AV mute on.
    3. AVI InfoFrame: VIC 4, DB2 = 0xA8.
    4. Video on with pixel clock 74.25 MHz (< 80 MHz → low AFE).
    5. AV mute off.
    6. Optionally clr(0x803C, 25).

**7. Stream**

1. Frame size: 1280 × 720 × 3 = 2,764,800 B for RGB24, or 1,843,200 B for RGB565.
   Both are multiples of 1024 and of 8.
2. Allocate 3+ immutable frame buffers and a USB ring, for example 16 × 256 KiB
   direct buffers. Keep the total under about 8 MiB because of the usbfs cap.
3. Producer:
   1. Capture.
   2. Convert to B,G,R (or RGB565 LE) with no stride.
   3. Rotate every u64 by 32.
   4. Publish it as "latest".
4. USB thread, forever:
   1. Take "latest", or reuse the previous frame if there is no new one.
   2. Queue its bytes in 1024-multiple chunks.
   3. Queue the ZLP.
   4. Keep a few chunks in flight. Never let the queue run dry.
5. Optional pacing (§10.4): sample 0x8000 bits 25:10 every few seconds to measure the
   true refresh rate, and submit one frame per period.
6. Interrupt or poll handler:
   1. On every 0x8000 read, check bits 30/31 (hot-plug) and bits 8/9 (underflow /
      overflow).
   2. On unplug: stop streaming, clr(0x803C, 26), set(0x0078, 17).

**8. Stop**

1. Cancel transfers.
2. HDMI: AV mute on, ITE 0x61 = 0x10.
3. set(0x8048, 15).
4. Return IF0 to alt 0 and release the interfaces.

---

## 15. Summary of the hardest parts

1. **Getting a picture at all** depends on several facts that are easy to miss:
   - the 64-bit half swap;
   - the one-bit-per-write 0x8004 sequence;
   - the 0x8020 detect bits on VGA dongles;
   - IF0 alt 1 as the bulk interface;
   - a ZLP after every frame.
2. **Sustained streaming with no frame buffer:**
   - the host must never stop;
   - it must resend the last frame;
   - it must respect the usbfs memory cap on Android;
   - it must cope with the vsync race (pacing via the hardware frame counter).
3. **IT66121 EDID over a 4-byte I²C engine**, with the 3-byte loss quirk. It is slow
   (seconds) and needs bus-hang recovery.
4. **Bandwidth:** USB 3 is essentially required. On USB 2 phones only 640x480 RGB565
   is proven; anything more needs REF's untested-elsewhere RLE format.
