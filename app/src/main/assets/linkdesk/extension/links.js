"use strict";

// Scripts of one extension share a global scope in each frame; this keeps its names its own.
(() => {
  // Opening links with modifier clicks, as in desktop Firefox: a middle-click or Ctrl+click opens a
  // new tab behind the current one, Ctrl+Shift or Shift+click one in front. GeckoView leaves these
  // to the app, so LinkDesk opens the tab when asked here; it also ignores modified link clicks, so
  // Alt+click is followed here as a plain click. Links the page handles itself are left alone, and
  // only the user's own clicks count: events a page makes up are ignored.

  function findLink(event) {
    for (const node of event.composedPath()) {
      if ((node instanceof HTMLAnchorElement || node instanceof HTMLAreaElement) && node.href) {
        return { element: node, url: node.href };
      }
      if (node instanceof SVGAElement && node.href && node.href.animVal) {
        return { element: node, url: new URL(node.href.animVal, node.baseURI).href };
      }
    }
    return null;
  }

  function onClick(event) {
    if (!event.isTrusted || event.defaultPrevented) {
      return;
    }
    const leftClick = event.type === "click" && event.button === 0;
    const middle = event.type === "auxclick" && event.button === 1;
    const withCtrl = leftClick && (event.ctrlKey || event.metaKey);
    const withShift = leftClick && event.shiftKey && !withCtrl;
    const withAlt = leftClick && event.altKey && !withCtrl && !event.shiftKey;
    if (!middle && !withCtrl && !withShift && !withAlt) {
      return;
    }
    const link = findLink(event);
    if (!link || !/^https?:/i.test(link.url)) {
      return;
    }
    event.preventDefault();
    if (withAlt) {
      // A plain click on the link, which Gecko follows (with the link's own target).
      if (link.element instanceof HTMLElement) {
        link.element.click();
      }
      return;
    }
    browser.runtime.sendNativeMessage("linkdesk", {
      type: "openInNewTab",
      url: link.url,
      foreground: withShift || event.shiftKey,
    });
  }

  // Listening on the window, after the page's own handlers on the link have had their turn.
  window.addEventListener("click", onClick);
  window.addEventListener("auxclick", onClick);

  // GeckoView reports right-clicks only on links, images and media, and only without a text
  // selection; LinkDesk shows a menu for the rest (page, text, selections) when asked here.
  function selectedText(target) {
    if (target instanceof HTMLInputElement || target instanceof HTMLTextAreaElement) {
      try {
        if (target.type !== "password" && target.selectionEnd > target.selectionStart) {
          return target.value.substring(target.selectionStart, target.selectionEnd);
        }
      } catch (e) {
        // Input types without a text selection.
      }
    }
    const selection = window.getSelection();
    return selection ? selection.toString() : "";
  }

  function isEditable(target) {
    if (target instanceof HTMLTextAreaElement) {
      return !target.readOnly && !target.disabled;
    }
    if (target instanceof HTMLInputElement) {
      return !target.readOnly && !target.disabled &&
        /^(text|search|url|email|tel|password|number|)$/i.test(target.type);
    }
    return !!(target && target.isContentEditable);
  }

  function reportedByGecko(path) {
    // Gecko reports right-clicks on images and media, and inside links: it walks up parentNode
    // from the clicked node (stopping at a shadow root) to an element with a non-empty href.
    const target = path[0];
    if (target instanceof HTMLImageElement || target instanceof HTMLVideoElement || target instanceof HTMLAudioElement) {
      return true;
    }
    let node = target;
    while (node && node.hasAttribute && !node.hasAttribute("href")) {
      node = node.parentNode;
    }
    return !!(node && node.getAttribute && node.getAttribute("href"));
  }

  window.addEventListener("contextmenu", (event) => {
    if (!event.isTrusted || event.defaultPrevented) {
      return;
    }
    // The innermost node, inside shadow roots too (event.target is the shadow host here).
    const path = event.composedPath();
    const target = path[0] || event.target;
    const selection = selectedText(target);
    if (!selection && reportedByGecko(path)) {
      return;
    }
    event.preventDefault();
    browser.runtime.sendNativeMessage("linkdesk", {
      type: "pageMenu",
      selection: selection.substring(0, 100000),
      editable: isEditable(target),
    });
  });
})();
