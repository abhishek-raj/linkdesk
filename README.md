# LinkDesk

A terminal for an external monitor, driven from an Android phone. LinkDesk opens an SSH
session (by default to Termux's `sshd` on the same phone), renders the terminal at the
monitor's resolution, sends it to a USB DisplayLink adapter, and lets an external keyboard
and mouse control it while the phone's touchscreen stays free for other apps.

Rendering a terminal directly is much lighter than running an X server, desktop and VNC,
and gives sharper text for tools like Neovim.

**Status:** terminal output works on DisplayLink monitors and in an in-app preview. A VNC
backend for graphical apps is planned.

## Requirements

- Android 14 or newer. Taking mouse events away from other apps
  (`AccessibilityServiceInfo.setMotionEventSources`) was added in Android 14.
- An SSH server. For Termux: `pkg install openssh`, then `sshd` (listens on port 8022).
- For a monitor: a DisplayLink USB adapter or dock (USB vendor ID `0x17E9`) and an arm64
  phone. Ordinary USB-C video (DisplayPort Alt Mode) is not used.

## Build and install

Built on the phone itself with
[termux-android-dev](https://github.com/abhishek-raj/termux-android-dev); any normal
Android SDK setup works too. Needs SDK platform `android-37.2`.

```bash
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug         # needs adb, e.g. adb-local from termux-android-dev
```

Without adb, `termux-open app/build/outputs/apk/debug/app-debug.apk` opens the package
installer.

### DisplayLink support (optional)

DisplayLink output uses [DisplayLink Direct](https://github.com/DisplayLink/displaylink-direct),
a proprietary SDK from Synaptics, and [libusb](https://libusb.info). Neither is part of this
repository. Fetch them, after reading the
[SDK license](https://github.com/DisplayLink/displaylink-direct/blob/v2.1.0/LICENSE), with:

```bash
./scripts/fetch-displaylink-sdk.sh --accept-license   # into third_party/, checksum-verified
./gradlew assembleDebug                               # now includes DisplayLink output
```

The native build needs NDK `27.2.12479018` and CMake `3.22.1`. On a phone, set them up as
described in termux-android-dev. Without `third_party/`, the app builds without native code
and shows DisplayLink as not included.

Keep APKs built with the SDK for your own use: the SDK license restricts redistributing it,
and the bundled libusb is LGPL-2.1.

## Use

1. Open LinkDesk and copy **This app's SSH key**. Append it to `~/.ssh/authorized_keys` on
   the server (in Termux: `echo '<key>' >> ~/.ssh/authorized_keys`), and start `sshd`.
2. Connect. The defaults (`127.0.0.1:8022`) reach Termux on the same phone; Termux accepts
   any username.
3. Turn on **LinkDesk input capture** in Android's Accessibility settings.
4. Switch on **Send external keyboard and mouse to the terminal**. Keyboard and mouse now
   drive the terminal, even when another app is in front. The touchscreen and the phone's
   own buttons are never captured.
5. Give the keyboard and mouse back with **Ctrl+Alt+Esc**, the **Release** button in the
   notification, or the switch.
6. Use **−** and **+** next to **Text size** to fit more or fewer lines; it applies to the
   open session immediately and is remembered.
7. Plug in the DisplayLink adapter with a monitor attached, and allow LinkDesk to use it
   (from Android's prompt or **Allow USB access**). The terminal switches to the monitor's
   resolution; modes above 2560×1440 are stepped down to keep rendering smooth. Pick any
   mode the monitor supports under **Resolution**; the choice is remembered. Turn off
   **Send the terminal to the monitor** to stop output without unplugging the adapter.

## How it works

```
external keyboard/mouse ─▶ InputCaptureService ─▶ SessionManager ─▶ RemoteTerminal ─▶ SSH shell
                           (accessibility)                           │  ▲
                                                                     ▼  │ output
                                                       Termux emulator + renderer
                                                                     │
                                                CompositeFrameSink ─▶ preview
                                                                   └─▶ DisplayLinkOutput ─▶ JNI ─▶ DisplayLink Direct ─▶ USB adapter
```

| Package | Responsibility |
|---|---|
| `ssh` | sshj connection, the app's Ed25519 client key, trust-on-first-use host keys |
| `terminal` | `RemoteTerminal` (emulator, rendering, I/O threads), key encoding, mouse reporting |
| `input` | Accessibility capture service, pointer tracking, key routing, capture state |
| `session` | The single session's lifecycle, outliving the activity |
| `display` | Frame sinks |
| `displaylink` | USB permission and adapter lifecycle, monitor detection and mode choice, frame output |
| `app/src/main/cpp` | JNI bridge to DisplayLink Direct, libusb build, USB workarounds for non-rooted Android |
| `ui` | Compose settings screen and preview |

Design notes:

- **Input capture** uses an accessibility service: it sees key events before apps and, on
  Android 14+, can consume mouse events. Key filtering is enabled only while a session is
  connected, and mouse interception only while capture is on. `KeyRouter` keeps every
  app's key stream well-formed when capture toggles mid-keypress.
- **Pointer** position is tracked from Android's relative mouse movement, so it is not
  limited by where the phone's own cursor stops at the screen edge. The phone may still
  show its cursor; clicks never reach phone apps while capture is on.
- **Threading:** each session has a terminal thread (emulator and rendering), a reader
  thread and a writer thread. Redraws are coalesced to at most 60 per second, and bursts of
  mouse events are merged into one update.
- **Change tracking:** text is rendered into its own bitmap and the mouse cursor is drawn
  on a copy, so moving the mouse only repaints the cursor's old and new spots. Text is
  re-rendered only when the terminal changes, and only the changed rows (found by
  comparing per-row signatures) and cursor spots are sent to the monitor.
  **Redraw the whole screen every frame** (under Troubleshooting) turns all of this off.
- **DisplayLink:** adapters are opened through `UsbManager` and handed to the SDK, so no
  root is needed. Frames are Android `ARGB_8888` bitmaps sent as the SDK's `XBGR` format.
  Small libc interposers (adapted from the SDK's MIT-licensed Android sample) keep libusb
  away from operations that SELinux denies to apps. Adapter firmware is never updated.
- **Security:** the client key is generated on the device and stored in
  `noBackupFilesDir`. A host's first key is remembered; a different key is refused until
  you tap **Forget saved host key**. The accessibility service reads no screen content.

## Tests

```bash
./gradlew testDebugUnitTest          # JVM unit tests, no device needed
./scripts/ssh-integration-test.sh    # end-to-end SSH against a throwaway sshd
```

The integration script starts its own `sshd` on `127.0.0.1:18022` with a temporary host
key and `authorized_keys`, so your `~/.ssh` is never touched.

## Troubleshooting

The line under the preview counts frames rendered, shown and dropped. **Copy diagnostics**
copies the session state, per-stage timings (mouse queueing, drawing, each output), the
app's thread stacks, terminal counters and its recent warnings, for when there is no adb
to read logs. If the monitor shows leftover text or cursor trails, turn on
**Redraw the whole screen every frame**.

## Known limitations

- Dead keys (compose accents) are ignored; OSC 52 clipboard is not supported yet.
- Only the left mouse button reports drags, matching Termux's emulator.
- One DisplayLink adapter and its first monitor are used; DisplayLink builds are arm64 only.
- Frames are rendered and compressed on the CPU.
- Google Play would require an accessibility-use declaration; the app is meant for
  sideloading for now.

## License

LinkDesk is licensed under the [Apache License 2.0](LICENSE).

It uses Termux's `terminal-emulator` and `terminal-view` (Apache-2.0, unlike the rest of
Termux), [sshj](https://github.com/hierynomus/sshj) (Apache-2.0) and
[Bouncy Castle](https://www.bouncycastle.org/) (MIT).
`app/src/main/cpp/android_usb_shims.cpp` is adapted from the DisplayLink Direct Android
sample (MIT, Synaptics Incorporated). The optional DisplayLink Direct SDK (proprietary) and
libusb (LGPL-2.1) are downloaded separately and keep their own licenses.
