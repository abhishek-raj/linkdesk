"use strict";

// Shared by LinkDesk's own pages: asks the app for bookmarks and history, and builds rows.

// The app answers with JSON text.
async function places(op, args = {}) {
  const answer = await browser.runtime.sendNativeMessage("linkdesk", Object.assign({ type: "places", op }, args));
  return typeof answer === "string" ? JSON.parse(answer) : (answer || {});
}

function el(tag, props = {}, ...children) {
  const node = document.createElement(tag);
  for (const [key, value] of Object.entries(props)) {
    if (key === "className") node.className = value;
    else if (key === "text") node.textContent = value;
    else if (key.startsWith("on")) node.addEventListener(key.substring(2), value);
    else node.setAttribute(key, value);
  }
  for (const child of children) {
    if (child) node.append(child);
  }
  return node;
}

function hostOf(url) {
  try {
    return new URL(url).hostname.replace(/^www\./, "");
  } catch (e) {
    return url;
  }
}

// The site's icon, or its first letter if it has none.
function siteIcon(url) {
  const letter = el("span", { className: "letter", text: hostOf(url).charAt(0) || "?" });
  let src;
  try {
    src = new URL("/favicon.ico", url).href;
  } catch (e) {
    return letter;
  }
  const icon = el("img", { className: "icon", alt: "", loading: "lazy", referrerpolicy: "no-referrer" });
  icon.addEventListener("error", () => icon.replaceWith(letter));
  icon.src = src;
  return icon;
}

// Runs [action] at most every [delay] ms after typing stops.
function debounce(action, delay = 200) {
  let timer = null;
  return (...args) => {
    clearTimeout(timer);
    timer = setTimeout(() => action(...args), delay);
  };
}
