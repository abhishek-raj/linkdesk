"use strict";

function tile(entry) {
  const name = entry.title || hostOf(entry.url);
  return el("a", { className: "tile", href: entry.url, title: `${name}\n${entry.url}` },
    siteIcon(entry.url), el("span", { className: "name", text: name }));
}

function fill(section, container, entries) {
  container.replaceChildren(...entries.map(tile));
  section.hidden = entries.length === 0;
}

places("home").then((answer) => {
  document.getElementById("private").hidden = !answer.private;
  fill(document.getElementById("top"), document.getElementById("topSites"), answer.topSites || []);
  fill(document.getElementById("recent"), document.getElementById("bookmarks"), answer.bookmarks || []);
});
