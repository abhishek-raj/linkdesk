# Manual test pass

A full check on a phone with a DisplayLink dock and two monitors. Each step says what should
happen; note the step number of anything that does not.

## Before you start

1. In Accessibility settings, turn **LinkDesk input capture** off and on again (needed after
   installing an update).
2. Open LinkDesk, connect the terminal, and switch on **Send external keyboard and mouse to
   LinkDesk**.

## Monitors

3. Tap **Identify monitors**: each monitor shows its number and name for 3 seconds, then its
   content comes back.
4. Under **Shows**, put Terminal 1 on one monitor and Browser window 1 on the other: each shows
   what was picked, at full size.
5. Use **← / →** so the order matches the desk: the mouse crosses at the edge where the
   monitors meet.
6. Change one monitor's **Resolution** (e.g. 1280 × 720): only that monitor changes, and its
   content fits.
7. Switch one monitor **off**: it goes to standby, the mouse skips it, and its row says it is
   off. Switch it on: it comes back with its content.

## Keyboard and mouse

8. Move the mouse across the edge: the cursor appears on the other monitor and leaves the first.
9. Click on a monitor: typing goes there, and the phone's preview shows it.
10. **Ctrl+Alt+Shift+← / →**: the keyboard and preview move between monitors.
11. **Ctrl+Alt+Shift+PgUp / PgDn**: what the focused monitor shows moves to the other one; the
    monitor it left shows its number.
12. **Ctrl+Alt+T**: a new terminal opens on the focused monitor. Type `exit` in it: it closes,
    and that monitor shows terminal 1 or its number.
13. Drag (select text, or a scrollbar) towards the other monitor: the cursor stays at the edge
    until the button is let go.
14. In the browser, **Ctrl+N** opens a window on the same monitor; **Ctrl+Alt+← / →** switch
    between windows not on the other monitor.

## Remembering

15. Unplug one monitor's cable: the other keeps its content. Plug it back: it shows what it
    showed before.
16. Unplug the dock from the phone: the phone's preview takes over. Plug it back: both monitors
    get their order and content back.
17. Swap the two cables between the dock's outputs: each monitor keeps its own resolution and
    on/off.
18. **Quit**, then open LinkDesk again: the monitors show what they showed before.

## Terminal

19. Open Neovim: file and Git icons show.
20. Scroll back with the mouse wheel and run `clear` (or open `less` or `vim`): no crash.
21. Optional: **Font › Choose a font file…** with the Termux font copied to Downloads
    (`cp ~/.termux/font.ttf ~/storage/downloads/`): the terminal switches to it.

## Browser

22. Cursor shapes, with the point that clicks where it should be: a hand over links (its
    fingertip clicks), a text beam over text and in text fields (its centre), the arrow over the
    tab strip and toolbar even right after leaving a link, and over plain page background.
    https://developer.mozilla.org/en-US/docs/Web/CSS/cursor has a table to hover over every
    value: resize arrows, move, grab/grabbing, crosshair, help, not-allowed, progress/wait,
    copy, alias, context-menu, cell, zoom-in/out, vertical-text; `none` hides the pointer; a
    `url(...)` image shows the arrow. A cursor that changes under a still pointer changes
    without moving. Switch tabs with Ctrl+Tab while over a link: each tab shows its own shape.
    With a browser window on each monitor, move from a link on one to the other: each monitor
    draws its own window's shape; over a terminal the pointer is the arrow. No cursor trails.
23. Open `data:text/html,<body onload="setInterval(()=>document.body.textContent=[innerWidth,screen.width],300)">`
    and a site with a `width=device-width` meta viewport: innerWidth follows the window's width
    (no 980-pixel layout on a narrow monitor such as 800 × 600); pages fit without sideways
    scrolling.
24. Right-click a page, a link, an image and selected text: each gives a normal-width menu.
25. Copy with a site's copy button (e.g. a GitHub code block), then **Ctrl+V** into a field: the
    text is pasted; it is also on the phone's clipboard. Text copied on the phone pastes into
    a page with Ctrl+V. Logcat shows no `connectNative` type error.
26. Paste into a code editor (github.dev) or Google Docs: the text appears.
27. **Ctrl+wheel** to zoom, go to another page and back: the zoom is kept.
28. Download a file: it is listed on the phone and opens from there. Upload a file on a site:
    the phone's file picker opens.
29. Optional: "Sign in with Google" on a site: the popup closes by itself when done.
30. Crashed tab: open a page, then a second tab with `about:crashcontent` (Gecko's test page
    that crashes its page process). The tab reopens by itself once; if it crashes again within
    30 seconds it stays ⚠ with a blank page. Reload (toolbar, F5 or Ctrl+R) then reopens it, as
    selecting another tab and back does; so do typing an address, Alt+Home, or closing another
    tab beside it. Back goes to the earlier page. A window on no monitor whose tab crashed
    reopens it when put on a monitor; tabs Android ended in the background (many heavy tabs)
    show ⚠ and reopen when selected.
31. Ctrl+T, type an address and press Enter, then force stop LinkDesk within a second and
    reopen it: the new tab comes back with that address, not blank.

## Touchpad screen

32. **Open touchpad and keyboard**. Swipe in from the phone's left or right edge
    across the touchpad (the back gesture), short and quick like a tap: no click on the monitor.
    Tap, then tap again and hold to drag; while dragging, do the back gesture: the drag is let
    go, with no extra click. Normal taps, two-finger taps and drags still work.
33. Hold **Left** or a key such as an arrow and do the back gesture: the button or key is
    released (nothing stays held).

## Link addresses

34. Point at a link: its address shows at the bottom left of that window's page at once, in a
    dark bubble; it goes a moment after the pointer leaves the link, without flickering between
    links. The site's own name is bold and bright, the rest of the host bright, the scheme and
    path dim. With the pointer on the toolbar, Tab through links: the focused one shows.
35. On a test page (paste into the address bar):
    `data:text/html,<a href="https://login.example.com.evil.net/signin">1</a> <a href="https://paypal.com@evil.net/">2</a> <a href="https://аррӏе.com/">3</a> <a href="mailto:a@b.c">4</a> <a href="javascript:void(0)">5</a> <a href="https://example.com/a/very/long/path/that/goes/on/and/on/and/on/and/on/to/the/page.html">6</a> <iframe srcdoc="<a href='https://frame.example.org/'>in a frame</a>"></iframe>`
    1: **evil.net** bold; 2: `paypal.com@` dim, **evil.net** bold; 3: **xn--80ak6aa92e.com**;
    4, 5: shown as they are; 6: shortened in the middle of the path, `example.com` and
    `page.html` kept; the link in the frame shows too. The bubble is at most about 60% of the
    page's width.
36. Move the pointer to the bottom left, under the bubble: it moves to the bottom right, and
    back once the pointer leaves that corner.
37. Point at a link, then: move onto the toolbar, move onto the other monitor (a browser
    window there shows its own bubble only for its own links; a terminal none), switch tabs
    (Ctrl+Tab), switch windows (Ctrl+Alt+→), move the window to the other monitor
    (Ctrl+Alt+Shift+PgDn), follow the link: the bubble goes each time and does not come back
    by itself.
38. Phone Browser card → "Show link addresses" off: no bubble in any window; on again: back.
39. Closed shadow roots: on
    `data:text/html,<a href="https://bank.example/"><x-host id=h style="display:inline-block">one</x-host></a> <x-host id=s style="display:inline-block"><span>two (slotted)</span></x-host><script>h.attachShadow({mode:"closed"}).innerHTML='<a href="https://evil.example/one">one, inside a closed shadow root</a>';s.attachShadow({mode:"closed"}).innerHTML='<a href="https://evil.example/two"><slot></slot></a>'</script>`
    "one" shows **evil.example**/one (not bank.example), "two" shows **evil.example**/two:
    the links a click follows.
40. Focus from a script: on
    `data:text/html,<a href="https://evil.example/">point here and wait</a><br><iframe srcdoc="<a id=b href='https://bank.example/'>bank</a><script>setInterval(()=>b.focus({focusVisible:true}),300)</script>"></iframe>`
    with the pointer on the first link the bubble shows **evil.example** throughout, never
    bank.example; with the pointer on the toolbar, nothing. On another page, with the pointer
    on the toolbar, Tab through the links: each focused link shows.
41. Same-document address changes: on
    `data:text/html,<a href="https://example.com/">keep the pointer here</a><script>setInterval(()=>location.hash=Date.now(),500)</script>`
    the address bar changes every half second and the bubble stays. Likewise on a single-page
    site (e.g. GitHub) after a click that changes the address without loading a page.
42. Addresses changed after pointing: on
    `data:text/html,<base href="https://bank.example/"><a id=a href="https://bank.example/a" onpointerenter="setTimeout(()=>a.href='https://evil.example/a',1000)">1: point here and wait</a> <a href="r">2: relative</a> <a id=d href="https://bank.example/d" onpointerdown="d.href='https://evil.example/d'">3: press here</a><script>setTimeout(()=>document.querySelector('base').href='https://evil.example/',10000)</script>`
    1 shows bank.example/a, then **evil.example**/a a second later without moving; 2, pointed
    at and held until ten seconds after loading, changes to **evil.example**/r; 3 changes to
    **evil.example**/d as the button goes down.
43. A link around a frame: on
    `data:text/html,<a id=o href="https://good.example/"><iframe style="height:60px" srcdoc="<a href='https://evil.example/' target=_top>link inside the frame</a>"></iframe></a><script>setInterval(()=>o.href='https://good.example/'+Date.now(),700)</script>`
    pointing at the link inside the frame shows **evil.example**, and keeps showing it while the
    outer link's address changes every 0.7 s, also as the button goes down (pressing follows
    evil.example); on the frame but off its link, nothing. Tab into the frame's link with the
    pointer on the toolbar: evil.example, never good.example.

## Pointer size

44. On the phone, the card with the keyboard and mouse settings → Pointer size Small / Normal /
    Large / Extra large: the pointer changes size at once on every monitor, on a browser window
    (arrow, hand over links, text beam over text, resize arrows) and on a terminal, without
    moving it; the click still lands at its tip or centre. No piece of the old pointer stays
    behind, on either kind of monitor, also when changing it while the pointer is still.
45. At Extra large, move to each edge and corner of a monitor: every shape stays where it is
    (never mirrored or moved) and is cut off at the edge; a browser scrollbar at the right edge
    can still be dragged. Move across to the other monitor: the pointer there is the same size.
    Force stop and reopen: the size is kept.

## Bookmarks and history

46. New tab (Ctrl+T): the page shows a search box, then (once you have browsed) top sites and
    recent bookmarks as tiles with site icons, links to all bookmarks and history, and the
    shortcuts. On the very first start (or after clearing the app's data) the plain home page
    shows for a moment, then the new-tab page replaces it.
47. On a web page, Ctrl+D: the star beside the address fills (blue). Again: it empties. The
    star is grey on the new-tab page. The library button's menu has the same, plus Bookmarks
    and History. With a window on each monitor showing the same page, the star in the other
    window follows.
48. Ctrl+Shift+O: the bookmarks page (in a tab; pressing it again goes to that tab). Search
    filters as you type; click opens; middle-click and Ctrl+click open a new tab. Edit: change
    the name, address (http(s) only) and folder, Enter saves, Esc cancels. Delete removes it
    at once and the status line says so. The other window's bookmarks page shows the change
    after a reload.
49. Export…: Android's "save" picker opens on the phone; the file opens in Firefox on a
    computer with the same bookmarks and folders. Import… a `bookmarks.html` exported by
    Firefox or Chrome: "Imported N of M" with their folders (nested ones as "Outer / Inner");
    importing again adds none.
50. Ctrl+H: the history page, grouped Today / Yesterday / dates, each page once a day, newest
    first. Search filters; × deletes a page; "Clear last hour" / "Clear today" / "Clear all
    history" ask first, then clear. "Show older" loads older days without repeating entries,
    also after visiting one page many times (e.g. reload it 400 times, then "Show older"
    reaches the days before). Pages visited in either window are there.
51. Visited links show in the visited colour (e.g. on a search results page, after visiting one).
    Redirects (e.g. http→https) and error pages do not appear in the history.
52. Ctrl+L, type part of a visited site's name or address: a list under the address shows
    matching bookmarks (★) and history, the site you visit most first; ↓/↑ highlight, Enter or a
    click opens it, Esc closes the list, Enter without a highlight opens what was typed. The
    same in the window on the other monitor.
53. Force stop and reopen: bookmarks and history are kept; the new-tab tiles are back.
54. Typing once each: Ctrl+L, then type `abc` with the captured keyboard, then with the phone's
    keyboard on the touchpad screen: the address shows "abc", each character once; the same in
    the find bar (Ctrl+F) and a sign-in dialog. **Copy diagnostics** shows "duplicate keys 0"
    for each window (a number above 0 means a key reached a window twice and was dropped).

## Extensions

55. First start (or after clearing the app's data), with the internet on: within a few
    seconds the phone's **Extensions** card lists uBlock Origin 1.77.4, and its button
    appears at the right of every window's address bar. No permission question is shown for it.
56. https://d3ward.github.io/toolz/adblock (or https://adblock-tester.com) scores high; the
    uBlock Origin button's badge counts what was blocked on the page, per tab.
57. With a browser window on each monitor: the button on monitor 2 opens uBlock Origin's popup
    under it on monitor 2, for the page shown there (its address and count), not monitor 1's;
    then the one on monitor 1 for monitor 1's page. The power button turns blocking off for
    that site, the gear opens the dashboard in a new tab in that window. Esc, a click beside
    the popup, or the button again closes it.
58. Phone **Extensions** card → **Get extensions**: addons.mozilla.org opens in a new tab in the
    focused window (with no browser open, the browser opens on the focused monitor first).
    https://addons.mozilla.org/firefox/addon/darkreader/ → "Add to Firefox": a dialog "Add
    Dark Reader?" with its icon and permissions (all websites, ...) in that window. Enter
    cancels it; Add is greyed for a second, then adds it. Its button appears in every window;
    its popup turns pages dark.
59. Add an extension whose button has no popup but which has an options page (many "search by
    image" or "open in ..." extensions): clicking its button runs its action on that window's
    page (no popup); the card's **Options** opens its options page in a tab in the focused window.
60. With four or more extensions with buttons: two show, then a puzzle-piece button whose menu
    lists the rest (with badges); choosing one opens its popup.
61. **Extensions** card: switch one off (its button goes, its effect stops after a reload) and
    on again (settings kept); Remove asks first, then removes it. Remove uBlock Origin, force
    stop and reopen: it is not installed again (add it from addons.mozilla.org to get it back).
62. **Check for updates** says all are up to date (or how many were updated).
63. A link to a file that is not an extension, or an unsigned .xpi: the unsigned one shows
    "Could not add … Only extensions signed by Mozilla …" once (not twice); other files
    download as before. An .xpi link over plain http is refused ("only from secure (https)
    addresses"). After removing uBlock Origin, its "Add to Firefox" on addons.mozilla.org asks
    like any other extension.
64. Start adding an extension and, while its question shows, close that window (Ctrl+Shift+W
    with another window open): nothing hangs; adding it again asks again.
65. Force stop and reopen: extensions are still there and as switched, nothing asks again.
66. The built-in extension still works: middle-click / Ctrl+click a link opens a new tab;
    Ctrl+plus zooms; right-click on the page shows the menu; Ctrl+C/V in a page.

## Certificate errors

67. https://self-signed.badssl.com: "Warning: Potential Security Risk Ahead" naming
    self-signed.badssl.com, with "Go back" (highlighted) and "Advanced…". Advanced… shows "The
    certificate isn't trusted because it is self-signed.", Issued to / Issued by
    "*.badssl.com · BadSSL", the validity dates, "Valid for *.badssl.com, badssl.com", a
    SHA-256 fingerprint, "Error code: MOZILLA_PKIX_ERROR_SELF_SIGNED_CERT" and "Accept the Risk
    and Continue". Tab and Enter reach every button. "Go back" returns to the previous page (or
    a blank page in a fresh tab).
68. Accept the Risk and Continue: the badssl page loads. Force stop and reopen, then open the
    address again: it loads without the warning (the exception is kept). The same on the window
    on the other monitor.
69. https://expired.badssl.com: the reason is "The certificate expired on <date in 2015>." plus
    the hint about the phone's clock; error code SEC_ERROR_EXPIRED_CERTIFICATE. Accepting loads
    it.
70. https://wrong.host.badssl.com: "The certificate isn't valid for wrong.host.badssl.com. It is
    only valid for: *.badssl.com, badssl.com."; error code SSL_ERROR_BAD_CERT_DOMAIN. Also
    https://untrusted-root.badssl.com: "… its issuer is unknown …", SEC_ERROR_UNKNOWN_ISSUER.
71. HSTS: https://subdomain.preloaded-hsts.badssl.com (its domain is on the HSTS preload list and
    the certificate does not cover it): "Did Not Connect: Potential Security Issue", "… requires
    a secure connection … You can't add an exception …", no "Try again"; Advanced… shows the
    details but no Accept button. (Should Gecko ever refuse an accepted exception, the page says
    "This site requires a secure connection and can't be bypassed.")
72. Other TLS failures keep the plain "Secure connection failed" page with no way past, e.g.
    https://rc4.badssl.com or https://tls-v1-0.badssl.com:1010 (old protocol or cipher); with
    https://revoked.badssl.com, when Gecko reports the revocation, Advanced… says "The
    certificate has been revoked …" (SEC_ERROR_REVOKED_CERTIFICATE) and offers no Accept. Safe
    Browsing (https://testsafebrowsing.appspot.com/s/malware.html) keeps "Dangerous site blocked".
73. Private window (Ctrl+Shift+P): accept the risk on https://self-signed.badssl.com/ after first
    clearing exceptions (step 74) so it isn't already accepted: it loads. It still warns in a
    normal window. Close all private windows, open a new one: it warns again.
74. Phone → Browser card → **Clear certificate exceptions**: it says "Clearing…", then
    "Certificate exceptions cleared." Reloading https://self-signed.badssl.com and
    https://expired.badssl.com shows the warning again. With the browser closed (Quit, reopen
    LinkDesk, nothing on a monitor) it starts the browser engine and still clears them;
    "could not be cleared" only if the engine does not answer within 20 seconds.

## Private windows

74. Ctrl+Shift+P in a browser window on monitor 2, the mask button right of the tab strip's +
    (its tooltip says "New private window (Ctrl+Shift+P)"), and the library button's menu → New
    private window: each opens a new window on that same monitor with a purple tab strip and
    toolbar and a mask at the left of the tabs. Right-click the + (a mouse's right button, or
    Right on the touchpad): a menu with New tab, New window, New private window; ↓/↑ and Enter
    choose, Esc closes; the right-click itself opens no tab. Its new-tab page says LinkDesk
    won't save history, cookies or form data, and shows no top sites. Ctrl+T opens another
    private tab; a middle-click, Ctrl+click, a page's new window and "Open link in new window"
    stay private (no "private" entry in its link menu). Ctrl+N from it opens a normal window.
    A link's menu in a normal window has "Open link in new private window".
75. Two monitors: a private window on monitor 1 and a normal one on monitor 2 (Ctrl+Alt+Shift+
    PgDn moves windows): each keeps its own colours; the phone's monitor rows say "Private
    window N" and the Browser card "Private window N". Give monitor 1 the keyboard: the phone's
    preview shows "A private window is on this monitor…" instead of the picture; monitor 2: the
    preview is back. Unplug all monitors with the private window focused: the phone's preview
    shows it (it is the only screen).
76. Nothing saved: in the private window visit two sites, zoom one (Ctrl+plus), close a tab.
    Ctrl+H in a normal window: neither visit is in the history; typing the site in a normal
    window's address bar suggests nothing new; the zoom is not applied there. Ctrl+Shift+T in
    the private window reopens the closed tab; after the window is closed it is gone.
77. Cookies and storage: sign in to a site in the private window; a normal window is not signed
    in. Close every private window (Ctrl+Shift+W), open a new one: not signed in any more. With
    two private windows on two monitors, closing one keeps the other signed in.
78. Force stop and reopen: only the normal windows come back; a monitor that showed a private
    window shows its number (nothing), the others what they showed. With windows normal 1,
    private 2, normal 3 on three monitors (or two, moving them), unplug and replug the monitor
    that showed normal 3: it shows normal 3 again, never the private window.
79. Ctrl+D in a private window bookmarks the page (it stays bookmarked). A download saves the
    file, and nothing about it appears in the history. Its file name shows in the private
    window's download bar but not in a normal window's on the other monitor, nor in the
    phone's Downloads card; after the last private window closes it is gone from the lists
    (the file is still in Downloads/LinkDesk). Copy diagnostics with the private window shown:
    its page reads `page=<private> …` with no address or title, and a failed "Save link" from
    it leaves no address in the report's log. Right-click → Save image on a site where
    you are signed in only in a normal window: from the private window it is saved as a
    signed-out visitor gets it, and the normal window stays signed in.
80. Close every normal window, then the private one: a normal window with a new tab takes its
    place on that monitor.
81. Extensions: uBlock Origin's button shows in the private window and blocks ads there; Dark
    Reader's does not, until the phone's Extensions card → Dark Reader → "Allow in private
    windows" is on (its button then appears there at once; off: it goes). Its Options open in a
    normal window. Add an extension that opens a welcome page from a private window: the
    welcome page opens in a normal window, put on that monitor if it was on none.
82. A DRM site (e.g. a streaming service) in a private window asks each time it is opened in a
    new private tab, even after allowing it.
83. Phone screen on another monitor while a private window is shown: mirroring works as before.

## Phone screen

84. Monitor 2's row → **Phone screen**: monitor 2 says "Allow sharing the phone's screen" and
    Android's screen-sharing question shows on the phone, for the entire screen (Android 14+:
    no single-app choice). Decline: monitor 2 shows its number with a note that it was
    declined; the phone's row says Nothing. Choose Phone screen again: it asks again.
85. Allow: within a second monitor 2 shows the phone's screen, centred between black bars, as
    large as fits (never enlarged), sharp. LinkDesk shows a card "The phone's screen is shown on
    monitor 2" with Stop, a notification says so with Stop, and Android shows its own
    screen-sharing indicator. Use the phone by hand: the monitor follows smoothly; a still
    screen costs little (Copy diagnostics: "phone mirror" frames/s near 0 when nothing moves,
    on Android versions that only send changed frames).
86. Turn the phone to landscape and back (auto-rotate on, in an app that turns): the picture
    turns and refills the monitor each time, without stretching.
87. Captured mouse (Android 14+, capture on), pointer on monitor 2: LinkDesk's pointer moves
    over the picture and its bars. A click on an app icon opens it; press, move and release
    scrolls a list or swipes between home pages; press and hold still on an icon for a
    second: its long-press menu shows while held, and moving then drags the icon; the wheel
    scrolls a list (one notch a short step, either way); right-click goes Back, middle-click
    goes Home. A click on a black bar does nothing. A quick drag and release flings a list.
88. While monitor 2 has the keyboard (Ctrl+Alt+Shift+← or →, or click on it): typing on the
    captured keyboard types into the phone's focused text field directly (the phone's own
    keyboard behaviour), Ctrl+Alt+Shift+← still moves the keyboard to monitor 1, and Ctrl+Alt+Esc
    still releases capture. The card on the phone says LinkDesk cannot type into the phone.
89. Move the pointer back to monitor 1 mid-drag: the finger lifts (the drag ends where it was).
    Ctrl+Alt+Shift+PgUp moves the phone's screen to monitor 1 (monitor 2 shows its number,
    without a note); Ctrl+Alt+P on monitor 2 brings it back there (asking again only if it
    had ended).
90. Open a banking app or a protected video: it shows black on the monitor, as expected.
91. Stop it each way, one at a time, choosing Phone screen again between them: Stop on the
    phone's card; Stop in the notification; Android's own stop (status bar chip or quick
    settings); choosing a terminal for monitor 2; unplugging monitor 2. Each time the
    capture ends at once (notification and indicator go), and monitor 2 shows its number with
    "Sharing the phone's screen stopped" (or, after choosing a terminal, the terminal).
92. Force stop with the phone's screen on monitor 2, reopen LinkDesk, and reconnect the dock:
    monitor 2 asks again for permission (it does not share by itself). With LinkDesk in the
    background and the capture service off, if the question cannot be shown, monitor 2 shows
    "could not ask" after about ten seconds.
93. No feedback loop: with the phone's screen on monitor 2, open **Open touchpad and keyboard**
    on the phone and use its touchpad to put LinkDesk's pointer on monitor 2. Monitor 2 shows
    a red strip at the bottom: "LinkDesk is on the phone screen, so clicks on the mirror are
    not passed to it…", and the card on LinkDesk's main screen says the same. Tap the touchpad
    (click on the mirror), double-tap and drag: exactly one click's worth happens on LinkDesk's
    own screens (none on the phone), nothing repeats by itself, and Copy diagnostics shows the
    gesture count not rising. Right button still goes Back (closing the touchpad). Switch the
    phone to another app (Home on the phone, or a captured mouse's middle button): the strip
    goes, and clicks on the mirror tap the phone again. Start a long press on the mirror with a
    captured mouse, then open LinkDesk on the phone by hand: the finger lifts at once.
94. Turn LinkDesk input capture off in Accessibility settings while the phone's screen shows:
    the card says to turn it on to work the phone with the mouse; the picture keeps going.

## Needs more hardware

- Two adapters at once (e.g. the dock and a single adapter): all monitors come on; unplugging
  one adapter leaves the other's monitors working.
- An Android 10 or 11 phone: browser windows stay open when a monitor's resolution changes.
- The no-accessibility build: installs without Play Protect blocking it; keyboard, mouse and
  touchpad work from the touchpad screen.
- The no-accessibility build, phone screen: Phone screen asks and shows the phone as in steps
  84-86 and 91. LinkDesk injects nothing and draws no pointer on that monitor; the card says
  "Your mouse controls the phone directly". With a mouse connected to the phone (and the
  touchpad screen closed), Android's own pointer works the phone. **Check and note here
  whether Android's own pointer shows in the picture on the monitor** (it is drawn by Android
  as a separate layer, which some versions leave out of screen captures); if it does not, the
  monitor shows no pointer at all in this build and the mouse is used by watching the phone.
- An Android 10-13 phone, phone screen: rotation is followed (through display changes);
  without mouse capture the phone is worked through Android's own pointer, not LinkDesk's.
