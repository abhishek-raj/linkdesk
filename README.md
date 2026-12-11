# LinkDesk

A terminal for an external monitor, driven from an Android phone. LinkDesk opens an SSH
session (by default to Termux's `sshd` on the same phone), renders the terminal into
full-HD frames, and lets an external keyboard and mouse control it while the phone's
touchscreen stays free for other apps.

Rendering a terminal directly is much lighter than running an X server, desktop and VNC,
and gives sharper text for tools like Neovim.

**Status:** frames are shown in an in-app preview. DisplayLink output (via the official
DisplayLink Direct SDK) is the next milestone; a VNC backend for graphical apps is planned
after that.

## Requirements

- Android 14 or newer. Taking mouse events away from other apps
  (`AccessibilityServiceInfo.setMotionEventSources`) was added in Android 14.
- An SSH server. For Termux: `pkg install openssh`, then `sshd` (listens on port 8022).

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

## How it works

```
external keyboard/mouse ─▶ InputCaptureService ─▶ SessionManager ─▶ RemoteTerminal ─▶ SSH shell
                           (accessibility)                           │  ▲
                                                                     ▼  │ output
                                                       Termux emulator + renderer
                                                                     │
                                                              FrameSink (preview; DisplayLink next)
```

| Package | Responsibility |
|---|---|
| `ssh` | sshj connection, the app's Ed25519 client key, trust-on-first-use host keys |
| `terminal` | `RemoteTerminal` (emulator, rendering, I/O threads), key encoding, mouse reporting |
| `input` | Accessibility capture service, pointer tracking, key routing, capture state |
| `session` | The single session's lifecycle, outliving the activity |
| `display` | Frame sinks |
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
  thread and a writer thread. Redraws are coalesced to at most 60 per second.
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
copies the session state, the app's thread stacks, terminal counters and its recent
warnings, for when there is no adb to read logs.

## Known limitations

- Dead keys (compose accents) are ignored; OSC 52 clipboard is not supported yet.
- Only the left mouse button reports drags, matching Termux's emulator.
- With no external display yet, frames are still rendered while the preview is hidden.
- Google Play would require an accessibility-use declaration; the app is meant for
  sideloading for now.

## License

LinkDesk is licensed under the [Apache License 2.0](LICENSE).

It uses Termux's `terminal-emulator` and `terminal-view` (Apache-2.0, unlike the rest of
Termux), [sshj](https://github.com/hierynomus/sshj) (Apache-2.0) and
[Bouncy Castle](https://www.bouncycastle.org/) (MIT).
