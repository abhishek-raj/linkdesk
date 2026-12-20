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

## Bookmarks and history

34. New tab (Ctrl+T): the page shows a search box, then (once you have browsed) top sites and
    recent bookmarks as tiles with site icons, links to all bookmarks and history, and the
    shortcuts. On the very first start (or after clearing the app's data) the plain home page
    shows for a moment, then the new-tab page replaces it.
35. On a web page, Ctrl+D: the star beside the address fills (blue). Again: it empties. The
    star is grey on the new-tab page. The library button's menu has the same, plus Bookmarks
    and History. With a window on each monitor showing the same page, the star in the other
    window follows.
36. Ctrl+Shift+O: the bookmarks page (in a tab; pressing it again goes to that tab). Search
    filters as you type; click opens; middle-click and Ctrl+click open a new tab. Edit: change
    the name, address (http(s) only) and folder, Enter saves, Esc cancels. Delete removes it
    at once and the status line says so. The other window's bookmarks page shows the change
    after a reload.
37. Export…: Android's "save" picker opens on the phone; the file opens in Firefox on a
    computer with the same bookmarks and folders. Import… a `bookmarks.html` exported by
    Firefox or Chrome: "Imported N of M" with their folders (nested ones as "Outer / Inner");
    importing again adds none.
38. Ctrl+H: the history page, grouped Today / Yesterday / dates, each page once a day, newest
    first. Search filters; × deletes a page; "Clear last hour" / "Clear today" / "Clear all
    history" ask first, then clear. "Show older" loads older days without repeating entries,
    also after visiting one page many times (e.g. reload it 400 times, then "Show older"
    reaches the days before). Pages visited in either window are there.
39. Visited links show in the visited colour (e.g. on a search results page, after visiting one).
    Redirects (e.g. http→https) and error pages do not appear in the history.
40. Ctrl+L, type part of a visited site's name or address: a list under the address shows
    matching bookmarks (★) and history, the site you visit most first; ↓/↑ highlight, Enter or a
    click opens it, Esc closes the list, Enter without a highlight opens what was typed. The
    same in the window on the other monitor.
41. Force stop and reopen: bookmarks and history are kept; the new-tab tiles are back.
42. Typing once each: Ctrl+L, then type `abc` with the captured keyboard, then with the phone's
    keyboard on the touchpad screen: the address shows "abc", each character once; the same in
    the find bar (Ctrl+F) and a sign-in dialog. **Copy diagnostics** shows "duplicate keys 0"
    for each window (a number above 0 means a key reached a window twice and was dropped).

## Extensions

43. First start (or after clearing the app's data), with the internet on: within a few
    seconds the phone's **Extensions** card lists uBlock Origin 1.77.4, and its button
    appears at the right of every window's address bar. No permission question is shown for it.
44. https://d3ward.github.io/toolz/adblock (or https://adblock-tester.com) scores high; the
    uBlock Origin button's badge counts what was blocked on the page, per tab.
45. With a browser window on each monitor: the button on monitor 2 opens uBlock Origin's popup
    under it on monitor 2, for the page shown there (its address and count), not monitor 1's;
    then the one on monitor 1 for monitor 1's page. The power button turns blocking off for
    that site, the gear opens the dashboard in a new tab in that window. Esc, a click beside
    the popup, or the button again closes it.
46. Phone **Extensions** card → **Get extensions**: addons.mozilla.org opens in a new tab in the
    focused window (with no browser open, the browser opens on the focused monitor first).
    https://addons.mozilla.org/firefox/addon/darkreader/ → "Add to Firefox": a dialog "Add
    Dark Reader?" with its icon and permissions (all websites, ...) in that window. Enter
    cancels it; Add is greyed for a second, then adds it. Its button appears in every window;
    its popup turns pages dark.
47. Add an extension whose button has no popup but which has an options page (many "search by
    image" or "open in ..." extensions): clicking its button runs its action on that window's
    page (no popup); the card's **Options** opens its options page in a tab in the focused window.
48. With four or more extensions with buttons: two show, then a puzzle-piece button whose menu
    lists the rest (with badges); choosing one opens its popup.
49. **Extensions** card: switch one off (its button goes, its effect stops after a reload) and
    on again (settings kept); Remove asks first, then removes it. Remove uBlock Origin, force
    stop and reopen: it is not installed again (add it from addons.mozilla.org to get it back).
50. **Check for updates** says all are up to date (or how many were updated).
51. A link to a file that is not an extension, or an unsigned .xpi: the unsigned one shows
    "Could not add … Only extensions signed by Mozilla …" once (not twice); other files
    download as before. An .xpi link over plain http is refused ("only from secure (https)
    addresses"). After removing uBlock Origin, its "Add to Firefox" on addons.mozilla.org asks
    like any other extension.
52. Start adding an extension and, while its question shows, close that window (Ctrl+Shift+W
    with another window open): nothing hangs; adding it again asks again.
53. Force stop and reopen: extensions are still there and as switched, nothing asks again.
54. The built-in extension still works: middle-click / Ctrl+click a link opens a new tab;
    Ctrl+plus zooms; right-click on the page shows the menu; Ctrl+C/V in a page.

## Needs more hardware

- Two adapters at once (e.g. the dock and a single adapter): all monitors come on; unplugging
  one adapter leaves the other's monitors working.
- An Android 10 or 11 phone: browser windows stay open when a monitor's resolution changes.
- The no-accessibility build: installs without Play Protect blocking it; keyboard, mouse and
  touchpad work from the touchpad screen.
