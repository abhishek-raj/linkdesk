"use strict";

// Scripts of one extension share a global scope in each frame; this keeps its names its own.
(() => {
  // The address of the link under the pointer, or focused with Tab or the arrow keys, for
  // LinkDesk to show at the bottom of the page as desktop browsers do, so a fake link stands
  // out. It must show the link a click would follow, so:
  // - the link is found from the innermost element under the pointer, inside closed shadow
  //   roots too, going up the way the click's event does (through slots and shadow hosts);
  // - only the user's own events count, and focus only right after a Tab or arrow key here;
  // - a link whose address (or the page's <base>) changes is reported again, and again when
  //   the button goes down.
  // Pointer and focus are reported separately; the app shows the pointer's while the pointer
  // is on the page. Each report carries the time, so the app keeps the latest.

  const XLINK = "http://www.w3.org/1999/xlink";
  const KEY_TO_FOCUS_MS = 500;
  const NAVIGATION_KEYS = new Set(["Tab", "ArrowUp", "ArrowDown", "ArrowLeft", "ArrowRight"]);

  let pointerLink = null;
  let focusLink = null;
  // What was last sent for each; undefined sends the next report whatever it is.
  let sentPointer;
  let sentFocus;
  let lastNavigationKey = -Infinity;

  function isLink(node) {
    if ((node instanceof HTMLAnchorElement || node instanceof HTMLAreaElement) && node.hasAttribute("href")) {
      return true;
    }
    return node instanceof SVGAElement && !!(node.getAttribute("href") || node.getAttributeNS(XLINK, "href"));
  }

  function urlOf(link) {
    if (!link) {
      return null;
    }
    if (link instanceof SVGAElement) {
      try {
        return new URL(link.getAttribute("href") || link.getAttributeNS(XLINK, "href"), link.baseURI).href;
      } catch (e) {
        return null;
      }
    }
    return link.href;
  }

  // The innermost element at (x, y), from the event's target, which is retargeted to the
  // outermost shadow host: into every shadow root, open or closed.
  function innermostAt(target, x, y) {
    let element = target instanceof Element ? target : (target && target.parentElement) || null;
    for (let depth = 0; element && depth < 64; depth++) {
      const root = element.openOrClosedShadowRoot;
      if (!root) {
        break;
      }
      const inner = root.elementFromPoint(x, y);
      if (!inner || inner === element) {
        break;
      }
      element = inner;
    }
    return element;
  }

  // The innermost focused element, inside shadow roots too.
  function innermostFocused() {
    let element = document.activeElement;
    for (let depth = 0; element && depth < 64; depth++) {
      const root = element.openOrClosedShadowRoot;
      if (!root || !root.activeElement) {
        break;
      }
      element = root.activeElement;
    }
    return element;
  }

  // The next node up the way an event goes: the slot a node is shown in (closed shadow roots
  // included), a shadow root's host, else the parent.
  function eventParent(node) {
    const parent = node.parentNode;
    if (parent instanceof Element) {
      const root = parent.openOrClosedShadowRoot;
      if (root) {
        for (const slot of root.querySelectorAll("slot")) {
          if (slot.assignedNodes().includes(node)) {
            return slot;
          }
        }
      }
    }
    if (parent instanceof ShadowRoot) {
      return parent.host;
    }
    return parent;
  }

  // A frame shows another document, whose own script reports its links: a link around the
  // frame element is not what a click inside the frame follows.
  function isFrame(element) {
    return element instanceof HTMLIFrameElement || element instanceof HTMLFrameElement ||
      element instanceof HTMLObjectElement || element instanceof HTMLEmbedElement;
  }

  function linkFrom(node) {
    for (let depth = 0; node && depth < 1000; depth++) {
      if (isLink(node)) {
        return node;
      }
      node = eventParent(node);
    }
    return null;
  }

  function send(source, url) {
    browser.runtime.sendNativeMessage("linkdesk", { type: "hoverLink", source, url, time: Date.now() }).catch(() => {});
  }

  function report() {
    const pointerUrl = urlOf(pointerLink);
    if (pointerUrl !== sentPointer) {
      sentPointer = pointerUrl;
      send("pointer", pointerUrl);
    }
    const focusUrl = urlOf(focusLink);
    if (focusUrl !== sentFocus) {
      sentFocus = focusUrl;
      send("focus", focusUrl);
    }
    watch();
  }

  // A page changing the link's address, or the page's <base>, after it was reported.
  const observer = new MutationObserver(() => report());

  function watch() {
    observer.disconnect();
    for (const link of [pointerLink, focusLink]) {
      if (link) {
        observer.observe(link, { attributes: true, attributeFilter: ["href"] });
      }
    }
    if ((pointerLink || focusLink) && document.head) {
      observer.observe(document.head, { childList: true, subtree: true, attributes: true, attributeFilter: ["href"] });
    }
  }

  function fromPointer(event) {
    if (!event.isTrusted || event.pointerType === "touch") {
      return false;
    }
    const element = innermostAt(event.target, event.clientX, event.clientY);
    pointerLink = isFrame(element) ? null : linkFrom(element);
    return true;
  }

  window.addEventListener("pointerover", (event) => {
    if (fromPointer(event)) {
      report();
    }
  }, true);

  // Just before a click: the link it will follow, sent again even if unchanged, so the frame
  // that gets the click has the newest report, whatever another frame sent since.
  window.addEventListener("pointerdown", (event) => {
    if (fromPointer(event)) {
      sentPointer = undefined;
      sentFocus = undefined;
      report();
    }
  }, true);

  window.addEventListener("pointerout", (event) => {
    // Out of this page or frame altogether; within it, the next pointerover tells.
    if (!event.isTrusted || event.relatedTarget) {
      return;
    }
    pointerLink = null;
    report();
  }, true);

  window.addEventListener("keydown", (event) => {
    if (event.isTrusted && NAVIGATION_KEYS.has(event.key)) {
      lastNavigationKey = performance.now();
    }
  }, true);

  window.addEventListener("focusin", (event) => {
    if (!event.isTrusted) {
      return;
    }
    // A script focusing a link (element.focus()) is not the user moving to it.
    const byKey = performance.now() - lastNavigationKey <= KEY_TO_FOCUS_MS;
    const element = byKey ? innermostFocused() : null;
    focusLink = element && !isFrame(element) ? linkFrom(element) : null;
    report();
  }, true);

  window.addEventListener("focusout", (event) => {
    if (!event.isTrusted) {
      return;
    }
    focusLink = null;
    report();
  }, true);

  // The app forgets this tab's links while it is hidden (another tab or window): report afresh.
  document.addEventListener("visibilitychange", () => {
    sentPointer = undefined;
    sentFocus = undefined;
    if (document.visibilityState === "hidden") {
      pointerLink = null;
      focusLink = null;
      watch();
    }
  });

  window.addEventListener("pagehide", () => {
    pointerLink = null;
    focusLink = null;
    report();
  });
})();
