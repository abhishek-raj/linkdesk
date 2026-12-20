"use strict";

// The bookmarks: search, open (middle-click or Ctrl+click for a new tab), edit, delete, and
// import or export a bookmarks file as Firefox and Chrome write them.

const search = document.getElementById("search");
const list = document.getElementById("list");
const status = document.getElementById("status");
const folders = document.getElementById("folders");

function say(text) {
  status.textContent = text;
}

async function load() {
  const answer = await places("bookmarks", { query: search.value });
  const items = answer.items || [];
  const byFolder = new Map();
  for (const item of items) {
    if (!byFolder.has(item.folder)) byFolder.set(item.folder, []);
    byFolder.get(item.folder).push(item);
  }
  folders.replaceChildren(...[...byFolder.keys()].filter((f) => f).map((f) => el("option", { value: f })));
  const sections = [];
  for (const [folder, inFolder] of byFolder) {
    if (folder) sections.push(el("h2", { text: folder }));
    sections.push(el("ul", { className: "list" }, ...inFolder.map(row)));
  }
  if (items.length === 0) {
    sections.push(el("p", { className: "empty", text: search.value ? "No bookmarks match." : "No bookmarks yet. Press Ctrl+D or the star beside the address to bookmark a page." }));
  }
  list.replaceChildren(...sections);
}

function row(item) {
  const line = el("li", { className: "row" });
  const show = () => line.replaceChildren(
    siteIcon(item.url),
    el("span", { className: "text" },
      el("a", { className: "title", href: item.url, text: item.title || item.url }),
      el("span", { className: "url", text: item.url })),
    el("button", { text: "Edit", onclick: () => edit() }),
    el("button", { text: "Delete", title: "Delete this bookmark", onclick: async () => {
      await places("deleteBookmark", { id: item.id });
      say(`Deleted “${item.title || item.url}”.`);
      load();
    } }),
  );
  const edit = () => {
    const title = el("input", { type: "text", value: item.title, "aria-label": "Name" });
    const url = el("input", { type: "url", value: item.url, "aria-label": "Address" });
    const folder = el("input", { type: "text", value: item.folder, list: "folders", placeholder: "None", "aria-label": "Folder" });
    const form = el("form", { className: "edit" },
      el("label", { text: "Name" }), title,
      el("label", { text: "Address" }), url,
      el("label", { text: "Folder" }), folder,
      el("div", { className: "buttons" },
        el("button", { type: "submit", className: "primary", text: "Save" }),
        el("button", { type: "button", text: "Cancel", onclick: () => show() })));
    form.addEventListener("submit", async (event) => {
      event.preventDefault();
      const answer = await places("updateBookmark", { id: item.id, title: title.value, url: url.value, folder: folder.value });
      if (answer.error) {
        say("The address must start with https:// or http://.");
        url.focus();
        return;
      }
      say("Saved.");
      load();
    });
    form.addEventListener("keydown", (event) => {
      if (event.key === "Escape") show();
    });
    line.replaceChildren(form);
    title.focus();
    title.select();
  };
  show();
  return line;
}

document.getElementById("import").addEventListener("click", async () => {
  say("Choose a bookmarks file (bookmarks.html, as exported by Firefox or Chrome)…");
  const answer = await places("importBookmarks");
  if (answer.cancelled) {
    say("");
  } else if (answer.found === 0) {
    say("No bookmarks found in that file.");
  } else {
    say(`Imported ${answer.added} of ${answer.found} bookmarks${answer.added < answer.found ? " (the rest were here already)" : ""}.`);
  }
  load();
});

document.getElementById("export").addEventListener("click", async () => {
  say("Choose where to save the bookmarks…");
  const answer = await places("exportBookmarks");
  say(answer.saved ? `Exported ${answer.count} bookmarks.` : "");
});

search.addEventListener("input", debounce(load));
load();
