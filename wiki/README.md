# The wiki

A static site made from the files here and from the mod's own data. Build it:

```
python3 scripts/wiki.py                             # build into build/wiki/, open build/wiki/index.html
python3 scripts/wiki.py --check                     # checks only, writes nothing
python3 scripts/wiki.py --allow-missing-pictures    # work in progress: missing pictures are listed, not fatal
python3 scripts/wiki.py --allow-missing-pages       # work in progress: unwritten pages are listed, not fatal
```

The site is plain files with relative links. Two optional lines of `gradle.properties`: `site_url=` adds a
"Trunkline" link to the mod's website to the header; `wiki_url=` (this wiki's own address) adds canonical links and
`sitemap.xml`, and lets `404.html` work at any depth.

Tests: `python3 -m unittest discover -s scripts/tests -p 'test_wiki.py'`.

## Rules for writers

- Do not type facts the generator knows: names, recipes, counts, "used in", tags, mining tool, drops, wrench
  behaviour, what a crafted-alone device does, peripheral type and method list, version. It adds them to the page.
- On an item page write only what the block is, does and needs, in at most about 150 words, and link to the guide.
- Do not copy the deep docs. Link to them.
- No names of people, no emails, no local file paths.

## Item page: `wiki/items/<id>.md`

`<id>` is the registry name, for example `router`. There is one file for every block and item.
`items/router.md` is the finished example.

```
---
purpose: One sentence: what it is for.
group: network
keywords: optional, extra, search words
no-recipe: only for an item with no crafting recipe: say why, in one sentence.
---

## How to use
(required)

## Settings           (optional)
## Lua example        (optional; wanted for every device a computer can use)
## Tips and faults    (optional)
```

Front matter is one `key: value` per line. Only the keys above. No `title`: the name comes from `en_us.json`.

`group` is one of: `cables`, `network`, `wireless`, `phones`, `paper`, `doors`, `parts`.

In a `lua` code block, a name set with `local x = peripheral.find("trunkline_...")` (or `peripheral.wrap`) has its
`x.method(` calls checked against the Java source. An unknown method fails the build.

## Guide: `wiki/guides/NN-name.md`

```
---
title: Your first network
purpose: One sentence: what you will have at the end.
keywords: optional, extra, search words
group: Start
---

Text, `##` headings, numbered steps, pictures.
```

`group` is where the guide appears. One of, in the order the site shows them: `Start`, `Networks`, `Phones`,
`Websites`, `Programs`, `Help`; without it, `Help`.

A guide needs at least one numbered list and at least one picture.

`name` (the file name without `NN-` and `.md`) is what links use. The number only orders the guides inside their
group.

The wiki is kept short on purpose: every mechanism is explained once, in one place. Add a sentence to a page only if
a player would do something differently, or understand something they could not guess, because of it. Do not add a
page where a paragraph on an existing one will do.

The example programs are installed with `pastebin run TRUNKLINE_CODE <name>`. Write `TRUNKLINE_CODE` as it stands (inside `extras` markers):
`scripts/pastebin.py docs` puts the real code in.

## Writing

**What is not released.** While `extras=false` in `gradle.properties`, the example programs and the editor library do
not ship, and the wiki must not name them. Wrap such text in `<!-- extras -->` and `<!-- /extras -->`, on their own
lines or inside a line; `<!-- no-extras -->` ... `<!-- /no-extras -->` is what stands there instead; a line holding
`<!-- extras-only -->` goes altogether. The same markers work in `docs/` pages the wiki shows and in `docs/api/`.
Of `docs/`, only the files in `PUBLISHED` (`scripts/wiki.py`) and the protocols become pages. `--check` fails if a
build without the extras still names one; check both with `--extras` and `--no-extras`. Tests read the source files,
so hidden programs stay tested.

Markdown subset: `#` headings (start at `##`), paragraphs, `-` and `1.` lists (indent by 3 spaces to nest or to put a
picture or code inside a step), tables, fenced code, `> ` notes, `` `code` ``, `**bold**`, `*italic*`. No raw HTML.

Links:

| Write | Goes to |
|---|---|
| `[[router]]` | the item, with its picture and name |
| `[[minecraft:iron_ingot]]` | picture and name of an item from another mod (no link) |
| `[text](item:router)` | item page |
| `[text](guide:first-network)` | guide; `guide:first-network#heading` works too |
| `[text](api:)` | the API overview; `api:trunkline.net` one of its pages |
| `[text](doc:LUA_API.md#peripherals)` | a file in `docs/`, rendered into the site |
| `[text](#heading)` | heading on this page: lower case, spaces become `-`, punctuation dropped |
| `[text](https://...)` | outside link |

## Pictures

```
![What the picture shows, for someone who cannot see it](scene:first-network-layout "Optional caption")
![Alt text](screen:router-overview)
![Alt text](item:router)
```

The alt text is required. A picture on its own line becomes a figure.

| Reference | File |
|---|---|
| `scene:<id>` | `wiki/images/scene/<id>.png` (a view of the world) |
| `screen:<id>` | `wiki/images/screen/<id>.png` (a game screen) |
| `item:<id>`, `item:<mod>:<id>` | `wiki/images/item/<mod>/<id>.png` (`trunkline` if no mod is given) |

Every picture is listed in `wiki/pictures.json`, one line each, so the picture maker knows what to take:

```
{"pictures": [
  {"id": "trunkline/router", "kind": "item", "shows": "Router item, inventory render, transparent background"},
  {"id": "minecraft/iron_ingot", "kind": "item", "name": "Iron Ingot", "shows": "..."},
  {"id": "router-overview", "kind": "screen", "shows": "Router screen, Overview page: six sides, Online"}
]}
```

- `id`: for `item`, `<mod>/<id>`; for `scene` and `screen`, lower-case words joined by `-`.
- `kind`: `item`, `scene` or `screen`.
- `shows`: what must be visible in the picture.
- `name`: only for items which are not Trunkline's (the English name shown on the site).

If you use a new `scene:` or `screen:` picture, add its line. The files of items which are not Trunkline's are also
listed in `wiki/images/NOTICE.md`.

## Ordinary chests only
The owner, 2026-12-26: "you cant use the christmas texture for the chest". From 24 to 26 December the game draws chests in their Christmas look
(`ChestRenderer` reads the date when it is created). Every picture for the documentation, item icons of recipes with a chest included, shows the
ordinary chest: the screenshot harness (common/src/clientshots only, never the shipped mod) switches that look off, whatever the date. Pictures
already taken with it, also those under .work/port-shots and .work/dev2-shots, are not used. Whoever checks the pictures looks for it.
