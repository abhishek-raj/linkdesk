"use strict";

// The history, by day, newest first: search, open (middle-click or Ctrl+click for a new tab),
// delete a page, or clear the last hour, today or everything. LinkDesk keeps 90 days.

const search = document.getElementById("search");
const list = document.getElementById("list");
const status = document.getElementById("status");
const more = document.getElementById("more");

// Where the next, older page starts (from the app), and the pages shown per day, each once.
let next = null;
let lastDay = null;
let currentList = null;
let shown = new Set();
// Answers to an earlier search are dropped.
let generation = 0;

async function load(reset) {
  if (reset) {
    next = null;
    lastDay = null;
    currentList = null;
    shown = new Set();
    list.replaceChildren();
  }
  const asked = reset ? ++generation : generation;
  const answer = await places("history", { query: search.value, before: next });
  if (asked !== generation) return;
  const items = answer.items || [];
  for (const item of items) {
    const key = `${item.day} ${item.url}`;
    if (shown.has(key)) continue;
    shown.add(key);
    if (item.day !== lastDay) {
      lastDay = item.day;
      currentList = el("ul", { className: "list" });
      list.append(el("h2", { text: item.dayLabel }), currentList);
    }
    currentList.append(row(item));
  }
  next = answer.next || null;
  more.hidden = !next;
  if (reset && items.length === 0) {
    list.append(el("p", { className: "empty", text: search.value ? "Nothing in the history matches." : "The history is empty." }));
  }
}

function row(item) {
  const line = el("li", { className: "row" },
    el("span", { className: "time", text: item.timeLabel }),
    el("span", { className: "text" },
      el("a", { className: "title", href: item.url, text: item.title || item.url }),
      el("span", { className: "url", text: hostOf(item.url) })));
  line.append(el("button", { text: "×", title: "Delete this page from the history", "aria-label": "Delete from history", onclick: async () => {
    await places("deleteHistory", { url: item.url });
    // Every visit of the page goes, whatever the day.
    for (const link of list.querySelectorAll("a.title")) {
      if (link.href === item.url) link.closest("li").remove();
    }
  } }));
  return line;
}

const ranges = { hour: "the last hour", today: "today", all: "all" };
for (const button of document.querySelectorAll("button[data-range]")) {
  button.addEventListener("click", async () => {
    const range = button.dataset.range;
    if (!confirm(range === "all" ? "Clear all history?" : `Clear the history of ${ranges[range]}?`)) return;
    await places("clearHistory", { range });
    status.textContent = range === "all" ? "History cleared." : `History of ${ranges[range]} cleared.`;
    load(true);
  });
}

more.addEventListener("click", () => load(false));
search.addEventListener("input", debounce(() => load(true)));
load(true);
