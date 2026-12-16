"use strict";

// Scripts of one extension share a global scope in each frame; this keeps its names its own.
(() => {
  // Copy and paste for LinkDesk. Android lets only the app on the phone's screen read the
  // clipboard, and LinkDesk is usually behind another app while the monitor is used, so the page's
  // own paste would find it empty. Instead this tells LinkDesk what was copied or cut here, and
  // pastes the text LinkDesk sends into the focused field of whichever frame has focus.

  const port = browser.runtime.connectNative("linkdesk-clipboard");

  function selectedText() {
    const active = document.activeElement;
    if (active && (active instanceof HTMLInputElement || active instanceof HTMLTextAreaElement)) {
      try {
        const start = active.selectionStart;
        const end = active.selectionEnd;
        if (start !== null && end !== null && end > start && active.type !== "password") {
          return active.value.substring(start, end);
        }
      } catch (e) {
        // Input types without a text selection.
      }
    }
    const selection = window.getSelection();
    return selection ? selection.toString() : "";
  }

  function onCopy(event) {
    if (!event.isTrusted) {
      return;
    }
    // A page that sets its own copied data (and prevents the default) decides what is copied.
    const text = event.defaultPrevented && event.clipboardData
      ? event.clipboardData.getData("text/plain")
      : selectedText();
    if (text) {
      port.postMessage({ type: "copied", text });
    }
  }

  window.addEventListener("copy", onCopy);
  window.addEventListener("cut", onCopy);

  // Copy buttons often use navigator.clipboard.writeText, which fires no copy event. It is
  // wrapped so LinkDesk learns the text too, but only while the user has just clicked or typed
  // here, as Firefox itself requires for the write.
  try {
    const clipboard = window.wrappedJSObject.navigator.clipboard;
    const writeText = clipboard && clipboard.writeText;
    if (typeof writeText === "function") {
      exportFunction(
        function (text) {
          const active = navigator.userActivation && navigator.userActivation.isActive;
          const result = writeText.apply(this, arguments);
          if (active && typeof text === "string" && text) {
            port.postMessage({ type: "copied", text });
          }
          return result;
        },
        clipboard,
        { defineAs: "writeText" },
      );
    }
  } catch (e) {
    // Pages without the async clipboard keep only copy and cut events.
  }

  function paste(text) {
    if (!document.hasFocus()) {
      return;
    }
    const target = document.activeElement || document.body;
    // A frame inside this page has the focus (hasFocus() is true for its parents too); its own
    // script pastes there.
    if (/^(IFRAME|FRAME|OBJECT|EMBED)$/.test(target.tagName)) {
      return;
    }
    // Rich editors handle paste events themselves; plain fields get the text inserted. Gecko
    // takes the pasted text as data and dataType, not as a DataTransfer.
    const event = new ClipboardEvent("paste", {
      dataType: "text/plain",
      data: text,
      bubbles: true,
      cancelable: true,
      composed: true,
    });
    if (!target.dispatchEvent(event)) {
      return;
    }
    document.execCommand("insertText", false, text);
  }

  port.onMessage.addListener((message) => {
    if (message && message.type === "paste" && typeof message.text === "string") {
      paste(message.text);
    }
  });
})();
