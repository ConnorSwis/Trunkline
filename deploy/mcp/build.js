// Turns build/mcp/data.json (scripts/mcp_data.py) into what the Worker is served with, so that it has nothing to
// work out when it starts or answers: a small meta.json which is part of the Worker, and static files which only
// the Worker can read (the search index, the functions and one file for each page).
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { words } from "./src/words.js";

function plain(markdown) {
  return markdown.replace(/\[([^\]]*)\]\([^)]*\)/g, "$1").replace(/[`*#|]/g, "").replace(/\s+/g, " ").trim();
}

function clip(text, length) {
  return text.length <= length ? text : text.slice(0, length - 3).trimEnd() + "...";
}

// Search units are pages, their sections and functions. postings maps a word to "unit,times,flags,..." for the
// units which hold it; flags: 1 the word is in the title or id, 2 it is in the summary.
function searchIndex(data) {
  const urls = Object.fromEntries(data.pages.map((page) => [page.id, page.url]));
  const units = [];
  const postings = new Map();
  let total = 0;
  const addUnit = (id, title, kind, snippet, body, extra = "") => {
    const counts = new Map();
    for (const word of words(body)) counts.set(word, (counts.get(word) ?? 0) + 1);
    let length = 0;
    for (const n of counts.values()) length += n;
    total += length;
    const head = new Set(words(`${title} ${id}`));
    const summary = new Set(words(extra));
    for (const word of new Set([...counts.keys(), ...head])) {
      if (!postings.has(word)) postings.set(word, []);
      postings.get(word).push(units.length, counts.get(word) ?? 0, (head.has(word) ? 1 : 0) + (summary.has(word) ? 2 : 0));
    }
    units.push([id, title, kind, clip(plain(snippet), 200), length]);
  };
  for (const page of data.pages) {
    addUnit(page.id, page.title, page.kind, page.summary || page.text.slice(page.text.indexOf("\n") + 1),
      page.text, page.summary);
    if (page.kind === "api") continue; // its functions are listed one by one below
    for (const [anchor, [start, end, level, heading]] of Object.entries(page.anchors)) {
      if (level === 1) continue;
      const text = page.text.slice(start, end);
      addUnit(`${page.id}#${anchor}`, `${page.title}: ${heading}`, page.kind, text.slice(text.indexOf("\n") + 1), text);
    }
  }
  for (const f of data.functions) {
    addUnit(f.id, f.name, "function", f.description || f.signature, `${f.signature} ${f.description} ${f.module}`,
      f.description.split(". ")[0]);
  }
  return { pages: urls, units, average: total / Math.max(units.length, 1),
    postings: Object.fromEntries([...postings].map(([word, list]) => [word, list.join(",")])) };
}

// The meta data and the files, by their path below the assets folder.
export function split(data) {
  const { version, minecraft, wikiUrl, modules, classes, functions, errorCodes } = data;
  const files = new Map([
    ["index.json", JSON.stringify(searchIndex(data))],
    ["functions.json", JSON.stringify({ modules, classes, functions, errorCodes })],
  ]);
  for (const page of data.pages) files.set(`pages/${page.id}.json`, JSON.stringify(page));
  return { meta: { version, minecraft, wikiUrl }, files };
}

function main() {
  const out = path.join(path.dirname(fileURLToPath(import.meta.url)), "../../build/mcp");
  const { meta, files } = split(JSON.parse(fs.readFileSync(path.join(out, "data.json"), "utf8")));
  const assets = path.join(out, "assets");
  fs.rmSync(assets, { recursive: true, force: true });
  let bytes = 0;
  for (const [name, text] of files) {
    fs.mkdirSync(path.dirname(path.join(assets, name)), { recursive: true });
    fs.writeFileSync(path.join(assets, name), text);
    bytes += Buffer.byteLength(text);
  }
  fs.writeFileSync(path.join(out, "meta.json"), JSON.stringify(meta));
  console.log(`wrote ${files.size} files for the server, ${Math.round(bytes / 1024)} KiB; ` +
    `index ${Math.round(Buffer.byteLength(files.get("index.json")) / 1024)} KiB`);
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? "").href) main();
