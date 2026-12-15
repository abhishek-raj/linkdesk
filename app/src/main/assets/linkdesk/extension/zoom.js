"use strict";

// Scripts of one extension share a global scope in each frame; this keeps its names its own.
(() => {
  // Page zoom for LinkDesk: the app keeps each site's level and tells this page; Ctrl+wheel asks the
  // app to step it (GeckoView has no zoom of its own). The whole page is scaled with CSS zoom, so
  // it lays out again at the new size, as desktop browsers' zoom does.

  let port = null;

  function connect() {
    port = browser.runtime.connectNative("linkdesk");
    port.onMessage.addListener((message) => {
      if (message && message.type === "zoom" && typeof message.factor === "number") {
        apply(message.factor);
      }
    });
    port.onDisconnect.addListener(() => {
      port = null;
    });
  }

  // Asks the app for this site's zoom and makes this page the one it zooms.
  function hello() {
    send({ type: "hello" });
  }

  function send(message) {
    if (!port) {
      connect();
    }
    try {
      port.postMessage(message);
    } catch (e) {
      connect();
      port.postMessage(message);
    }
  }

  function apply(factor) {
    const root = document.documentElement;
    if (root) {
      root.style.zoom = factor === 1 ? "" : String(factor);
    }
  }

  window.addEventListener(
    "wheel",
    (event) => {
      if (!event.isTrusted || !event.ctrlKey || event.deltaY === 0) {
        return;
      }
      event.preventDefault();
      send({ type: "zoomStep", direction: event.deltaY < 0 ? 1 : -1 });
    },
    { passive: false, capture: true },
  );

  // Back and Forward can show a page again from memory without running this script anew.
  window.addEventListener("pageshow", (event) => {
    if (event.persisted) {
      hello();
    }
  });

  hello();
})();
