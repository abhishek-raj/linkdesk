# LinkDesk

A terminal for an external monitor, driven from an Android phone. LinkDesk opens an SSH
session (by default to Termux's `sshd` on the same phone), renders the terminal at the
monitor's resolution, sends it to a USB DisplayLink adapter, and lets an external keyboard
and mouse control it while the phone's touchscreen stays free for other apps.

Rendering a terminal directly is much lighter than running an X server, desktop and VNC,
and gives sharper text for tools like Neovim.

**Status:** terminal output works on DisplayLink monitors and in an in-app preview. An
experimental web browser (Mozilla GeckoView) can be shown on the monitor instead of the
terminal. A VNC backend for graphical apps is planned.

## Requirements

- Android 10 or newer. On Android 14 and newer, a physical keyboard and mouse can control the
  monitor while other apps are open. Before Android 14, Android only lets the keyboard be
  taken that way (taking mouse events from other apps,
  `AccessibilityServiceInfo.setMotionEventSources`, came in Android 14), so the mouse works
  while LinkDesk's touchpad screen is open.
- An SSH server. For Termux: `pkg install openssh`, then `sshd` (listens on port 8022).
- For a monitor: a DisplayLink USB adapter or dock (USB vendor ID `0x17E9`) and an arm64
  phone, or a Fresco Logic FL2000DX USB 3 to VGA/HDMI adapter (USB ID `1d5c:2000`, see
  [Fresco Logic adapters](#fresco-logic-adapters)). Ordinary USB-C video (DisplayPort Alt Mode)
  is not used.

## Build and install

Download `linkdesk-VERSION.apk` from [Releases](https://github.com/abhishek-raj/linkdesk/releases).
Releases all have the same signature, so a newer one installs over an older one and keeps its
settings and SSH key.

To publish one, raise `versionCode` and `versionName` in `app/build.gradle.kts`, commit, then
push a tag with the same version: `git tag v0.1.0 && git push origin v0.1.0`.
[GitHub Actions](.github/workflows/release.yml) builds, tests, signs and publishes it.

Every push is also [built and tested](.github/workflows/build.yml), and its debug APK is
attached to the run as an artifact together with the licenses of what it contains. Debug APKs
are signed with a different throwaway key on each run and cannot replace a release, so
uninstall the installed one first.

**If Play Protect blocks the install** ("App blocked" for apps installed from a file that
use accessibility), install the **no-accessibility** APK from the same place instead. It leaves
the accessibility service out of the manifest and is otherwise the same app, but a keyboard
and mouse then reach LinkDesk only while its touchpad screen (**Open touchpad and keyboard**)
is open, not while other apps are in front. Installing over adb is not blocked either.

To build it yourself, any normal Android SDK setup works: it needs SDK platform
`android-37.2`, plus NDK `27.2.12479018` and CMake `3.22.1` for DisplayLink support.

```bash
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleNoAccessibility  # without the accessibility service, see above
./gradlew installDebug         # needs adb
```

### Building on the phone (Termux)

LinkDesk can be built on an arm64 phone in [Termux](https://termux.dev). Google's SDK tools
and NDK are made for x86_64 computers, so a setup script installs Termux's native `aapt2`,
`cmake` and `ninja`, and an arm64 build of NDK r27c from
[android-ndk-custom](https://github.com/HomuHomu833/android-ndk-custom), a third-party build.
Every download is checked against a pinned checksum. It needs about 3 GB of free space.

```bash
pkg install git
git clone https://github.com/abhishek-raj/linkdesk && cd linkdesk
bash scripts/setup-termux.sh --accept-displaylink-license   # omit the flag to skip DisplayLink
./gradlew --no-daemon assembleDebug
```

The script asks you to accept the Android SDK licenses, installs only the Termux packages
that are missing, and can be run again safely. It uses `$ANDROID_HOME` if set, otherwise
`~/android-sdk`.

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

The native build needs NDK `27.2.12479018` and CMake `3.22.1`. Without `third_party/`, the
app builds without native code and shows DisplayLink as not included.

The SDK's license (section 2(c)) allows redistributing it unmodified, in object code, for use
with Synaptics chips, which DisplayLink adapters are. If you share an APK built with it,
include the SDK's `LICENSE` and `NOTICE` (it contains Mbed TLS, Apache-2.0), and for libusb
(LGPL-2.1), its license and where to get its source; the GitHub Actions artifact does this.

## Use

On first start, LinkDesk shows what each feature needs (accessibility for keyboard and mouse
capture, notifications for the capture and screen-sharing notices, USB access for the
monitor) with buttons to
allow each. The **Permissions** page at the top of the app shows the same at any time, and
explains Android's "restricted settings" step for apps not installed from Google Play.

1. Open LinkDesk and copy **This app's SSH key**. Append it to `~/.ssh/authorized_keys` on
   the server (in Termux: `echo '<key>' >> ~/.ssh/authorized_keys`), and start `sshd`.
2. Connect. The defaults (`127.0.0.1:8022`) reach Termux on the same phone; Termux accepts
   any username.
3. Turn on **LinkDesk input capture** in Android's Accessibility settings (the Permissions
   page links there).
4. Switch on **Send external keyboard and mouse to LinkDesk**. Keyboard and mouse now
   drive the terminal (or the browser), even when another app is in front. The touchscreen and the phone's
   own buttons are never captured.
5. Give the keyboard and mouse back with **Ctrl+Alt+Esc**, the **Release** button in the
   notification, or the switch.
6. Use **−** and **+** next to **Text size** to fit more or fewer lines; it applies to the
   open session immediately and is remembered.
7. Plug in the DisplayLink adapter with a monitor attached, and allow LinkDesk to use it
   (from Android's prompt or **Allow USB access**). The terminal switches to the monitor's
   resolution; modes above 2560×1440 are stepped down to keep rendering smooth. Pick any
   mode the monitor supports under **Resolution**; the choice stays with that monitor (it is
   recognised by its EDID), whichever port it is plugged into. Turn off
   **Send to the monitor** to stop output, terminal or browser, without unplugging the
   adapter.
8. To browse instead, choose **Browser** under **On the focused screen** (or tap **Open browser**).
   The monitor shows a browser window, toolbar and page, that the captured keyboard and mouse
   control; new tabs show a page with a search box, top sites, recent bookmarks and the
   shortcuts. Type addresses or search words in its address bar (matching bookmarks and
   history show under it, the most visited and recent first; ↓ ↑ and Enter, or a click); the phone's **Open an address or search** field does the
   same from the phone. **Terminal** and **Browser** switch what the focused monitor shows. Desktop
   shortcuts work: Ctrl+L, Alt+←/→ (or the mouse's back and forward buttons), Alt+Home, F5,
   Ctrl+F and F3 to find in the page, and F11 to hide the toolbar. Pages can go fullscreen
   (videos, for example); Esc leaves fullscreen. Dropdowns and page dialogs open on the
   monitor.
   **Tabs** work as on desktop browsers: Ctrl+T or **+** opens one, Ctrl+W, its × or a
   middle-click closes it, Ctrl+Shift+T reopens it, and Ctrl+Tab, Ctrl+PgUp/PgDn and
   Ctrl+1-9 switch. Links meant for a new window open in a new tab; a middle-click or
   Ctrl+click on a link opens it in a tab behind the current one, and Shift+click or
   Ctrl+Shift+click in front of it.
   **Windows** each have
   their own tabs; one is on the monitor at a time: Ctrl+N opens one, Ctrl+Alt+←/→ switch,
   Ctrl+Shift+W closes one. The phone's Browser card lists every window's tabs; tap one to
   show it. Windows and tabs come back when the browser starts again, also a tab opened just
   before (it keeps the address it was asked to load until the page reports one).
   **Private windows**: Ctrl+Shift+P, the mask button beside the tab strip's +, a right-click on
   the + (New tab, New window, New private window), the library button's menu, or "Open link
   in new private window" in a link's right-click menu opens a private window, on the same
   monitor as Ctrl+N does, as in desktop Firefox: a purple tab strip and toolbar with a mask at
   the left. Each monitor's window can be private or normal. Its tabs (Ctrl+T) and the links
   opened from it stay private; nothing from it is saved (see [Privacy](#privacy)). The phone
   lists it as a private window and does not preview it while it is on a monitor.
   A tab whose page process crashed or was ended by Android (e.g. short of memory) shows ⚠
   in the tab strip and reopens where it was when shown, reloaded (F5, Ctrl+R) or given an
   address; the tab shown on a monitor reopens by itself, at most once every 30 seconds so a
   page that keeps crashing waits for Reload.
   **Right-click** opens a menu for the page, a selection, a text field, a link or an image
   (open in a new tab or window, copy, paste, save, search, back, reload, view source).
   **Zoom** with Ctrl+wheel,
   Ctrl+= and Ctrl+−, or the **− 100% +** control in the toolbar; Ctrl+0 resets it, and each
   site keeps its zoom. **Copy and paste** with Ctrl+C, Ctrl+X and Ctrl+V share the phone's
   clipboard. **Downloads** are saved to Downloads/LinkDesk and listed on the phone, where
   they can be opened; **file uploads** open the phone's file picker.
   **Bookmarks and history**: Ctrl+D or the star beside the address bookmarks the page (filled
   while it is bookmarked) or removes it. The library button next to it, Ctrl+Shift+O and
   Ctrl+H open the bookmarks and history pages: search, open (middle- or Ctrl+click for a new
   tab), edit a bookmark's name, address and folder (one level), delete; import and export
   bookmarks files as Firefox and Chrome write them (`bookmarks.html`), through Android's file
   picker on the phone. History is grouped by day, with delete and "clear last hour / today /
   all"; 90 days are kept, and visited links show as visited. Every window shares the same
   bookmarks and history.
   **Link addresses**: pointing at a link (or, with the pointer off the page, reaching it with
   Tab) shows its address at the bottom left of that window's page, as desktop browsers do, to
   spot fake links: the site's own name (the registrable domain, e.g. **evil.net** in
   `login.example.com.evil.net`, or after an `@`) in bold, international hosts in their `xn--`
   form so look-alike letters show, other addresses (`javascript:`, `mailto:`, `data:`,
   `file:`) as they are. Long addresses lose the middle of their path, never the site's name.
   It moves to the right while the pointer is under it, and goes when the pointer moves onto
   the toolbar, another monitor or a terminal. **Show link addresses** on the phone's Browser
   card turns it off. The registrable domain is found from a built-in list of shared suffixes
   (co.uk, github.io and the like), not the full public suffix list.
   **Extensions** are Firefox extensions from addons.mozilla.org; uBlock Origin comes
   preinstalled as the ad blocker. "Add to Firefox" (or any link to a signed `.xpi` over https)
   asks first on the monitor, Firefox-style, listing what the extension may do (Enter cancels;
   Add takes clicks after a moment); updates that want more permissions, and extensions asking
   for optional ones, ask the same way, in the focused window. Each window shows their buttons
   at the right of its address bar, with their badge, tooltip and popup (Esc or a click beside
   it closes it); beyond three, the rest go in a puzzle-piece menu. Address-bar (page action)
   buttons show there too while the extension shows them. A popup opens in the window whose
   button was clicked; extensions act on the selected tab of the focused window. The phone's
   **Extensions** card lists them with a switch, Options, Remove (after asking), **Get
   extensions** and **Check for updates** (also done by itself once a day); Options and Get
   extensions open a tab in the focused window. uBlock Origin can be turned off or removed
   like any other, and stays removed.
9. **Save battery** limits the browser to 30 frames per second. When the phone gets warm,
   LinkDesk lowers the limit by itself (to 30, then 15) and says so. **Quit** stops the
   browser, the terminal session, monitor output and capture until you open LinkDesk again;
   swiping the app away does not, because Android keeps its accessibility service running.
10. No keyboard or mouse? **Open touchpad and keyboard** turns the phone into both, without
    the accessibility service. One finger moves the pointer (faster when it moves quickly),
    a tap clicks, a two-finger tap right-clicks, two fingers scroll, and tapping then tapping
    again and holding drags; **Left** and **Right** buttons work too. A touch Android takes
    away, such as the system back gesture from the edge, does not click or right-click; a
    drag in progress is let go where it is. **Keyboard** opens the
    phone's keyboard, and the extra keys row adds Esc, Tab, Ctrl, Alt, arrows, Home, End, Page
    Up/Down and, under **FN**, F1-F12. Ctrl and Alt apply to the next key; tap twice to lock
    them. **Natural scrolling** sets which way two fingers scroll. **Pointer size** (Small,
    Normal, Large, Extra large: 20, 28, 40 or 56 monitor pixels tall) changes the pointer on
    every monitor at once, browser windows and terminals alike. While this screen is open it
    also takes a connected mouse (Android's pointer capture) and keyboard, without the
    accessibility service: this is how the mouse works before Android 14. **Release mouse**
    or Ctrl+Alt+Esc gives the mouse back to the phone.
11. **Several monitors.** Every connected DisplayLink adapter, every output of a dock and every
    Fresco Logic adapter is used: a dual-output dock and a single adapter make three monitors.
    Each monitor shows one thing: a terminal, a browser window, the phone's own screen, or
    nothing (then it shows its number). On the phone, each monitor has a row: tap **Monitor N**
    to give it the keyboard and the phone's preview, pick what it shows (a terminal, **New
    terminal**, a browser window, **Phone screen**, or nothing), its
    resolution, and its place with **←** and **→**; **Identify** shows every monitor's number
    and name on it for a few seconds.
    - Monitors sit side by side, left to right: the pointer moves on to the next monitor at the
      left and right edges (not while a button is held), and clicking a monitor gives it the
      keyboard.
    - **Ctrl+Alt+Shift+←/→** moves the keyboard to the previous or next monitor;
      **Ctrl+Alt+Shift+PgUp/PgDn** moves what the focused monitor shows there, leaving the
      monitor it left empty; **Ctrl+Alt+T** opens a terminal on the focused monitor (terminal 1
      if it is not connected, else a new one with its own SSH connection, which closes when its
      shell exits); **Ctrl+Alt+P** shows the phone's screen there.
    - In the browser, **Ctrl+N** opens a window on the same monitor, and **Ctrl+Alt+←/→**
      cycles through the windows no other monitor shows.
    - Order and content are remembered per setup, the set of monitors connected together. The
      same set gets them back; with a monitor unplugged, the others keep the order and content
      they had with it, and when it comes back it shows what it showed, if that is still
      open and on no other monitor. A set never seen before starts with the monitors in port
      order, DisplayLink ones first. Terminals other than the first do not survive restarting
      the app.
12. **Phone screen.** A monitor can show the phone's own screen, mirrored. Choosing **Phone
    screen** for it (or Ctrl+Alt+P) asks on the phone first, with Android's screen-sharing
    question, every time: each answer is good for one session. Meanwhile the monitor says what
    it waits for; declined, it shows its number with a note saying so. The phone's screen is
    shown whole, as large as fits without being enlarged, between black bars, and turns with
    the phone. While it is shown, the phone says so at the top of LinkDesk's screen and in a
    notification, both with **Stop**; Android shows its own screen-sharing indicator too.
    Choosing something else for the monitor, unplugging it or Stop ends it. Apps that protect
    their screen (banking, protected video, passwords) show black.
    - With the input capture service (the usual APK), LinkDesk's pointer works the phone on
      that monitor: a click taps, pressing and moving drags or swipes, holding still is a long
      press (which a move turns into a drag, e.g. to move an icon), the wheel scrolls (a short
      swipe per notch), the right button is Back and the middle one Home. Android lets no app
      type into others, so while that monitor has the keyboard, a captured keyboard's keys go
      on to the phone itself, as without LinkDesk; the desk's shortcuts still work. While one
      of LinkDesk's own screens is in front on the phone (its touchpad above all, whose taps
      would click the mirror again, endlessly), no touches are sent: a finger that is down
      lifts, the right and middle buttons still go Back and Home, and the monitor and the
      phone say so until the phone shows another app.
    - In the no-accessibility APK nothing is injected: a mouse connected to the phone controls
      it directly, with Android's own pointer, and LinkDesk draws no pointer on that monitor
      (whether Android's own pointer shows in the picture depends on the phone).
13. **Font.** Terminals use JetBrains Mono Nerd Font, which has the icons Neovim plugins use.
    Under **Font**, pick Android's own monospace font, or **Choose a font file…** for any
    .ttf or .otf file (to reuse Termux's: `cp ~/.termux/font.ttf ~/storage/downloads/` in
    Termux, then choose it).

## How it works

```
external keyboard/mouse ─▶ InputCaptureService ─▶ SessionManager ─▶ RemoteTerminal ─▶ SSH shell
                           (accessibility)                           │  ▲
                                                                     ▼  │ output
                                                       Termux emulator + renderer
                                                                     │
                                                CompositeFrameSink ─▶ preview
                                                                   └─▶ Monitors ─▶ DisplayLinkOutput ─▶ JNI ─▶ DisplayLink Direct ─▶ USB adapter
                                                                                 └─▶ Fl2000Output ─▶ UsbDeviceConnection ─▶ FL2000 adapter
```

| Package | Responsibility |
|---|---|
| `ssh` | sshj connection, the app's Ed25519 client key, trust-on-first-use host keys |
| `terminal` | `RemoteTerminal` (emulator, rendering, I/O threads), key encoding, mouse reporting |
| `input` | Accessibility capture service, on-screen touchpad and keyboard, pointer tracking, key routing, capture state |
| `session` | The terminals' SSH sessions and their lifecycles, outliving the activity |
| `display` | Frame sinks (preview, screenshot, switchable outputs), monitor number cards, the pointer and its shapes, all monitors of every adapter type as one row (`Monitors`) |
| `desk` | What each monitor shows, keyboard focus, the pointer across monitors, saved layouts |
| `screen` | A private virtual display at the monitor's size, its frame copy and pointer, and input injection into its window |
| `mirror` | The phone's own screen on a monitor: screen-capture permission, foreground service, letterboxed frames, mouse to touch gestures |
| `browser` | GeckoView runtime and page, the browser window shown on the virtual display, desktop profile, extensions (install dialogs, toolbar buttons, popups, bundled uBlock Origin), bookmarks and history (`Places`, address suggestions) |
| `displaylink` | USB permission and adapters, every monitor (detection, EDID identity, modes, on/off), frame output |
| `fl2000` | Fresco Logic FL2000DX adapters: registers, I²C/EDID, HDMI transmitter, mode setting, frame conversion and streaming, the adapter test |
| `app/src/main/cpp` | JNI bridge to DisplayLink Direct, libusb build, USB workarounds for non-rooted Android |
| `ui` | Compose settings screen and preview |

Design notes:

- **Phone screen** uses MediaProjection: a consent activity asks (on Android 14+ for the
  whole display, `createConfigForDefaultDisplay`), then `MirrorService` goes into the foreground
  with type `mediaProjection` before the projection is taken, as Android 14 requires. The
  projection mirrors the phone's display into a virtual display already scaled to fit the
  monitor (`MirrorLayout`), whose `ImageReader` frames are copied into a monitor-sized frame
  between black bars, the pointer drawn on top as on other screens. Frames are taken at most
  as often as the browser's limit and the monitor's refresh rate allow, and only the picture's
  area is reported as changed; the DisplayLink output then sends only the tiles that changed.
  Rotation is followed through the projection's `onCapturedContentResize` (Android 14+) and
  the display's changes. The mouse on it is planned into gestures (`GesturePlanner`: tap,
  continued stroke for drags and long presses, short swipes for the wheel, global Back and
  Home) and dispatched through the accessibility service (`canPerformGestures`), each piece of
  a continued stroke sent once the previous one is done, so the finger keeps up. Every
  activity's resume and pause is counted (`ResumedActivities`): while any LinkDesk screen is
  in front, `GestureGate` lets only Back and Home through, so the mirror can never tap
  LinkDesk's own touchpad into clicking itself.
- **Input capture** uses an accessibility service: it sees key events before apps and, on
  Android 14+, can consume mouse events. Key filtering is enabled only while a session is
  connected, and mouse interception only while capture is on. `KeyRouter` keeps every
  app's key stream well-formed when capture toggles mid-keypress. Android auto-repeats only
  keys it delivers to a window, so `KeyRepeater` repeats a held captured key itself, at the
  system's key-repeat delay and rate.
- **On-screen touchpad and keyboard** feed the same router as captured input. The phone's
  keyboard is asked for raw key input, as Termux's terminal does (no suggestions or swipe
  typing): typed characters become key presses on a virtual keyboard, and characters with no
  key, such as emoji, are sent as text.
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
- **Browser work only when seen:** the browser works only while the monitor shows it or the
  phone shows the preview. Otherwise its page is made inactive (GeckoView stops drawing it and
  slows its timers), the virtual display stops producing frames, and GeckoView may pause in the
  background like any app. Frames are taken from the virtual display at most 60 times a second,
  30 with **Save battery** or when the phone is warm, 15 when it is hot (Android's thermal
  status), always ending with the latest frame. Each frame is copied once; the pointer is drawn
  over a small saved patch of the pixels under it.
- **Sending only what changed:** the DisplayLink output keeps a copy of the last frame it sent
  and compares each new frame with it in 32×32 tiles (`tile_diff.h`), within the regions the
  source reports as changed when it knows them. Only changed tiles are copied and sent, as at
  most 128 rectangles; unchanged frames are skipped. This matters most for the browser, whose
  virtual display gives no change information. The SDK sends from that copy, so the app does
  not wait for the monitor after submitting a frame, only before changing the copy for the
  next one. The phone preview shows at most 20 frames per second.
- **DisplayLink:** adapters are opened through `UsbManager` and handed to the SDK, so no
  root is needed. Monitors are found through the SDK's hotplug events; nothing runs on a timer
  while LinkDesk is idle. Before attaching, LinkDesk briefly claims the adapter's DisplayLink
  interface to detect another app (such as DisplayLink Presenter) already driving it. Frames are Android `ARGB_8888` bitmaps sent as the SDK's `XBGR` format.
  Small libc interposers (adapted from the SDK's MIT-licensed Android sample) keep libusb
  away from operations that SELinux denies to apps. Adapter firmware is never updated.
- **Fresco Logic:** the FL2000DX has no frame buffer, so a thread per monitor streams whole
  frames over USB bulk transfers without pause, sending the latest complete frame again until a
  new one is ready, one frame per refresh on deadlines timed by the adapter's frame counter
  (which the control thread reads once a second). Frames are converted on the thread that renders them into the chip's wire
  format (RGB24, or RGB565 where RGB24 would exceed about 220 MB/s, with every 8-byte group's
  halves swapped); only the regions that changed, widened to whole 8-byte groups, are
  converted, into one of three buffers the stream is not sending. The protocol is described in
  [docs/fl2000-protocol.md](docs/fl2000-protocol.md); LinkDesk's driver is written from those
  notes.
- **Browser:** the browser window is an ordinary Android window (a `Presentation`) on a
  private virtual display that only LinkDesk can draw on. Android renders it with the GPU;
  LinkDesk copies each frame, draws the pointer and sends it to the monitor. Captured input
  is injected into that window as a real mouse and keyboard would be. A desktop profile
  makes pages see a mouse with hover, no touchscreen, the monitor's screen size and one CSS
  pixel per monitor pixel, so sites use their desktop layouts. Pages lay out exactly as wide
  as the window, as on desktop Firefox: meta viewport tags are ignored.
- **Pointer shapes:** on a browser window the pointer takes the shape the page asks for (hand,
  text beam, resize arrows, grab, progress, not-allowed, crosshair, zoom and more), drawn with
  its hotspot where the pointer is. Gecko sets a pointer icon on its view, and after each
  pointer event the window's views are asked which icon shows there, as Android does for a real
  mouse, so the toolbar and tab strip keep the arrow. Each tab keeps the last shape its page
  asked for, for when it is shown again. Each monitor draws the shape of the window it shows;
  terminals show the arrow. Every shape scales with **Pointer size** around its hotspot, and is
  cut off at the monitor's edges, never mirrored or moved; changing the size puts back the
  pixels under the old pointer first and sizes the saved patch under it for the new one, so it
  leaves no trail.
- **Bookmarks and history:** the browser's own pages (new tab, bookmarks, history) are HTML
  pages in the built-in extension (`assets/linkdesk/extension/pages`), so they work like any
  page with the pointer and keyboard; they ask the app for bookmarks and history over the
  extension's native messaging, answered as JSON text. Bookmarks and history are in one small
  SQLite database (`Places`) shared by every window, read and written on a background thread;
  Gecko's history delegate records top-level visits to http(s) pages (no redirects or errors)
  and answers `:visited`. Visits older than 90 days, or beyond the newest 100,000, are dropped
  when the browser starts; suggestions and top sites rank pages by frecency (recent visits
  count more, bookmarks get a bonus).
- **Browser text fields:** the address, find and dialog fields take key events only (no input
  connection), so the phone's keyboard app can never type into them as well, and a key event
  that reaches a window twice is dropped (counted in diagnostics as duplicate keys).
- **Tabs and windows:** each tab is a GeckoSession; each window has its own virtual display,
  pointer and tab strip, so each monitor can show its own window. Only the selected tab of each
  window shown on a monitor is active; windows on no monitor have their displays paused. Restored tabs
  open their page only when first shown, and a tab whose page process crashed or was killed
  by Android reopens from its last saved state: the window takes the dead session out of its
  page view first (a session reopened while still shown stays blank) and shows it again after.
- **Security:** see [Security](#security).

## Privacy

A private window's tabs are GeckoView private sessions (`usePrivateMode`): Gecko keeps their
cookies, cache, site storage and site permissions in memory, shared by all private windows, and
drops them when the last private tab closes (closing a private window closes all its tabs;
closing the last window of all replaces it with a normal one). LinkDesk writes nothing from
them either (`PrivateBrowsing` decides what is kept):

- private windows are not saved, so they are not restored, and their crashed tabs reopen from
  memory only; a monitor that showed one shows nothing after a restart;
- no visits or page titles go into the history; links still show as visited from the normal
  history, and the address bar still suggests existing bookmarks and history;
- zoom levels and closed tabs (Ctrl+Shift+T) are kept in memory and go with the window;
- DRM is asked for each time; other site permissions are refused as in normal windows;
- extensions are off in private windows unless allowed there (the phone's Extensions card,
  "Allow in private windows"); uBlock Origin is allowed, once, and can be turned off like any
  other; an extension's tab (a welcome page, say) from a private window it may not run in
  opens in a normal window, and Options and Get extensions always do;
- certificate exceptions ("Accept the Risk and Continue") are temporary and go with the last
  private tab;
- the phone does not preview a private window on a monitor (with no monitor, the phone's
  preview is where it shows, so it does);
- its downloads are listed only in private windows, not in normal windows or the phone's
  Downloads card, and leave the list when the last private window closes (the files stay);
- Copy diagnostics and the app's log leave out its addresses, titles and errors: a private
  window's page appears as `<private>` with only loading, crashed and fullscreen flags.

What the user saves on purpose is kept: bookmarks (Ctrl+D, the star) and downloaded files,
which leave no entry in any history; "Save link / image" fetches them with the private
window's cookies and cache (`GeckoWebExecutor.FETCH_FLAGS_PRIVATE`). The new-tab page shows a
short note and no top sites. The phone's screen mirrored on a monitor is not affected.

## Security

LinkDesk handles two kinds of untrusted input: web pages in the browser, and whatever an SSH
server sends to the terminal. Both are handled by maintained libraries rather than our own
code, so the main job is keeping those libraries current. This section records what each
part relies on and what is still to be done. Versions are as of December 2026.

### Web browser

**Engine.** The browser is Mozilla's prebuilt [GeckoView](https://mozilla.github.io/geckoview/)
(`org.mozilla.geckoview:geckoview-arm64-v8a`, release channel) from Mozilla's Maven
repository: the same engine as Firefox for Android. LinkDesk does not build, patch or fork
Gecko; it only supplies the window, toolbar and input around it. From the engine it
inherits:

- Each site's content in separate processes running in Android's isolated-process sandbox
  (they appear as `sandboxed_tab_…` in diagnostics), and rendering in a separate GPU process.
- Firefox's TLS and certificate checks and same-origin policy.

**What LinkDesk changes.** `DesktopProfile` sets a few engine preferences so pages treat the
monitor as a desktop screen: pointer capabilities (`ui.primaryPointerCapabilities`,
`ui.allPointerCapabilities`), touch events off, meta viewport off (`dom.meta-viewport.enabled`),
classic scrollbars, display density, screen size, and mobile auto-zoom off. None of them relaxes a security check. They are written to a
file in app-private storage that GeckoView reads at startup; nothing else is read from it.

**Settings.** Each site runs in its own content process (site isolation, `fissionEnabled`).
Plain HTTP pages are upgraded to HTTPS (`allowInsecureConnections`), with an error page that
offers to continue without.

**Certificate errors** show Firefox's warning (`app/src/main/assets/linkdesk/error.html`): "Go
back" first, and "Advanced…" with the reason (unknown issuer, self-signed, expired or not yet
valid, wrong host name, revoked), the NSS error code and the certificate (issued to and by,
validity, names, SHA-256 fingerprint). The details come from Gecko
(`document.getFailedCertSecurityInfo()`, which Gecko gives error pages; GeckoView's
`onLoadError` carries no certificate), never from the page's address, and are shown only as
text. "Accept the Risk and Continue" is offered only for errors Gecko lets the user override
(`ERROR_SECURITY_BAD_CERT`); it calls Gecko's `document.addCertException()`, which remembers that
certificate for that host and port, permanently in normal windows and in memory in private ones.
Sites that require a secure connection (HSTS or key pinning, `ERROR_BAD_HSTS_CERT`, which Gecko
classes with network errors), other TLS failures (protocol, cipher, revoked certificates),
HTTPS-only refusals and Safe Browsing blocks offer no way past. The phone's Browser card has
**Clear certificate exceptions**, which forgets them all (starting the browser engine if it is
not running): GeckoView's `StorageController` has no flag for them short of clearing
everything, so the built-in extension's background script does it through a privileged
experiment API (`extension/certs/api.js`, allowed only to built-in extensions), which calls
Gecko's certificate override service as Firefox's own data clearing does. Tracking protection blocks ads, analytics, social trackers,
cryptominers and fingerprinters, third-party cookies are isolated per site (Total Cookie
Protection), and Safe Browsing's malware and phishing lists are on.

**Safe defaults today.** Every site permission request (camera, microphone, location,
notifications) is refused, except playing DRM-controlled content, which is asked on the
monitor. The app does not request Android camera, microphone or location permissions at all.

**Several videos at once.** Videos in different windows (one on each monitor, say) play
together, as on a desktop. **Play several videos at once** in the Browser card turns that off,
so that starting one pauses the others as in Firefox on Android; Gecko reads it when its engine
starts, so a change applies once Android has closed LinkDesk.

**DRM-controlled content.** Streaming services (Prime Video, Netflix and the like) need
Widevine. The first time a site asks for it, the monitor asks **Allow** or **Not now**; Gecko
remembers **Allow** for that site. GeckoView uses the phone's Widevine at its software level
(L3), so videos decode into ordinary frames that LinkDesk can send to the monitor; hardware-
protected (L1) video could not be shown there. Services limit the picture quality they send to
software Widevine, typically to SD or 720p. Widevine gives each site an identifier for the
phone, which is why it is asked first. Page dialogs
(alerts, confirmations, prompts) name the site that opened them, so a page cannot pass one off
as the browser's own. Date pickers and extensions are not supported yet.

**Downloads and uploads.** Downloads are saved through Android's MediaStore to
Downloads/LinkDesk, which needs no storage permission; only successful (2xx) responses are
saved. Files picked for an upload are copied to the app's private cache, each pick in its own
folder, and cleared when the browser starts again.

**Built-in extension.** A small extension bundled in the app
(`app/src/main/assets/linkdesk/extension`) does what GeckoView leaves to apps: opening links
in new tabs on middle-click and Ctrl+click, the right-click menu outside links and images,
page zoom (`zoom.js`), copy and paste (`clipboard.js`, which talks to the app as the
native app `linkdesk_clipboard`; Gecko accepts only letters, digits, `_` and `.` in that
name) and the hovered link's address (`hover.js`); its background script (`background.js`)
clears certificate exceptions for the phone's Browser card, its only privileged part (see
Certificate errors). Bump `version` in its `manifest.json`
whenever it changes, or Gecko keeps the old one.
The link shown is the one a click would follow: found from the innermost element under the
pointer, inside closed shadow roots too, and up through slots and shadow hosts as the click
goes, but never a link around a frame (the frame's own document reports its links); reported
again when its address or the page's `<base>` changes, and when the button goes down. A link
focused with the keyboard counts only right after a Tab or arrow key in that frame (not a
script's `focus()`), and only shows while the pointer is off the page: it never stands in for
the link under the pointer. Reports carry their time, so only the latest counts; the app
applies at most 20 a second per tab, and forgets them when another page loads, the tab
changes, the window leaves its monitor, or the pointer leaves the page (not on `pushState` or
`#anchor` changes).
Its scripts run in every page but
only react to the user's own clicks and keys (not events a page makes up); the app opens only
http and https addresses they send, and pastes only on the user's own Ctrl+V or menu choice.
Text a page copies with `navigator.clipboard.writeText` (copy buttons) is passed on only right
after the user's own click or key press.
It is installed from the app's own files, never downloaded.
Its pages folder holds the browser's own pages (new tab, bookmarks, history); only they may
read and change bookmarks and history: the app checks that a request comes from the
extension's own `pages/` (not a content script in a web page) before answering.

**Extensions.** Extensions install only when signed by Mozilla (Gecko's release-channel rule),
only from https addresses, and only after the user agrees to the permissions shown, in a dialog
of the browser's own that a page cannot press for them: Enter cancels and Add ignores clicks
for a second. They get no access to private browsing (LinkDesk has none). When the browser
starts, at most once a day, Gecko asks addons.mozilla.org for updates; one that wants more
permissions asks first. Questions still open when their window closes are answered no.

uBlock Origin (`app/src/main/assets/ublock/ublock-origin.xpi`) is the release Mozilla signed
on addons.mozilla.org, byte for byte (version and SHA-256 below); Gecko checks that signature
when installing it. LinkDesk's own install of it, and its updates, go without asking; offered
by a page, it asks like any other. To bundle a newer release: download it from
https://addons.mozilla.org/firefox/addon/ublock-origin/, replace the file, and update
`Extensions.BUNDLED_VERSION` and the line below.

Bundled: uBlock Origin 1.77.4,
SHA-256 `5ffd52b863d5a02a639423e90252f7a7f8866c5599e360970f4d1f69dfc4b74a`.

**Saved tabs.** To restore windows and tabs, each tab's address, title and Gecko's saved state
(history, scroll position and form data typed into pages) are kept in
`browser-session.json` in the app's private storage, which other apps cannot read. Closing
tabs removes them from it. Bookmarks and the last 90 days of history are kept in `places.db`,
also in private storage; the history page clears it.

**To do before a public release:**

- Confirm that Safe Browsing's providers are configured in Mozilla's GeckoView builds, so its
  lists actually update.
- Permission prompts that always name the requesting site, with deny as default.
- Show the page's real URL in the address bar at all times (no spoofing through titles or
  pushState), and block or confirm links that try to open other apps (`intent://` and
  similar).
- Extensions only from addons.mozilla.org, which requires Mozilla-signed extensions.

**Updates are the main risk.** Mozilla releases a new GeckoView every four weeks, plus
further builds of the same version for urgent fixes (161.0 shipped on 18 and 30 November
2026). Its Maven repository offers no long-term-support version, so every Firefox security
advisory needs a LinkDesk release. Because LinkDesk uses Mozilla's prebuilt GeckoView, a
fix is available to us the day Mozilla ships it; we only change the version and release.
Other GeckoView-based browsers show the alternative:

| Browser | Based on | Gecko |
|---|---|---|
| Firefox, Firefox Focus | Mozilla's own apps | Mozilla's prebuilt GeckoView |
| Fennec F-Droid | Firefox for Android without proprietary parts | rebuilt from source by F-Droid; 161 was current there while 162 was out |
| IronFox | hardened successor of Mull | rebuilt from source |
| Iceraven | volunteer fork with more extensions | releases have lagged Firefox by months |
| Tor Browser | Firefox for Android over Tor | rebuilt from source, Firefox ESR |
| Wolvic | own VR interface, like LinkDesk's own monitor interface | Mozilla's GeckoView |

Rebuilding from source means trusting the source rather than Mozilla's build servers, and
allows removing parts, but delays fixes by days to weeks, and by months for small volunteer
forks. LinkDesk chooses getting fixes on the day they ship.

### SSH client

- **Libraries:** [sshj](https://github.com/hierynomus/sshj) 0.50.0 for the SSH protocol, with
  [Bouncy Castle](https://www.bouncycastle.org/) 1.87 and asn-one 0.8.0 for cryptography;
  Termux's `terminal-emulator` 0.118.3 parses everything the server sends. All are the
  latest releases. sshj has had real vulnerabilities, such as Terrapin
  (CVE-2023-48795, fixed in 0.38.0), so it is tracked like GeckoView.
- **Keys:** the app's Ed25519 client key is generated on the device and stored in
  `noBackupFilesDir`, inside the app sandbox and excluded from backups.
- **Host keys:** trust on first use. A host's first key is remembered; a different key is
  refused until you tap **Forget saved host key**.
- **Input capture:** the accessibility service reads no screen content and never records
  which keys were typed; diagnostics only count keys. It performs gestures only for the mouse
  on a monitor that shows the phone's screen.
- **Phone screen:** captured only after Android's own question, answered on the phone each
  time, and only while a monitor shows it; frames go to that monitor (and the phone's preview)
  and are never stored. A notification and a card at the top of LinkDesk say it is shared,
  with Stop. Secure windows stay black, as Android blanks them in every capture.
- **To do:** keep the private key in Android's hardware-backed Keystore, and show the host
  key fingerprint for confirmation on first connection.

### DisplayLink and libusb

The DisplayLink Direct SDK is a closed-source Synaptics library that runs inside the app
process. Its version and libusb's are pinned and checked against SHA-256 checksums by
`scripts/fetch-displaylink-sdk.sh`, so they change only when the script is updated. Adapter
firmware is never updated by LinkDesk.

### Keeping dependencies current

Planned:

1. **Finding out:** every day, [Dependabot](.github/dependabot.yml) (sshj, Bouncy Castle and the
   other libraries) and [a workflow](.github/workflows/geckoview.yml) (GeckoView) open a pull
   request for each new version, and GitHub Actions builds and tests it. The DisplayLink SDK and libusb are pinned in `scripts/fetch-displaylink-sdk.sh` and are
   updated by hand. Still planned: [OSV-Scanner](https://google.github.io/osv-scanner/) in CI.
2. **Building:** done. Pushing a version tag builds, tests, signs and publishes a release
   ([workflow](.github/workflows/release.yml)). A GeckoView update is usually only a version change.
3. **Delivering:** an in-app update check against GitHub Releases, or
   [Obtainium](https://github.com/ImranR98/Obtainium). Every release is signed with the same
   key, which is backed up safely.
4. **Timing:** a release for every GeckoView release, and within days of a critical Firefox
   advisory. The app may warn when its GeckoView is more than one release old.

## Tests

```bash
./gradlew testDebugUnitTest          # JVM unit tests, no device needed
./scripts/native-unit-test.sh        # native tile comparison, with the build machine's compiler
./scripts/ssh-integration-test.sh    # end-to-end SSH against a throwaway sshd
```

The integration script starts its own `sshd` on `127.0.0.1:18022` with a temporary host
key and `authorized_keys`, so your `~/.ssh` is never touched.

What needs a phone, a dock and monitors is in the manual test pass, [docs/testing.md](docs/testing.md).

## Troubleshooting

The line under the preview counts frames rendered, shown and dropped. **Copy diagnostics**
copies the session state, per-stage timings (mouse queueing, drawing, each output), frames
per second, CPU time per browser frame, the CPU used by LinkDesk's processes since the previous
report, Android's thermal status, the app's thread stacks, terminal counters and its recent
warnings, for when there is no adb to read logs. Gecko's page processes run as isolated users,
so their CPU use cannot be read. **Save a screenshot of the monitor** writes exactly what is sent to the monitor
to Downloads/LinkDesk. If the monitor shows leftover text or cursor trails, turn on
**Redraw the whole screen every frame**.

**Test Fresco Logic adapter** checks an FL2000DX USB-to-VGA/HDMI adapter (USB ID 1d5c:2000).
It streams a test picture at 1280x720@60 and then 1920x1080@60 on USB 3 (640x480@60 on USB 2),
for 15 seconds each, and reports whether the phone kept up; the report can be copied and is also
in the log under the tag `Fl2000Test`. While it runs, monitors on Fresco Logic adapters are
released; they come back afterwards. The adapter's protocol is described in
[docs/fl2000-protocol.md](docs/fl2000-protocol.md).

### Fresco Logic adapters

Cheap "USB 3.0 to VGA" and "USB 3.0 to HDMI" adapters with a Fresco Logic FL2000DX chip
(USB ID 1d5c:2000) work as monitors next to DisplayLink ones: allow LinkDesk to use the adapter
(from Android's prompt, or **Allow USB access** under **Monitor**), and it appears as another
monitor row with its resolution, place, on/off switch and **Identify**. The diagnostics report
(**Copy diagnostics**) has a `fresco logic:` line with each adapter's mode, pixel clock, sync
polarity, frames sent, pacing, the refresh rate the adapter measures, how often its line
buffer under- or overflowed, and what converting frames costs.

Under **Troubleshooting › Fresco Logic**, **Sync polarity**, **Pace frames** and **Exact pixel
clocks** change how the adapters drive their monitors, for when a picture flickers or its lines
are out of step; **Check the adapter's status** turns off the once-a-second status read behind
the diagnostics, to rule it out when a monitor blanks regularly. A change restarts the
monitors on Fresco Logic adapters at once. Limits:

- **USB 3 is needed.** On a USB 2 port (or through a USB 2 hub) the adapter only fits
  640×480; LinkDesk says so under **Monitor**.
- **Bandwidth.** The adapter streams every frame all the time: about 250 MB/s at 1920×1080
  (RGB565), 166 MB/s at 1280×720 (RGB24). The phone has a single USB 3 link (about 400 MB/s in
  practice), so two 1080p Fresco Logic adapters plus DisplayLink may not all fit; lower the
  resolution of one if a monitor flickers or drops out. Streaming keeps the CPU and USB busy
  even while the picture does not change, which costs battery.
- Modes are the 60 Hz ones from the protocol notes' table (640×480 up to 1920×1080) that the
  monitor's EDID offers; without a readable EDID, all of them are offered and 1024×768 is
  chosen.
- No audio, even on HDMI adapters; VGA adapters give analogue picture quality.
- A monitor plugged into an adapter after the adapter was is not recognised by name until the
  adapter is plugged in again.

Only one app can drive a DisplayLink adapter. If LinkDesk says another app is using it, close
that app; for DisplayLink Presenter, use **Settings › Apps › DisplayLink Presenter › Force stop**
and clear its **Open by default** setting so it does not take the adapter when it is plugged in.

If characters from a physical keyboard come out twice in other apps after updating LinkDesk,
turn **LinkDesk input capture** off and on again in Accessibility settings: Android can keep
the old version's service attached after an update.

## Known limitations

- Dead keys (compose accents) are ignored; OSC 52 clipboard is not supported yet.
- The on-screen keyboard has no word suggestions, swipe or voice typing yet, and the touchpad
  scrolls vertically only.
- Only the left mouse button reports drags, matching Termux's emulator.
- A mouse's back and forward buttons navigate the browser, but Android also sends them as
  Back/Forward to the phone's foreground app: they come from a mouse rather than a keyboard,
  and Android only lets accessibility services intercept keyboard keys.
- Monitors are arranged in a single row; there is no vertical arrangement, and a monitor
  cannot mirror another one (only the phone's screen). DisplayLink builds are arm64 only.
  Fresco Logic adapters: see [Fresco Logic adapters](#fresco-logic-adapters).
- Working the phone through its mirrored screen needs Android 14 or newer for the captured
  mouse; before that the mouse reaches LinkDesk only through its touchpad screen, which is
  then what the phone shows. Its own keyboard and Android's own pointer work as usual. The
  phone's preview, when the monitor showing the phone has the keyboard, shows the phone's
  screen, preview included.
- Frames are rendered and compressed on the CPU.
- Google Play would require an accessibility-use declaration; the app is meant for
  sideloading for now.
- Extensions made for desktop Firefox may partly work: GeckoView has no sidebar, developer
  tools, bookmarks or history APIs, and its menus API is not open to apps, so extensions'
  right-click menu entries are not shown.
- The browser has no site permission settings or date pickers yet, and each
  monitor shows one window at a time. A site allowed to play DRM-controlled content cannot be
  disallowed again yet, short of clearing LinkDesk's data. Page zoom scales the page with CSS, so a few sites lay out differently than
  in Firefox. Android only lets the app read the phone's clipboard while LinkDesk is in front,
  so text copied in another app reaches the browser once LinkDesk has been opened again. The
  monitor size reported to pages applies after restarting the app. Pages' own cursor images
  (`cursor: url(...)`) show as the arrow, and the progress cursor's spinner does not turn
  (Gecko reports `wait` and `progress` alike, as an arrow with a spinner).

## License

LinkDesk is licensed under the [Apache License 2.0](LICENSE).

The APK also carries [uBlock Origin](https://github.com/gorhill/uBlock) by Raymond Hill and
contributors, unmodified, as a separate program alongside LinkDesk (an aggregate): it is
licensed under the GNU General Public License v3.0 (`LICENSE.txt` inside the `.xpi`), and its
source code for the bundled version is at https://github.com/gorhill/uBlock/tree/1.77.4. The
GPL covers uBlock Origin only, not LinkDesk's own code.

It uses Termux's `terminal-emulator` and `terminal-view` (Apache-2.0, unlike the rest of
Termux), [sshj](https://github.com/hierynomus/sshj) (Apache-2.0),
[Bouncy Castle](https://www.bouncycastle.org/) (MIT) and Mozilla
[GeckoView](https://mozilla.github.io/geckoview/) (MPL-2.0, used unmodified). The terminal
font is [JetBrains Mono](https://www.jetbrains.com/lp/mono/) with
[Nerd Fonts](https://www.nerdfonts.com/) icons (JetBrainsMono Nerd Font Mono 3.5.1, SIL OFL 1.1,
bundled unmodified in `app/src/main/assets/fonts` with its licence), so Neovim's file and Git
icons show.
`app/src/main/cpp/android_usb_shims.cpp` is adapted from the DisplayLink Direct Android
sample (MIT, Synaptics Incorporated). The optional DisplayLink Direct SDK (proprietary) and
libusb (LGPL-2.1) are downloaded separately and keep their own licenses.
