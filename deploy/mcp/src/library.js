// Search and lookup over the files made by build.js. They are read when first needed and then kept.
import { words } from "./words.js";

export const PAGE_SIZE = 20000; // characters of one fetch
export const MAX_RESULTS = 10;
const MAX_FULL_MATCHES = 3;
const MAX_LISTED = 100;

function clip(text, length) {
  return text.length <= length ? text : text.slice(0, length - 3).trimEnd() + "...";
}

// read(path) resolves to the text of one of the files.
export function createLibrary(meta, read) {
  // The value is kept, not the promise: a Worker must not wait for the reading of another request.
  const kept = new Map();
  async function load(path) {
    if (!kept.has(path)) kept.set(path, JSON.parse(await read(path)));
    return kept.get(path);
  }

  async function search(query) {
    const { units, postings, average, pages } = await load("index.json");
    const wanted = [...new Set(words(query))];
    const whole = query.trim().toLowerCase();
    const sums = new Map(); // unit number to [score, words hit]
    for (const word of wanted) {
      if (!Object.hasOwn(postings, word)) continue;
      const list = postings[word].split(",");
      const rare = Math.log(1 + (units.length - list.length / 3 + 0.5) / (list.length / 3 + 0.5));
      for (let i = 0; i < list.length; i += 3) {
        const unit = Number(list[i]);
        const tf = Number(list[i + 1]);
        const flags = Number(list[i + 2]);
        let sum = sums.get(unit);
        if (!sum) sums.set(unit, sum = [0, 0]);
        sum[0] += rare * ((tf * 2.2) / (tf + 1.2 * (0.25 + 0.75 * units[unit][4] / average)) +
          (flags & 1 ? 2.5 : 0) + (flags & 2 ? 0.8 : 0));
        sum[1]++;
      }
    }
    const scored = [];
    for (const [number, [sum, hit]] of sums) {
      const [id, title, kind] = units[number];
      let score = sum * (hit / wanted.length) ** 2;
      if (title.toLowerCase() === whole) score += 20;
      if (kind === "guide") score *= 1.3;
      if (kind === "reference") score *= 0.8;
      if (/(^|\/)index(#|$)/.test(id)) score *= 0.6; // lists of other pages
      scored.push([score, units[number]]);
    }
    scored.sort((a, b) => b[0] - a[0] || a[1][0].localeCompare(b[1][0]));
    const perPage = new Map();
    const results = [];
    for (const [, [id, title, kind, text]] of scored) {
      const [page, anchor] = id.split("#");
      const seen = perPage.get(page) ?? 0;
      if (seen >= 3) continue;
      perPage.set(page, seen + 1);
      results.push({ id, title, url: pages[page] + (anchor === undefined ? "" : `#${anchor}`), kind, text });
      if (results.length === MAX_RESULTS) break;
    }
    return results;
  }

  // Takes an id from search or the wiki address of a page. Nothing is ever requested from that address.
  async function fetch(id, offset = 0) {
    let key = id.trim();
    if (key.startsWith(meta.wikiUrl)) key = key.slice(meta.wikiUrl.length);
    key = key.replace(/^\/+/, "").replace(/\.html(?=#|$)/, "");
    let [name, anchor] = key.split("#", 2);
    if (name === "") name = "index";
    const { pages } = await load("index.json");
    // Only a known id is ever read, so a caller cannot name a file.
    const known = [name, `${name.replace(/\/$/, "")}/index`, `${name}index`].find((i) => Object.hasOwn(pages, i));
    const page = known === undefined ? undefined : await load(`pages/${known}.json`);
    const place = anchor && page && Object.hasOwn(page.anchors, anchor) ? page.anchors[anchor] : undefined;
    if (!page || (anchor && !place)) {
      const near = (await search(name.replace(/[/#._-]+/g, " ") + " " + (anchor ?? ""))).slice(0, 3).map((r) => r.id);
      return { error: `There is no page with the id "${clip(id, 80)}". Use an id returned by search` +
        (near.length ? `, for example: ${near.join(", ")}.` : ".") };
    }
    const full = place ? page.text.slice(place[0], place[1]) : page.text;
    if (offset >= full.length && offset > 0) {
      return { error: `offset ${offset} is past the end: this document has ${full.length} characters.` };
    }
    let end = Math.min(offset + PAGE_SIZE, full.length);
    if (end < full.length) {
      const cut = full.lastIndexOf("\n", end);
      if (cut > offset + PAGE_SIZE / 2) end = cut + 1;
    }
    let text = full.slice(offset, end);
    const metadata = { kind: page.kind, version: meta.version, total_chars: String(full.length) };
    if (end < full.length) {
      metadata.next_offset = String(end);
      text += `\n[Cut here. Call fetch again with the same id and offset ${end} for the rest.]`;
    }
    return { document: { id: page.id + (place ? `#${anchor}` : ""), title: place ? `${page.title}: ${place[3]}` :
      page.title, text, url: page.url + (place ? `#${anchor}` : ""), metadata } };
  }

  const describe = (f, data, pages) => ({
    name: f.name, signature: f.signature, module: f.module, require: f.require, description: f.description,
    params: f.params, returns: f.returns,
    errors: f.errors.map((code) => ({ code, meaning: data.errorCodes[code] ?? "" })),
    on: f.on, waits: f.waits, unstable: f.unstable, examples: f.examples, id: f.id,
    url: `${pages[f.id.split("#")[0]]}#${f.id.split("#")[1]}`,
  });

  const short = (className) => className.toLowerCase().split(".").pop().replace(/^trunkline_/, "");

  // All names a function answers to, lower case and with a dot for a colon.
  const names = (f) => [f.name.replace(":", "."), `${f.class}.${f.name.split(/[.:]/).pop()}`,
    `trunkline.${f.name.replace(":", ".")}`].map((n) => n.toLowerCase());

  function inherited(data, owner, method) {
    const start = Object.keys(data.classes).filter((c) => c.toLowerCase() === owner || short(c) === short(owner));
    const queue = [...start];
    const seen = new Set();
    while (queue.length) {
      const cls = queue.shift();
      if (seen.has(cls) || !data.classes[cls]) continue;
      seen.add(cls);
      const found = data.functions.filter((f) => f.class === cls && names(f).some((n) => n.endsWith(`.${method}`)));
      if (found.length) return found;
      queue.push(...data.classes[cls].parents);
    }
    return [];
  }

  async function lookup(input) {
    const data = await load("functions.json");
    const { pages } = await load("index.json");
    const typed = input.trim().replace(/\s*\(.*$/s, "");
    const wanted = typed.replace(/:/g, ".").toLowerCase();
    let found = data.functions.filter((f) => f.name === typed);
    if (!found.length) found = data.functions.filter((f) => names(f).includes(wanted));
    const bare = (n) => n.toLowerCase().replace(/^trunkline\./, "");
    const module = data.modules.filter((m) => [bare(m.name), bare(m.id.slice(4)), bare(m.name).replace(/^trunkline_/, "")]
      .includes(bare(wanted)));
    if (!found.length && !module.length && wanted.includes(".")) {
      const dot = wanted.lastIndexOf(".");
      found = inherited(data, wanted.slice(0, dot), wanted.slice(dot + 1));
    }
    if (!found.length && !module.length) {
      found = data.functions.filter((f) => f.name.split(/[.:]/).pop().toLowerCase() === wanted);
    }
    const listed = module.flatMap((m) => data.functions.filter((f) => m.classes.includes(f.class)));
    if (!found.length && !module.length) {
      const near = (await search(typed)).filter((r) => r.kind === "function").slice(0, 5).map((r) => r.title);
      return { error: `No function or module is named "${clip(input, 80)}".` +
        (near.length ? ` Close: ${near.join(", ")}.` : " Use search to find one.") };
    }
    return {
      matches: found.slice(0, MAX_FULL_MATCHES).map((f) => describe(f, data, pages)),
      otherMatches: found.slice(MAX_FULL_MATCHES, MAX_FULL_MATCHES + MAX_LISTED).map((f) => f.name),
      modules: module.slice(0, MAX_FULL_MATCHES).map((m) => ({
        name: m.name, id: m.id, url: pages[m.id], summary: m.summary,
        functions: listed.filter((f) => m.classes.includes(f.class)).slice(0, MAX_LISTED).map((f) => f.signature),
        functionCount: listed.filter((f) => m.classes.includes(f.class)).length,
      })),
    };
  }

  return { search, fetch, lookup };
}
