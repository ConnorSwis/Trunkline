#!/usr/bin/env python3
"""Builds the Trunkline wiki, a static site which opens from disk (page format: wiki/README.md).

Facts (names, recipes, tags, tools, wrench behaviour, peripheral calls, version) are read from the mod's own files.
The build fails on anything missing or broken; --check does only that; --allow-missing-pictures and
--allow-missing-pages are for work in progress. Python standard library only.
"""
from __future__ import annotations

import argparse
import html
import json
import os
import posixpath
import re
import shutil
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from downloads import downloads  # noqa: E402

MARKER = ".trunkline-wiki"
# The logo (art/logo): the header mark, the browser icon and the picture shown when a page is shared.
LOGO = {"mark": "trunkline.svg", "favicon": "favicon.ico", "share": "social.png"}
GROUPS = [
    ("cables", "Cables"),
    ("network", "Network"),
    ("wireless", "Wireless"),
    ("phones", "Phones and texts"),
    ("paper", "Fax and paper"),
    ("doors", "Doors and lockers"),
    ("parts", "Tools and parts"),
]
FIELDS = {"item": {"purpose", "group", "keywords", "no-recipe"}, "guide": {"title", "purpose", "keywords", "group"}}
# The groups of the guides, in the order the site shows them. A guide names its own with 'group:'.
GUIDE_GROUPS = ["Start", "Networks", "Phones", "Websites", "Programs", "Help"]
MODS = {"trunkline": "Trunkline", "minecraft": "Minecraft", "computercraft": "CC: Tweaked"}

# Block id to (Java sources which declare its computer calls). The type string is read from the sources.
JAVA = "common/src/main/java/dev/trunkline/mod/"
_DEVICE = "peripheral/DevicePeripheral.java"
PERIPHERALS = {
    "network_interface": ("NIC", ["peripheral/NicPeripheral.java", _DEVICE]),
    "network_switch": ("SWITCH", ["peripheral/SwitchPeripheral.java", _DEVICE]),
    "router": ("ROUTER", ["peripheral/RouterPeripheral.java", _DEVICE]),
    "registry_node": ("REGISTRY", ["peripheral/RegistryPeripheral.java", _DEVICE]),
    "server_rack": ("RACK", ["peripheral/RackPeripheral.java", _DEVICE]),
    "access_point": ("ACCESS_POINT", ["peripheral/RadioPeripheral.java", _DEVICE]),
    "radio_tower": ("TOWER", ["peripheral/RadioPeripheral.java", _DEVICE]),
    "backbone_terminal": ("BACKBONE", ["peripheral/BackbonePeripheral.java", _DEVICE]),
    "phone": ("PHONE", ["peripheral/PhonePeripheral.java", _DEVICE]),
    "fax_machine": ("FAX", ["peripheral/FaxPeripheral.java", _DEVICE]),
    "pickup_locker": ("LOCKER", ["locker/LockerPeripheral.java", _DEVICE]),
    "cable_tap": ("TAP", ["tap/TapPeripheral.java", "peripheral/StationPeripheral.java", _DEVICE]),
    "network_relay": ("RELAY", ["relay/RelayPeripheral.java", "peripheral/StationPeripheral.java", _DEVICE]),
    # The lamp is no network device, so it names its type here and has no calls but its own.
    "signal_lamp": ("trunkline_lamp", ["lamp/LampPeripheral.java"]),
}
NO_SETTINGS = {"server_rack", "signal_lamp"}  # no configuration to clear


def esc(text) -> str:
    return html.escape(str(text), quote=True)


def slug(text: str) -> str:
    """Heading anchor, the way docs/ links expect it."""
    text = re.sub(r"\[([^\]]*)\]\([^)]*\)", r"\1", text).strip().lower()
    return re.sub(r"[^\w\- ]", "", text).replace(" ", "-")


def address(page: str) -> str:
    """The path a page is served at: Cloudflare drops .html and index, and redirects the longer form."""
    return re.sub(r"(^|/)index$", r"\1", page.removesuffix(".html"))


def edit(text: str, extras: bool) -> str:
    """The text as built. 'extras' is what is not released beside the mod: example programs, their Pastebin codes
    and the editor library. <!-- extras -->...<!-- /extras --> is built only with them, <!-- no-extras -->...
    <!-- /no-extras --> only without; a line which holds <!-- extras-only --> goes without them."""
    drop, keep = ("no-extras", "extras") if extras else ("extras", "no-extras")
    text = re.sub(rf"(?ms)^[ \t]*<!-- {drop} -->[ \t]*\n.*?<!-- /{drop} -->[ \t]*(?:\n|\Z)", "", text)
    text = re.sub(rf"(?s)<!-- {drop} -->.*?<!-- /{drop} -->", "", text)
    text = re.sub(rf"(?m)^[ \t]*<!-- /?{keep} -->[ \t]*\n", "", text)
    text = re.sub(rf"<!-- /?{keep} -->", "", text)
    if not extras:
        return re.sub(r"(?m)^.*<!-- extras-only -->.*(?:\n|\Z)", "", text)
    return text.replace("<!-- extras-only -->", "")


# Without the extras nothing built may name them: their programs, folders, codes and the editor library.
EXTRAS_WORDS = re.compile(r"pastebin|TRUNKLINE_CODE|(?<![\w.])examples/|trunkline-lua-types|VS Code"
                          r"|\b(?:pbxd|maild|printd|membersd|hostd)\b|<!-- /?(?:no-)?extras", re.I)
# The documents of docs/ which players and server owners look things up in; the rest stays in the repository.
PUBLISHED = ("LUA_API.md", "ADMIN.md", "CONFIGURATION.md", "LIMITS.md", "KNOWN_LIMITATIONS.md", "SECURITY.md",
             "WRENCHES.md", "OTHER_MODS.md")


def published(doc: str) -> bool:
    return doc in PUBLISHED or (doc.startswith("protocols/") and doc != "protocols/migration.md")


def read_json(path: Path):
    return json.loads(path.read_text(encoding="utf-8"))


class Errors(list):
    def add(self, where, message):
        self.append(f"{where}: {message}")


# ---------------------------------------------------------------------------------------------------- facts

class Facts:
    def __init__(self, root: Path, errors: Errors):
        self.root = root
        self.errors = errors
        res = root / "common/src/main/resources"
        self.lang = read_json(res / "assets/trunkline/lang/en_us.json")
        self.data = res / "data/trunkline"
        content = (root / JAVA / "ModContent.java").read_text(encoding="utf-8")
        self.items: list[str] = []
        self.blocks: set[str] = set()
        for kind, name in re.findall(r'\b(block|device|item|named)\("([a-z0-9_]+)"', content):
            if name not in self.items:
                self.items.append(name)
            if kind in ("block", "device"):
                self.blocks.add(name)
        for name in self.items:
            if self.lang_name(name) is None:
                errors.add("en_us.json", f"no name for {name}")
        for key in self.lang:
            found = re.fullmatch(r"(?:block|item)\.trunkline\.([a-z0-9_]+)", key)
            if found and found[1] not in self.items:
                errors.add("ModContent.java", f"en_us.json names {found[1]}, which was not found as a registration")
        props = root / "gradle.properties"
        self.props = dict(
            line.split("=", 1) for line in (props.read_text().splitlines() if props.exists() else [])
            if "=" in line and not line.startswith("#"))
        self.recipes, self.special = self._recipes()
        self.tags = self._tags(self.data / "tags/item")
        pickaxe = res / "data/minecraft/tags/block/mineable/pickaxe.json"
        self.pickaxe = {v.split(":", 1)[1] for v in read_json(pickaxe)["values"]} if pickaxe.exists() else set()
        self.self_drop = set()
        for path in sorted((self.data / "loot_table/blocks").glob("*.json")):
            if f'"trunkline:{path.stem}"' in path.read_text(encoding="utf-8"):
                self.self_drop.add(path.stem)
        self.turns = set()
        for path in sorted((res / "assets/trunkline/blockstates").glob("*.json")):
            if "facing=" in path.read_text(encoding="utf-8"):
                self.turns.add(path.stem)
        self.upgrades: dict[str, list[str]] = {}
        for kind in ("pocket", "turtle"):
            for path in sorted((self.data / f"computercraft/{kind}_upgrade").glob("*.json")):
                item = read_json(path).get("item", "").split(":")[-1]
                self.upgrades.setdefault(item, []).append(kind)
        self.peripherals = self._peripherals()

    def lang_name(self, name: str):
        return self.lang.get(f"block.trunkline.{name}") or self.lang.get(f"item.trunkline.{name}")

    def _tags(self, folder: Path):
        out = {}
        for path in sorted(folder.glob("*.json")):
            values = [v for v in read_json(path)["values"] if isinstance(v, str)]
            out[path.stem] = [v.split(":", 1)[1] for v in values if v.startswith("trunkline:")]
        return out

    def _recipes(self):
        """Normal recipes as {result, count, shapeless, grid[9]}; ids are 'mod:name'. Special ones by type."""
        recipes, special = [], set()
        for path in sorted((self.data / "recipe").glob("*.json")):
            raw = read_json(path)
            kind = raw["type"]
            where = f"recipe/{path.name}"
            if kind in ("trunkline:clear_device", "trunkline:fax_copy"):
                special.add(kind.split(":")[1])
                continue

            def ingredient(value):
                if isinstance(value, dict) and "item" in value:
                    return value["item"]
                self.errors.add(where, f"ingredient form the wiki cannot draw: {value}")
                return None

            grid = [None] * 9
            if kind == "minecraft:crafting_shaped":
                for row, line in enumerate(raw["pattern"]):
                    for column, key in enumerate(line):
                        if key != " ":
                            grid[row * 3 + column] = ingredient(raw["key"][key])
            elif kind == "minecraft:crafting_shapeless":
                for index, value in enumerate(raw["ingredients"]):
                    grid[index] = ingredient(value)
            else:
                self.errors.add(where, f"unknown recipe type {kind}")
                continue
            result = raw["result"]
            name = result["id"]
            if name.startswith("trunkline:") and name.split(":")[1] not in self.items:
                self.errors.add(where, f"makes {name}, which the mod does not register")
            recipes.append({"result": name, "count": result.get("count", 1),
                            "shapeless": kind.endswith("shapeless"), "grid": grid})
        return recipes, special

    def _peripherals(self):
        out = {}
        device_types = {}
        path = self.root / JAVA / "block/DeviceType.java"
        if path.exists():
            device_types = dict(re.findall(r'^\s+([A-Z_]+)\([^\n"]*"(trunkline_\w+)"\)', path.read_text(), re.M))
        for block, (device, sources) in PERIPHERALS.items():
            if block not in self.blocks:
                continue
            texts = []
            for source in sources:
                file = self.root / JAVA / source
                if not file.exists():
                    self.errors.add("wiki.py", f"{block}: {source} is gone; update PERIPHERALS")
                    continue
                # The methods a class inherits are declared in the classes beside it.
                while file.exists():
                    text = file.read_text(encoding="utf-8")
                    texts.append(text)
                    parent = re.search(r"\bclass \w+ extends (\w+)", text)
                    if not parent:
                        break
                    file = file.parent / f"{parent.group(1)}.java"
            kind = device if device.startswith("trunkline_") else device_types.get(device)
            if not kind:
                self.errors.add("wiki.py", f"{block}: peripheral type not found in the sources")
                continue
            methods = []
            for text in texts:
                methods += re.findall(
                    r"@LuaFunction(?:\([^)]*\))?\s+public\s+(?:final\s+)?[\w<>\[\], .?]+?\s+(\w+)\s*\(", text)
            out[block] = (kind, list(dict.fromkeys(methods)))
        return out

    def keeps_settings(self, name: str) -> bool:
        return name in self.peripherals and name not in NO_SETTINGS


# ---------------------------------------------------------------------------------------------------- markdown

INLINE = re.compile(
    r"(?P<tick>`+)(?P<code>.+?)(?P=tick)"
    r'|!\[(?P<alt>[^\]]*)\]\((?P<img>[^)\s]+)(?:\s+"(?P<cap>[^"]*)")?\)'
    r"|\[\[(?P<item>[a-z0-9_:/.]+)\]\]"
    r"|\[(?P<text>(?:[^\[\]]|\[[^\]]*\])*)\]\((?P<href>[^)\s]+)\)"
    r"|<(?P<auto>https?://[^>\s]+)>"
    r"|\*\*(?P<bold>.+?)\*\*"
    r"|(?<![\w*])\*(?![\s*])(?P<em>.+?)(?<![\s*])\*(?![\w*])")
FIGURE = re.compile(r'^!\[([^\]]*)\]\(([^)\s]+)(?:\s+"([^"]*)")?\)\s*$')
LIST = re.compile(r"^( *)([-*]|\d+\.)( +)(.*)$")


def front_matter(text: str, where: str, kind: str, errors: Errors):
    meta = {}
    lines = text.split("\n")
    if not lines or lines[0].strip() != "---":
        errors.add(where, "no front matter")
        return meta, text
    for index in range(1, len(lines)):
        line = lines[index]
        if line.strip() == "---":
            return meta, "\n".join(lines[index + 1:])
        if not line.strip():
            continue
        key, colon, value = line.partition(":")
        if not colon or key.strip() not in FIELDS[kind]:
            errors.add(where, f"unknown front matter line: {line}")
            continue
        meta[key.strip()] = value.strip()
    errors.add(where, "front matter is not closed")
    return meta, ""


class Markdown:
    """The subset in wiki/README.md. `link(href, label_html)` and `image(alt, ref, caption, figure)` give HTML."""

    def __init__(self, link, image, item):
        self.link, self.image, self.item = link, image, item
        self.ids: dict[str, int] = {}
        self.headings: list[tuple[int, str, str]] = []
        self.ordered = 0
        self.images = 0
        self.lua: list[str] = []

    def inline(self, text: str) -> str:
        out, last = [], 0
        for match in INLINE.finditer(text):
            out.append(esc(text[last:match.start()]))
            last = match.end()
            if match["code"] is not None:
                out.append(f"<code>{esc(match['code'].strip())}</code>")
            elif match["img"] is not None:
                self.images += 1
                out.append(self.image(match["alt"], match["img"], match["cap"], False))
            elif match["item"] is not None:
                out.append(self.item(match["item"]))
            elif match["href"] is not None:
                out.append(self.link(match["href"], self.inline(match["text"])))
            elif match["auto"] is not None:
                out.append(self.link(match["auto"], esc(match["auto"])))
            elif match["bold"] is not None:
                out.append(f"<strong>{self.inline(match['bold'])}</strong>")
            else:
                out.append(f"<em>{self.inline(match['em'])}</em>")
        out.append(esc(text[last:]))
        return "".join(out)

    def render(self, text: str) -> str:
        text = re.sub(r"<!--.*?-->", "", text, flags=re.S)
        return self.blocks(text.replace("\t", "    ").split("\n"))

    def _starts_block(self, line: str) -> bool:
        return bool(line.startswith(("```", "#", ">", "|")) or LIST.match(line) or FIGURE.match(line))

    def blocks(self, lines: list[str], tight: bool = False) -> str:
        out, i = [], 0
        while i < len(lines):
            line = lines[i]
            stripped = line.strip()
            if not stripped:
                i += 1
            elif stripped.startswith("```"):
                indent = len(line) - len(line.lstrip())
                lang = stripped[3:].strip()
                body = []
                i += 1
                while i < len(lines) and not lines[i].strip().startswith("```"):
                    body.append(lines[i][indent:])
                    i += 1
                i += 1
                code = "\n".join(body)
                if lang == "lua":
                    self.lua.append(code)
                out.append(f'<pre tabindex="0"><code>{esc(code)}</code></pre>')
            elif found := re.match(r"^(#{1,6})\s+(.*?)\s*#*$", line):
                level, title = len(found[1]), found[2]
                base = slug(title)
                count = self.ids.get(base, 0)
                self.ids[base] = count + 1
                anchor = f"{base}-{count}" if count else base
                self.headings.append((level, anchor, title))
                level = max(level, 2)
                out.append(f'<h{level} id="{esc(anchor)}">{self.inline(title)}</h{level}>')
                i += 1
            elif found := FIGURE.match(stripped):
                self.images += 1
                out.append(self.image(found[1], found[2], found[3], True))
                i += 1
            elif stripped.startswith(">"):
                body = []
                while i < len(lines) and lines[i].strip().startswith(">"):
                    body.append(re.sub(r"^\s*> ?", "", lines[i]))
                    i += 1
                out.append(f'<aside class="note">{self.blocks(body)}</aside>')
            elif stripped.startswith("|") and i + 1 < len(lines) and re.match(r"^\s*\|[\s:|-]+\|\s*$", lines[i + 1]):
                rows = []
                while i < len(lines) and lines[i].strip().startswith("|"):
                    rows.append(lines[i].strip())
                    i += 1
                out.append(self.table(rows))
            elif LIST.match(line):
                i = self.list(lines, i, out)
            else:
                body = [stripped]
                i += 1
                while i < len(lines) and lines[i].strip() and not self._starts_block(lines[i].strip()):
                    body.append(lines[i].strip())
                    i += 1
                content = self.inline(" ".join(body))
                out.append(content if tight else f"<p>{content}</p>")
        return "\n".join(out)

    def table(self, rows: list[str]) -> str:
        def cells(row):
            row = row.strip()[1:]
            row = row[:-1] if row.endswith("|") and not row.endswith("\\|") else row
            row = re.sub(r"`[^`]*`", lambda m: m[0].replace("\\|", "|").replace("|", "\0"), row)
            row = row.replace("\\|", "\0")
            return [part.strip().replace("\0", "|") for part in row.split("|")]
        head = "".join(f'<th scope="col">{self.inline(c)}</th>' for c in cells(rows[0]))
        body = "".join("<tr>" + "".join(f"<td>{self.inline(c)}</td>" for c in cells(r)) + "</tr>" for r in rows[2:])
        return f'<div class="scroll"><table><thead><tr>{head}</tr></thead><tbody>{body}</tbody></table></div>'

    def list(self, lines: list[str], i: int, out: list[str]) -> int:
        first = LIST.match(lines[i])
        base = len(first[1])
        ordered = first[2][0].isdigit()
        items = []
        while i < len(lines):
            found = LIST.match(lines[i])
            if not found or len(found[1]) != base or found[2][0].isdigit() != ordered:
                break
            width = base + len(found[2]) + len(found[3])
            body = [found[4]]
            i += 1
            blank = False
            while i < len(lines):
                line = lines[i]
                indent = len(line) - len(line.lstrip())
                if not line.strip():
                    blank = True
                    body.append("")
                elif indent > base:
                    body.append(line[min(indent, width):])
                    blank = False
                elif not blank and not self._starts_block(line):
                    body.append(line.strip())
                else:
                    break
                i += 1
            while body and not body[-1]:
                body.pop()
            items.append(f"<li>{self.blocks(body, tight=True)}</li>")
        tag = "ol" if ordered else "ul"
        start = ""
        if ordered:
            self.ordered += 1
            number = int(first[2][:-1])
            start = f' start="{number}"' if number != 1 else ""
        out.append(f"<{tag}{start}>{''.join(items)}</{tag}>")
        return i


# ---------------------------------------------------------------------------------------------------- site

class Site:
    def __init__(self, root: Path, allow_missing: bool = False, allow_missing_pages: bool = False,
                 extras: bool | None = None):
        self.root = root
        self.wiki = root / "wiki"
        self.allow_missing = allow_missing
        self.errors = Errors()
        self.missing: list[str] = []
        self.allow_missing_pages = allow_missing_pages
        self.missing_pages: list[str] = []
        self.pages: dict[str, str] = {}
        self.copies: dict[str, Path] = {}
        self.anchors: dict[str, set[str]] = {}
        self.links: list[tuple[str, str, str]] = []  # source file, page, href
        self.search: list[dict] = []
        self.facts = Facts(root, self.errors)
        self.extras = self.facts.props.get("extras", "").strip() == "true" if extras is None else extras
        self.pictures = self._pictures()
        self.docs_wanted: list[str] = []
        self.item_meta: dict[str, dict] = {}
        self.guides: dict[str, dict] = {}
        self.used_in_guides: dict[str, list[str]] = {}

    # ---- pictures

    def _pictures(self):
        path = self.wiki / "pictures.json"
        out = {}
        if not path.exists():
            self.errors.add("wiki/pictures.json", "missing")
            return out
        try:
            entries = read_json(path)["pictures"]
        except (ValueError, KeyError, TypeError) as error:
            self.errors.add("wiki/pictures.json", f"cannot be read: {error}")
            return out
        for entry in entries:
            key = (entry.get("kind"), entry.get("id"))
            where = f"wiki/pictures.json {key[1]}"
            if key[0] not in ("item", "scene", "screen"):
                self.errors.add(where, "kind must be item, scene or screen")
                continue
            form = r"[a-z0-9_]+/[a-z0-9_]+" if key[0] == "item" else r"[a-z0-9]+(?:-[a-z0-9]+)*"
            if not re.fullmatch(form, str(key[1])):
                self.errors.add(where, "bad id")
                continue
            if not str(entry.get("shows", "")).strip():
                self.errors.add(where, "no 'shows' text")
            if key in out:
                self.errors.add(where, "listed twice")
            out[key] = entry
        for kind, ident in out:
            if kind == "item" and ident.startswith("trunkline/") and ident.split("/")[1] not in self.facts.items:
                self.errors.add(f"wiki/pictures.json {ident}", "the mod has no such item")
        images = self.wiki / "images"
        notice = images / "NOTICE.md"
        notice_text = notice.read_text(encoding="utf-8") if notice.exists() else ""
        for file in sorted(images.rglob("*")):
            if not file.is_file() or file.name in ("NOTICE.md", ".gitkeep", ".DS_Store"):
                continue
            relative = file.relative_to(images).as_posix()
            kind, _, rest = relative.partition("/")
            if file.suffix != ".png" or (kind, rest[:-4]) not in out:
                self.errors.add(f"wiki/images/{relative}", "not a .png listed in pictures.json")
            elif file.read_bytes()[:8] != b"\x89PNG\r\n\x1a\n":
                self.errors.add(f"wiki/images/{relative}", "not a PNG file")
            if kind == "item" and not rest.startswith("trunkline/") and relative not in notice_text:
                self.errors.add(f"wiki/images/{relative}", "not listed in images/NOTICE.md")
        return out

    def picture(self, kind: str, ident: str, where: str):
        """Site path of a picture, or None while it is missing."""
        if (kind, ident) not in self.pictures:
            self.errors.add(where, f"picture {kind}:{ident} is not listed in wiki/pictures.json")
            return None
        relative = f"images/{kind}/{ident}.png"
        source = self.wiki / relative
        if not source.is_file():
            if relative not in self.missing:
                self.missing.append(relative)
            return None
        self.copies[relative] = source
        return relative

    def name_of(self, full: str, where: str) -> str:
        mod, name = full.split(":", 1)
        if mod == "trunkline":
            found = self.facts.lang_name(name)
        else:
            found = self.pictures.get(("item", f"{mod}/{name}"), {}).get("name")
        if not found:
            self.errors.add(where, f"no name for {full} (pictures.json 'name' for items of other mods)")
            return name.replace("_", " ")
        return found

    @staticmethod
    def full_id(ref: str) -> str:
        return ref if ":" in ref else "trunkline:" + ref

    def img(self, page: str, src, alt: str, css: str = "", title: str = "") -> str:
        title = f' title="{esc(title)}"' if title else ""
        if src is None:
            label = f' role="img" aria-label="{esc(alt)}"' if alt else ' aria-hidden="true"'
            return f'<span class="missing {css}"{label}{title}><span aria-hidden="true">?</span></span>'
        return f'<img class="{css}" src="{esc(self.rel(page, src))}" alt="{esc(alt)}"{title}>'

    def icon(self, page: str, full: str, where: str, alt: str = "", title: str = "") -> str:
        mod, name = full.split(":", 1)
        return self.img(page, self.picture("item", f"{mod}/{name}", where), alt, "icon", title)

    def chip(self, page: str, full: str, where: str, count: int = 1) -> str:
        mod, name = full.split(":", 1)
        label = esc(self.name_of(full, where))
        inner = f"{self.icon(page, full, where)}<span>{label}</span>"
        if count > 1:
            inner += f" <span>&times; {count}</span>"
        if mod == "trunkline":
            if name not in self.facts.items:
                self.errors.add(where, f"no such item: {full}")
                return inner
            return self.anchor(page, where, f"items/{name}.html", inner, "chip")
        return f'<span class="chip">{inner}</span>'

    # ---- links

    @staticmethod
    def rel(page: str, target: str) -> str:
        return posixpath.relpath(target, posixpath.dirname(page) or ".")

    def anchor(self, page: str, where: str, target: str, label: str, css: str = "") -> str:
        path, hash_, fragment = target.partition("#")
        href = (self.rel(page, path) if path else "") + hash_ + fragment
        self.links.append((where, page, href))
        css = f' class="{css}"' if css else ""
        return f'<a{css} href="{esc(href)}">{label}</a>'

    def markdown(self, page: str, where: str, mentions: set | None = None) -> Markdown:
        def link(href: str, label: str) -> str:
            if re.match(r"(https?|mailto):", href):
                return f'<a class="out" href="{esc(href)}" rel="noreferrer">{label}</a>'
            if href.startswith("#"):
                return self.anchor(page, where, href, label)
            kind, colon, rest = href.partition(":")
            rest, hash_, fragment = rest.partition("#")
            if colon and kind == "item":
                name = self.full_id(rest).split(":", 1)[1]
                if mentions is not None:
                    mentions.add(name)
                return self.anchor(page, where, f"items/{name}.html{hash_}{fragment}", label)
            if colon and kind == "guide":
                return self.anchor(page, where, f"guides/{rest}.html{hash_}{fragment}", label)
            if colon and kind == "api":
                return self.anchor(page, where, f"api/{rest or 'index'}.html{hash_}{fragment}", label)
            if colon and kind == "doc":
                return self.anchor(page, where, f"{self.doc_page(rest, where)}{hash_}{fragment}", label)
            self.errors.add(where, f"dead link: {href} (see the link forms in wiki/README.md)")
            return label

        def image(alt: str, ref: str, caption, figure: bool) -> str:
            kind, _, rest = ref.partition(":")
            if not alt.strip():
                self.errors.add(where, f"image {ref} has no alt text")
            if kind == "item":
                mod, name = self.full_id(rest).split(":", 1)
                src = self.picture("item", f"{mod}/{name}", where)
            elif kind in ("scene", "screen"):
                src = self.picture(kind, rest, where)
            else:
                self.errors.add(where, f"image must be item:, scene: or screen:, not {ref}")
                src = None
            picture = self.img(page, src, alt, kind)
            if src is not None and kind != "item":
                picture = f'<a href="{esc(self.rel(page, src))}">{picture}</a>'
            if not figure:
                return picture
            text = f"<figcaption>{esc(caption)}</figcaption>" if caption else ""
            return f"<figure>{picture}{text}</figure>"

        def item(ref: str) -> str:
            full = self.full_id(ref)
            if mentions is not None and full.startswith("trunkline:"):
                mentions.add(full.split(":", 1)[1])
            return self.chip(page, full, where)

        return Markdown(link, image, item)

    def doc_page(self, path: str, where: str) -> str:
        clean = posixpath.normpath(path)
        if clean.startswith(("..", "contracts/", "/")) or not clean.endswith(".md") \
                or not (self.root / "docs" / clean).is_file() or not published(clean):
            self.errors.add(where, f"dead link: doc:{path}")
        elif clean not in self.docs_wanted:
            self.docs_wanted.append(clean)
        return "ref/" + clean[:-3].replace("/", "-") + ".html"

    # ---- shell

    def shell(self, page: str, title: str, body: str, current: str = "") -> str:
        def nav(target, label):
            mark = ' aria-current="page"' if current == target else ""
            return f'<a href="{esc(self.rel(page, target))}"{mark}>{label}</a>'
        api = nav("api/index.html", "API") if (self.root / "docs/api").is_dir() else ""
        root = self.rel(page, "index.html")[:-len("index.html")]
        version = esc(self.facts.props.get("mod_version", ""))
        minecraft = esc(self.facts.props.get("minecraft_version", ""))
        # The mod's own website and this wiki's address, both optional (gradle.properties).
        site_url = self.facts.props.get("site_url", "").strip()
        site_link = f'<a href="{esc(site_url)}">Trunkline</a>' if site_url else ""
        wiki_url = self.facts.props.get("wiki_url", "").strip().rstrip("/")
        head = ""
        if wiki_url and page == "404.html":
            # Served for any missing address, at any depth.
            head = f'\n<base href="{esc(wiki_url)}/">'
        elif wiki_url:
            path = address(page)
            head = f'\n<link rel="canonical" href="{esc(wiki_url)}/{esc(path)}">'
        logo = {key: f"assets/{name}" for key, name in LOGO.items() if (self.root / "art/logo" / name).is_file()}
        if "favicon" in logo:
            head += f'\n<link rel="icon" href="{root}{logo["favicon"]}">'
        if "share" in logo:
            # Shared links need a full address; without one only a viewer of the folder itself sees the picture.
            share = f"{wiki_url}/{logo['share']}" if wiki_url else root + logo["share"]
            head += (f'\n<meta property="og:title" content="{esc(title)} - Trunkline wiki">'
                     f'\n<meta property="og:image" content="{esc(share)}">'
                     '\n<meta name="twitter:card" content="summary_large_image">')
        mark = f'<img src="{root}{logo["mark"]}" alt="" width="32" height="32">' if "mark" in logo else ""
        return f"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">{head}
<title>{esc(title)} - Trunkline wiki</title>
<link rel="stylesheet" href="{root}assets/style.css">
<script src="{root}assets/site.js"></script>
</head>
<body data-root="{root}">
<a class="skip" href="#main">Skip to the page</a>
<header>
<a class="brand" href="{esc(self.rel(page, 'index.html'))}">{mark}Trunkline <span>wiki</span></a>
<nav aria-label="Main">{site_link}{nav('index.html', 'Home')}{nav('items/index.html', 'Items')}{nav('guides/index.html', 'Guides')}{api}</nav>
<form class="search" role="search" onsubmit="return false">
<label for="q">Search</label>
<input id="q" type="search" autocomplete="off" placeholder="router, fax, website" aria-controls="results">
<button type="button" id="theme" hidden>Light or dark</button>
<p id="count" class="vh" aria-live="polite"></p>
<ul id="results" hidden></ul>
</form>
</header>
<main id="main" tabindex="-1">
{body}
</main>
<footer><p>Trunkline {version} for Minecraft {minecraft}. Alpha. This site works without a connection.</p></footer>
<script src="{root}assets/search-index.js"></script>
<script src="{root}assets/search.js"></script>
</body>
</html>
"""

    def add_page(self, page: str, title: str, body: str, current: str = ""):
        self.pages[page] = self.shell(page, title, body, current)
        self.anchors[page] = set(re.findall(r'\sid="([^"]+)"', self.pages[page]))

    def index_entry(self, page: str, title: str, kind: str, summary: str, words: str):
        # A search hit is shown as plain text: no code marks, and a link is only its words.
        summary = re.sub(r"\[([^\]]*)\]\([^)]*\)", r"\1", summary).replace("`", "")
        words = re.sub(r"\[([^\]]*)\]\([^)]*\)", r"\1", words)
        words = " ".join(re.sub(r"[^\w:.]+", " ", words.lower()).split())
        self.search.append({"t": title, "u": page, "k": kind, "s": summary, "x": words})

    # ---- crafting

    def grid(self, page: str, where: str, recipe: dict, caption: str, note: str = "") -> str:
        grid, result, count = recipe["grid"], recipe["result"], recipe.get("count", 1)
        rows, words = [], []
        for row, label in enumerate(("Top row", "Middle row", "Bottom row")):
            cells, names = [], []
            for full in grid[row * 3:row * 3 + 3]:
                if full is None:
                    names.append("empty")
                    cells.append('<td><span class="vh">empty</span></td>')
                    continue
                name = self.name_of(full, where)
                names.append(name)
                inner = self.icon(page, full, where, alt=name, title=name)
                if full.startswith("trunkline:") and full != recipe.get("self"):
                    inner = self.anchor(page, where, f"items/{full.split(':')[1]}.html", inner)
                cells.append(f'<td data-name="{esc(name)}">{inner}</td>')
            rows.append(f"<tr>{''.join(cells)}</tr>")
            words.append(f"<li>{label}: {esc(', '.join(names))}.</li>")
        if recipe["shapeless"]:
            used = [g for g in grid if g]
            words = [f"<li>{used.count(g)} &times; {esc(self.name_of(g, where))}</li>" for g in dict.fromkeys(used)]
        output = self.name_of(result, where)
        # An item crafted alone needs no words about places, counts or a list of one.
        alone = result == recipe.get("self") and sum(1 for g in grid if g) == 1
        many = f'<span class="count">&times; {count}</span>' if count > 1 else ""
        mark = '<p class="shapeless">Shapeless: put the things in any places.</p>' if recipe["shapeless"] else ""
        extra = f"<p>{note}</p>" if note else ""
        listed = "" if alone else f'{mark}<p>Makes {count} {esc(output)}.</p><ul class="text-recipe">{"".join(words)}</ul>'
        return (f'<div class="recipe"><div class="craft"><table class="grid"><caption>{esc(caption)}</caption>'
                f'<tbody>{"".join(rows)}</tbody></table><span class="arrow" aria-hidden="true">&rarr;</span>'
                f'<div class="result" title="{esc(output)}">{self.icon(page, result, where, alt=output)}{many}</div></div>'
                f"{listed}{extra}</div>")

    def crafting_section(self, page: str, where: str, name: str, meta: dict, written: bool = True) -> str:
        full = f"trunkline:{name}"
        made = [r for r in self.facts.recipes if r["result"] == full]
        reason = meta.get("no-recipe", "")
        if not made and not reason and written:  # an unwritten page cannot give its reason
            self.errors.add(where, "no recipe in the data and no 'no-recipe:' reason")
        if made and reason:
            self.errors.add(where, "has 'no-recipe:' but the data has a recipe for it")
        parts = ['<h2 id="crafting">Crafting</h2>']
        parts += [self.grid(page, where, r, "Crafting grid") for r in made]
        if reason:
            parts.append(f"<p>No crafting recipe. {esc(reason)}</p>")
        if "clear_device" in self.facts.special and self.facts.keeps_settings(name):
            parts.append('<h3 id="clearing">Clearing it</h3>')
            parts.append(self.grid(
                page, where, {"result": full, "self": full, "shapeless": True, "grid": [full] + [None] * 8},
                "Craft it alone to clear its settings",
                "Gives a blank one. It does not work while things are inside: place it and empty it first."))
        if "fax_copy" in self.facts.special and name == "fax_page":
            parts.append('<h3 id="copying">Copying a page</h3>')
            parts.append(self.grid(
                page, where,
                {"result": full, "self": full, "shapeless": True,
                 "grid": [full, "minecraft:paper", "minecraft:black_dye"] + [None] * 6},
                "Copy a fax page", "Any dye works. The page you copy stays with you."))
        return "\n".join(parts)

    def facts_box(self, name: str) -> str:
        f = self.facts
        rows = [("Kind", "Block" if name in f.blocks else "Item"), ("Id", f"<code>trunkline:{name}</code>")]
        if name in f.blocks:
            rows.append(("Mine with", "Pickaxe" if name in f.pickaxe else "Anything, by hand is fine"))
            if name in f.self_drop:
                rows.append(("When broken", "Drops itself and keeps its settings" if f.keeps_settings(name)
                             else "Drops itself"))
            wrench = ["Sneak and use picks it up."]
            if name == "access_point":
                wrench.insert(0, "Use moves it to another side of the block.")
            elif name in f.turns:
                wrench.insert(0, "Use turns it.")
            rows.append(("With a wrench", " ".join(wrench)))
            if name == "pickup_locker":  # LockerBlock.getDestroyProgress
                rows.append(("Who can break it", "Only the player who placed it, or an operator. Creative mode can break it too."))
        if name in f.upgrades:
            rows.append(("Upgrade for", " and ".join(
                "pocket computers" if k == "pocket" else "turtles" for k in f.upgrades[name])))
        tags = [f.lang.get(f"tag.item.trunkline.{tag}", tag.replace("_", " ").title())
                for tag, values in f.tags.items() if name in values]
        if tags:
            rows.append(("Tags", esc(", ".join(tags))))
        if name in f.peripherals:
            rows.append(("Peripheral", f"<code>{f.peripherals[name][0]}</code>"))
        body = "".join(f'<tr><th scope="row">{k}</th><td>{v}</td></tr>' for k, v in rows)
        return f'<table class="facts"><caption class="vh">Facts</caption><tbody>{body}</tbody></table>'

    # ---- pages

    def check_lua(self, where: str, blocks: list[str]):
        types = {kind: set(methods) for kind, methods in self.facts.peripherals.values()}
        for code in blocks:
            for var, kind in re.findall(r'(\w+)\s*=\s*peripheral\.(?:find|wrap)\(\s*["\'](trunkline_\w+)', code):
                if kind not in types:
                    self.errors.add(where, f"Lua example: no peripheral type {kind}")
                    continue
                for method in re.findall(rf"(?<![\w.]){var}[.:](\w+)\s*\(", code):
                    if method not in types[kind]:
                        self.errors.add(where, f"Lua example: {kind} has no method {method}")

    def mcp_address(self) -> str:
        """The documentation server for coding assistants, from mcp_url; empty when there is none."""
        url = self.facts.props.get("mcp_url", "").strip().rstrip("/")
        return f"{url}/mcp" if url else ""

    def with_mcp(self, text: str) -> str:
        """<!-- mcp -->...<!-- /mcp --> is left out without a server; MCP_URL is its address."""
        url = self.mcp_address()
        if not url:
            return re.sub(r"(?s)<!-- mcp -->.*?<!-- /mcp -->\n?", "", text)
        return re.sub(r"<!-- /?mcp -->\n?", "", text).replace("MCP_URL", url)

    def read_guides(self):
        for path in sorted((self.wiki / "guides").glob("*.md")):
            where = f"wiki/guides/{path.name}"
            found = re.fullmatch(r"(\d\d)-([a-z0-9-]+)\.md", path.name)
            if not found or found[2] == "index":
                self.errors.add(where, "guide files are named NN-name.md")
                continue
            text = self.with_mcp(edit(path.read_text(encoding="utf-8"), self.extras))
            if not text.strip():
                continue  # a page which is about the extras only
            meta, body = front_matter(text, where, "guide", self.errors)
            for key in ("title", "purpose"):
                if not meta.get(key):
                    self.errors.add(where, f"no {key}")
            self.guides[found[2]] = {"meta": meta, "body": body, "where": where}
        for name, guide in self.guides.items():
            group = guide["meta"].get("group", "Help")
            if group not in GUIDE_GROUPS:
                self.errors.add(guide["where"], f"group must be one of: {', '.join(GUIDE_GROUPS)}")
                group = "Help"
            guide["group"] = group
        # The order of the site: by group, then as numbered.
        self.guides = dict(sorted(self.guides.items(), key=lambda each: GUIDE_GROUPS.index(each[1]["group"])))

    def guide_pages(self):
        names = list(self.guides)
        for index, name in enumerate(names):
            guide = self.guides[name]
            page, where, meta = f"guides/{name}.html", guide["where"], guide["meta"]
            mentions: set[str] = set()
            md = self.markdown(page, where, mentions)
            content = md.render(guide["body"])
            if not md.ordered:
                self.errors.add(where, "a guide needs numbered steps")
            if not md.images:
                self.errors.add(where, "a guide needs at least one picture")
            self.check_lua(where, md.lua)
            title = meta.get("title", name)
            for item in mentions:
                self.used_in_guides.setdefault(item, []).append(name)
            contents = "".join(f'<li>{self.anchor(page, where, "#" + a, md.inline(t))}</li>'
                               for level, a, t in md.headings if level == 2)
            toc = f'<nav class="toc" aria-label="On this page"><ul>{contents}</ul></nav>' if contents else ""
            turn = []
            if index:
                other = names[index - 1]
                turn.append(self.anchor(page, where, f"guides/{other}.html",
                                        "Previous: " + esc(self.guides[other]["meta"].get("title", other))))
            if index + 1 < len(names):
                other = names[index + 1]
                turn.append(self.anchor(page, where, f"guides/{other}.html",
                                        "Next: " + esc(self.guides[other]["meta"].get("title", other))))
            group = self.anchor(page, where, f"guides/index.html#{slug(guide['group'])}", esc(guide["group"]))
            body = (f'<article class="guide"><p class="crumb">{group}</p><h1>{esc(title)}</h1>'
                    f'<p class="lead">{esc(meta.get("purpose", ""))}</p>'
                    f'{toc}{content}<p class="turn">{" ".join(turn)}</p></article>')
            self.add_page(page, title, body)
            self.index_entry(page, title, "Guide", meta.get("purpose", ""),
                             f'{title} {meta.get("keywords", "")} {guide["body"]}')

    def item_pages(self):
        folder = self.wiki / "items"
        for path in sorted(folder.glob("*.md")):
            if path.stem not in self.facts.items:
                self.errors.add(f"wiki/items/{path.name}", "the mod has no such item")
        for name in self.facts.items:
            where = f"wiki/items/{name}.md"
            path = folder / f"{name}.md"
            page = f"items/{name}.html"
            title = self.facts.lang_name(name) or name
            if path.is_file():
                meta, text = front_matter(edit(path.read_text(encoding="utf-8"), self.extras), where, "item",
                                          self.errors)
                if not meta.get("purpose"):
                    self.errors.add(where, "no purpose")
                if meta.get("group") not in dict(GROUPS):
                    self.errors.add(where, f"group must be one of {', '.join(k for k, _ in GROUPS)}")
                if not re.search(r"^## How to use\s*$", text, re.M):
                    self.errors.add(where, "no '## How to use' section")
            else:
                if self.allow_missing_pages:
                    self.missing_pages.append(f"items/{name}.md")
                else:
                    self.errors.add(where, f"no page for {title}")
                meta, text = {}, ""
            self.item_meta[name] = meta
            md = self.markdown(page, where)
            content = md.render(text)
            self.check_lua(where, md.lua)
            picture = self.img(page, self.picture("item", f"trunkline/{name}", where), title, "hero")
            parts = [f'<article class="item"><div class="top">{picture}<div><h1>{esc(title)}</h1>'
                     f'<p class="lead">{esc(meta.get("purpose", ""))}</p></div></div>',
                     self.facts_box(name), self.crafting_section(page, where, name, meta, path.is_file())]
            used = [r for r in self.facts.recipes if f"trunkline:{name}" in r["grid"]]
            if used:
                results = "".join(f"<li>{self.chip(page, r['result'], where)}</li>" for r in used)
                parts.append(f'<h2 id="used-in">Used to make</h2><ul class="chips">{results}</ul>')
            parts.append(content)
            if name in self.facts.peripherals:
                kind, methods = self.facts.peripherals[name]
                listed = "".join(f"<li><code>{esc(m)}</code></li>" for m in sorted(methods))
                reference = self.anchor(page, where, self.doc_page("LUA_API.md", where), "Lua reference")
                parts.append(f'<details><summary>All {len(methods)} calls of <code>{kind}</code></summary>'
                             f'<ul class="calls">{listed}</ul><p>What they take and return: {reference}.</p></details>')
            guides = self.used_in_guides.get(name, [])
            if guides:
                listed = "".join("<li>" + self.anchor(page, where, f"guides/{g}.html",
                                 esc(self.guides[g]["meta"].get("title", g))) + "</li>" for g in guides)
                parts.append(f'<h2 id="guides">Guides which use it</h2><ul>{listed}</ul>')
            parts.append("</article>")
            self.add_page(page, title, "\n".join(parts))
            self.index_entry(page, title, "Item", meta.get("purpose", ""),
                             f'{title} {name} {meta.get("keywords", "")} {text}')

    def cards(self, page: str, names: list[str]) -> str:
        out = []
        for name in names:
            title = self.facts.lang_name(name) or name
            inner = (f'{self.icon(page, "trunkline:" + name, "wiki/items")}<span><strong>{esc(title)}</strong>'
                     f'<small>{esc(self.item_meta.get(name, {}).get("purpose", ""))}</small></span>')
            out.append(f'<li>{self.anchor(page, "items list", f"items/{name}.html", inner)}</li>')
        return f'<ul class="cards">{"".join(out)}</ul>'

    def grouped(self, page: str, level: int) -> str:
        out = []
        def group(name):
            found = self.item_meta.get(name, {}).get("group")
            return found if found in dict(GROUPS) else ""

        for key, title in GROUPS + [("", "Other")]:
            names = [n for n in self.facts.items if group(n) == key]
            if names:
                out.append(f'<h{level} id="{slug(title)}">{title}</h{level}>{self.cards(page, names)}')
        return "".join(out)

    def guide_list(self, page: str, level: int) -> str:
        if not self.guides:
            return "<p>No guides yet.</p>"
        out = []
        for group in GUIDE_GROUPS:
            items = "".join(
                "<li>" + self.anchor(page, "guides list", f"guides/{n}.html", esc(g["meta"].get("title", n)))
                + f' <span>{esc(g["meta"].get("purpose", ""))}</span></li>'
                for n, g in self.guides.items() if g["group"] == group)
            if items:
                out.append(f'<h{level} id="{slug(group)}">{group}</h{level}><ul class="guides">{items}</ul>')
        return "".join(out)

    def front_page(self) -> str:
        page = "index.html"
        out = ['<div class="front"><h1>Trunkline wiki</h1><p class="lead">Trunkline is a CC: Tweaked add-on which adds the internet to '
               "Minecraft: domains, websites, https, providers and phones, all run by players on their computers. "
               "It is an internet inside the game world, not a connection to the real one.</p>"]
        # The town at dusk once it is taken, until then the first network seen from above.
        scene = "site-town-dusk"
        if ("scene", scene) not in self.pictures or not (self.wiki / f"images/scene/{scene}.png").is_file():
            scene = "first-network-layout"
        if ("scene", scene) in self.pictures:
            alt = "A town street at dusk with cables and a radio tower" if scene == "site-town-dusk" else "A first network seen from above"
            out.append(self.img(page, self.picture("scene", scene, "front page"), alt, "banner"))
        out.append('<div class="groups">')
        for group in GUIDE_GROUPS:
            items = "".join(
                "<li>" + self.anchor(page, "front page", f"guides/{n}.html", esc(g["meta"].get("title", n)))
                + f'<span>{esc(g["meta"].get("purpose", ""))}</span></li>'
                for n, g in self.guides.items() if g["group"] == group)
            if items:
                first = ' class="first"' if group == GUIDE_GROUPS[0] else ""
                title = "Start here" if first else group
                out.append(f'<section{first}><h2 id="{slug(group)}">{title}</h2><ul>{items}</ul></section>')
        out.append('</div><p>' + self.anchor(page, "front page", "items/index.html", "Blocks and items")
                   + ": what each does and how to craft it.</p>")
        if (self.root / "docs/api").is_dir():
            out.append("<p>" + self.anchor(page, "front page", "api/index.html", "API") + ": every Lua function.</p>")
            if self.extras and (self.root / "docs/api/generated/trunkline-lua-types.zip").is_file():
                out.append('<p><a href="downloads/trunkline-lua-types.zip" download>VS Code library</a>: '
                           "completion and help while you write.</p>")
        if self.mcp_address() and "programs" in self.guides:
            out.append("<p>" + self.anchor(page, "front page", "guides/programs.html#coding-assistants",
                                           "Coding assistants") + ": let yours look up the real functions.</p>")
        out.append("</div>")
        return "".join(out)

    def overview_pages(self):
        self.add_page("index.html", "Home", self.front_page(), "index.html")
        self.add_page("items/index.html", "Items",
                      f"<h1>Blocks and items</h1>{self.grouped('items/index.html', 2)}", "items/index.html")
        self.add_page("guides/index.html", "Guides",
                      f"<h1>Guides</h1>{self.guide_list('guides/index.html', 2)}", "guides/index.html")

    def not_found_page(self):
        body = ('<h1>Page not found</h1><p>There is no page at this address. Use the search box above, or go to '
                f'the {self.anchor("404.html", "404 page", "index.html", "front page")}.</p>')
        self.add_page("404.html", "Page not found", body)

    def sitemap(self):
        wiki_url = self.facts.props.get("wiki_url", "").strip().rstrip("/")
        if not wiki_url:
            return
        urls = "".join(f"<url><loc>{esc(wiki_url)}/{esc(address(page))}</loc></url>\n"
                       for page in sorted(self.pages) if page.endswith(".html") and page != "404.html")
        self.pages["sitemap.xml"] = ('<?xml version="1.0" encoding="UTF-8"?>\n'
                                     f'<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n{urls}</urlset>\n')

    def api_download(self):
        """The VS Code library, offered on the API page."""
        source = self.root / "docs/api/generated/trunkline-lua-types.zip"
        page = "api/index.html"
        if not self.extras or not source.is_file() or page not in self.pages:
            return
        self.copies["downloads/trunkline-lua-types.zip"] = source
        how = ""
        if "programs" in self.guides:
            how = " " + self.anchor(page, "api page", "guides/programs.html", "How to use it") + "."
        note = ('<p class="note">Writing in VS Code? <a href="../downloads/trunkline-lua-types.zip" download>'
                f"Download the library zip</a> for completion and help while you type.{how}</p>")
        self.pages[page] = self.pages[page].replace("</h1>", "</h1>" + note, 1)

    def doc_markdown(self, page: str, path: str) -> Markdown:
        """Markdown of the file docs/<path> shown as `page`: its links are relative to the file."""
        def link(href, label):
            if re.match(r"(https?|mailto):", href):
                return f'<a class="out" href="{esc(href)}" rel="noreferrer">{label}</a>'
            target, hash_, fragment = href.partition("#")
            if not target:
                return self.anchor(page, f"docs/{path}", href, label)
            clean = posixpath.normpath(posixpath.join(posixpath.dirname(path), target))
            if clean.startswith(("..", "contracts/", "showcase/")) or not clean.endswith(".md") \
                    or not (self.root / "docs" / clean).is_file():
                return label  # outside the manual
            if not published(clean):
                return label  # stays in the repository
            other = self.doc_page(clean, f"docs/{path}")
            return f'<a href="{esc(self.rel(page, other) + hash_ + fragment)}">{label}</a>'

        return Markdown(link, lambda alt, ref, cap, figure: f"<p><em>{esc(alt)}</em></p>",
                        lambda ref: esc(f"[[{ref}]]"))

    def doc_pages(self):
        done = 0
        while done < len(self.docs_wanted):
            path = self.docs_wanted[done]
            done += 1
            page = "ref/" + path[:-3].replace("/", "-") + ".html"
            source = edit((self.root / "docs" / path).read_text(encoding="utf-8"), self.extras)

            md = self.doc_markdown(page, path)
            content = md.render(source)
            found = re.search(r"^# +(.+)$", source, re.M)
            title = found[1].strip() if found else path
            if found:
                content = re.sub(r"<h2 id=", "<h1 id=", content, count=1)
                content = re.sub(r"</h2>", "</h1>", content, count=1)
            note = '<p class="note">From the reference manual. It goes into more detail than the wiki.</p>'
            self.add_page(page, title, f'<article class="ref">{note}{content}</article>')
            self.index_entry(page, title, "Reference", "Reference manual",
                             " ".join(t for _, _, t in md.headings))

    def check_links(self):
        for where, page, href in self.links:
            target, _, fragment = href.partition("#")
            target = posixpath.normpath(posixpath.join(posixpath.dirname(page), target)) if target else page
            if target not in self.pages:
                guide = re.fullmatch(r"guides/([a-z0-9-]+)\.html", target)
                if guide and self.allow_missing_pages:
                    self.missing_pages.append(f"guides/NN-{guide[1]}.md")
                else:
                    self.errors.add(where, f"dead link to {target}")
            elif fragment and fragment not in self.anchors[target]:
                self.errors.add(where, f"dead link: {target} has no heading #{fragment}")

    def pending_code(self):
        """scripts/pastebin.py docs puts the examples' Pastebin code into the sources once they are uploaded: until
        then the placeholder is marked, so that nobody takes it for a code."""
        note = "The example programs cannot be downloaded yet."
        mark = f'<span class="pending" title="{note}" tabindex="0">TRUNKLINE_CODE</span>'
        for page, text in self.pages.items():
            if "TRUNKLINE_CODE" not in text:
                continue
            if page.endswith(".html"):
                head, body = text.split("<main", 1)
                body = body.replace("TRUNKLINE_CODE", mark).replace("</h1>", f'</h1>\n<p class="note">{note}</p>', 1)
                self.pages[page] = head + "<main" + body
        if "llms.txt" in self.pages and any('class="pending"' in t for t in self.pages.values()):
            self.pages["llms.txt"] += f"\nIn the wiki, TRUNKLINE_CODE is not a Pastebin code. {note}\n"

    def download_links(self):
        """With released=true: the download on the front page and on the install page."""
        release = downloads(self.facts.props)
        if not release:
            return

        def out(url, label):
            return f'<a class="out" href="{esc(url)}" rel="noreferrer">{label}</a>'

        if release["curseforge"]:
            main = " ".join(out(url, f"Download for {loader} on CurseForge")
                            for loader, url in release["curseforge"].items())
            rest = " Or the jar from GitHub: " + ", ".join(
                out(url, loader) for loader, url in release["jars"].items()) + "."
        else:
            main, rest = " ".join(out(url, f"Download for {loader}")
                                  for loader, url in release["jars"].items()), ""
        block = (f'<div class="get"><p class="ways">{main}</p><p>{esc(release["version"])} for Minecraft '
                 f'{esc(release["minecraft"])}. {release["stage"]}: back up your world.{rest} '
                 f'{out(release["releases"], "All releases")}, {out(release["source"], "source")}.</p></div>')
        for page in ("index.html", "guides/install.html"):
            if page in self.pages:
                self.pages[page] = self.pages[page].replace("</h1>", "</h1>\n" + block, 1)

    def build(self):
        self.read_guides()
        self.guide_pages()  # first: item pages list the guides which mention them
        self.item_pages()
        self.overview_pages()
        self.doc_pages()
        if (self.root / "docs/api").is_dir():
            import api_reference  # the reference pages, from docs/api/*.lua
            api_reference.add_pages(self)
            self.api_download()
        self.not_found_page()
        self.download_links()
        self.pending_code()
        self.check_links()
        self.sitemap()
        for name in LOGO.values():
            if (self.root / "art/logo" / name).is_file():
                self.copies[f"assets/{name}"] = self.root / "art/logo" / name
        theme = self.wiki / "theme"
        for name in ("style.css", "site.js", "search.js"):
            if (theme / name).is_file():
                self.copies[f"assets/{name}"] = theme / name
            else:
                self.errors.add(f"wiki/theme/{name}", "missing")
        index = json.dumps(self.search, ensure_ascii=False).replace("</", "<\\/")
        self.pages["assets/search-index.js"] = f"window.WIKI_INDEX = {index};\n"
        if not self.extras:
            for path, text in [*self.pages.items(), *((copy, "") for copy in self.copies)]:
                found = EXTRAS_WORDS.search(path) or EXTRAS_WORDS.search(text)
                if found:
                    self.errors.add(path, f"names what is not released: {found[0]}")
        for path, text in self.pages.items():
            if re.search(r"/(Users|home)/\w|[A-Za-z]:\\Users\\", text):
                self.errors.add(path, "holds a local file path")
        if self.missing and not self.allow_missing:
            for picture in self.missing:
                self.errors.add(f"wiki/{picture}", "picture is missing")
        self.errors[:] = dict.fromkeys(self.errors)
        self.missing_pages = list(dict.fromkeys(self.missing_pages))
        return not self.errors

    def write(self, out: Path):
        if out.exists():
            if any(out.iterdir()) and not (out / MARKER).is_file():
                raise SystemExit(f"{out} is not empty and was not made by this script; choose another --out")
            shutil.rmtree(out)
        out.mkdir(parents=True)
        (out / MARKER).write_text("made by scripts/wiki.py; safe to delete\n")
        for path, text in self.pages.items():
            target = out / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(text, encoding="utf-8")
        for path, source in self.copies.items():
            target = out / path
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source, target)


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--check", action="store_true", help="check only, write nothing")
    parser.add_argument("--allow-missing-pictures", action="store_true", help="work in progress only")
    parser.add_argument("--allow-missing-pages", action="store_true", help="work in progress only")
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parent.parent)
    parser.add_argument("--out", type=Path, help="default: build/wiki")
    parser.add_argument("--extras", action=argparse.BooleanOptionalAction,
                        help="build with or without the examples and libraries (default: 'extras' of gradle.properties)")
    args = parser.parse_args(argv)
    site = Site(args.root, args.allow_missing_pictures, args.allow_missing_pages)
    ok = site.build()
    if site.missing_pages:
        print(f"{len(site.missing_pages)} pages not written:")
        for page in site.missing_pages:
            print(f"  wiki/{page}")
    if site.missing:
        print(f"{len(site.missing)} pictures missing:")
        for picture in site.missing:
            print(f"  wiki/{picture}")
    if not ok:
        print(f"{len(site.errors)} problems:", file=sys.stderr)
        for error in site.errors:
            print(f"  {error}", file=sys.stderr)
        return 1
    if args.check:
        print("wiki check passed")
        return 0
    out = args.out or args.root / "build/wiki"
    site.write(out)
    print(f"wrote {len(site.pages)} files and {len(site.copies)} copies to {os.path.relpath(out)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
