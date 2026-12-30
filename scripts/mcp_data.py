#!/usr/bin/env python3
"""Makes the data of the documentation server (deploy/mcp) from the built wiki.

Run scripts/wiki.py first. Every page of build/wiki becomes Markdown, and the functions come from its api.json, so
the server and the wiki say the same. Writes build/mcp/data.json. Python standard library only.
"""
from __future__ import annotations

import argparse
import json
import posixpath
import re
import sys
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import urlsplit

sys.path.insert(0, str(Path(__file__).resolve().parent))
import api_reference  # noqa: E402
import wiki  # noqa: E402

VOID = {"area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "source", "track", "wbr"}
# Parts of a page which only help a person looking at it.
SKIP_CLASSES = {"toc", "to-list", "craft", "crumb", "turn", "vh", "missing"}
KINDS = {"guides": "guide", "items": "item", "api": "api", "ref": "reference"}


class Node:
    def __init__(self, tag: str, attrs: dict):
        self.tag, self.attrs, self.children = tag, attrs, []

    def text(self) -> str:
        return "".join(c if isinstance(c, str) else c.text() for c in self.children)

    def find(self, test):
        for child in self.children:
            if not isinstance(child, str):
                if test(child):
                    return child
                if (found := child.find(test)) is not None:
                    return found
        return None


class Tree(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.root = Node("", {})
        self.stack = [self.root]

    def handle_starttag(self, tag, attrs):
        node = Node(tag, {k: v or "" for k, v in attrs})
        self.stack[-1].children.append(node)
        if tag not in VOID:
            self.stack.append(node)

    def handle_endtag(self, tag):
        for i in range(len(self.stack) - 1, 0, -1):
            if self.stack[i].tag == tag:
                del self.stack[i:]
                return

    def handle_data(self, data):
        self.stack[-1].children.append(data)


class Markdown:
    """The <main> of one wiki page as Markdown, with the places of its headings."""

    def __init__(self, page: str, wiki_url: str):
        self.page, self.wiki_url = page, wiki_url
        self.blocks: list[str] = []
        self.headings: list[tuple[str, int, int]] = []  # id, level, index of its block

    def link(self, href: str) -> str:
        if re.match(r"[a-z]+:", href):
            return href
        target, hash_, fragment = href.partition("#")
        path = posixpath.normpath(posixpath.join(posixpath.dirname(self.page), target)) if target else self.page
        return f"{self.wiki_url}/{wiki.address(path)}{hash_}{fragment}"

    @staticmethod
    def skipped(node: Node) -> bool:
        return node.tag in ("script", "style", "img", "button", "form") or \
            bool(SKIP_CLASSES & set(node.attrs.get("class", "").split()))

    def inline(self, node) -> str:
        if isinstance(node, str):
            return re.sub(r"\s+", " ", node)
        if self.skipped(node):
            return ""
        if node.tag == "code":
            return f"`{node.text()}`" if node.text() else ""
        inner = self.join(node.children)
        if node.tag == "small":
            return f": {inner.strip()}"
        if node.tag == "a":
            href = node.attrs.get("href", "")
            return f"[{inner.strip()}]({self.link(href)})" if inner.strip() and href else inner
        if node.tag in ("strong", "b") and inner.strip():
            return f"**{inner.strip()}**"
        if node.tag == "br":
            return "\n"
        if node.tag == "span" and "badge" in node.attrs.get("class", ""):
            return f"[{inner}] "
        if node.tag == "span" and "type" in node.attrs.get("class", ""):
            return f"({inner})"
        return inner

    def join(self, children: list) -> str:
        out, previous = "", None
        for child in children:
            # The cards and lists of the wiki put a link and its purpose side by side, with only style between.
            if isinstance(previous, Node) and previous.tag == "a" and isinstance(child, Node) \
                    and child.tag == "span" and not child.attrs:
                out += ": "
            out += self.inline(child)
            previous = child
        return out

    def line(self, node: Node) -> str:
        return re.sub(r" +", " ", self.join(node.children)).strip()

    def emit(self, text: str):
        if text.strip():
            self.blocks.append(text.rstrip())

    INLINE = {"a", "code", "strong", "b", "em", "i", "span", "br", "img"}

    def block(self, node: Node):
        """The children of a node: runs of words become paragraphs, other elements their own blocks."""
        run: list = []

        def flush():
            self.emit(re.sub(r" +", " ", self.join(run)).strip())
            run.clear()

        for child in node.children:
            if isinstance(child, str) or child.tag in self.INLINE:
                run.append(child)
                continue
            flush()
            if not self.skipped(child):
                self.element(child)
        flush()

    def element(self, node: Node):
        tag = node.tag
        if re.fullmatch(r"h[1-6]", tag):
            if "id" in node.attrs:
                self.headings.append((node.attrs["id"], int(tag[1]), len(self.blocks)))
            self.emit("#" * int(tag[1]) + " " + self.line(node))
        elif tag in ("p", "figcaption", "summary", "caption"):
            self.emit(self.line(node))
        elif tag == "pre":
            self.emit("```lua\n" + node.text().strip("\n") + "\n```")
        elif tag in ("ul", "ol"):
            self.emit("\n".join(self.items(node, "")))
        elif tag == "table":
            self.table(node)
        elif tag == "dl":
            self.definitions(node)
        else:
            self.block(node)

    def items(self, node: Node, indent: str) -> list[str]:
        out, number = [], 0
        for child in node.children:
            if isinstance(child, str) or child.tag != "li":
                continue
            number += 1
            mark = f"{number}." if node.tag == "ol" else "-"
            inner = Markdown(self.page, self.wiki_url)
            nested = [c for c in child.children if not isinstance(c, str) and c.tag in ("ul", "ol")]
            rest = Node("li", {})
            rest.children = [c for c in child.children if c not in nested]
            inner.block(rest)
            text = "\n".join(inner.blocks).replace("\n", "\n" + indent + " " * (len(mark) + 1))
            out.append(f"{indent}{mark} {text}")
            for sub in nested:
                out += self.items(sub, indent + " " * (len(mark) + 1))
        return out

    def table(self, node: Node):
        rows = []

        def walk(part: Node):
            for child in part.children:
                if isinstance(child, str) or self.skipped(child):
                    continue
                if child.tag == "tr":
                    rows.append([self.line(c).replace("|", "\\|") for c in child.children
                                 if not isinstance(c, str) and c.tag in ("td", "th")])
                else:
                    walk(child)

        walk(node)
        if not rows:
            return
        head = node.find(lambda n: n.tag == "thead") is not None
        width = max(len(r) for r in rows)
        rows = [r + [""] * (width - len(r)) for r in rows]
        if not head:
            rows.insert(0, [""] * width)
        rows.insert(1, ["---"] * width)
        self.emit("\n".join("| " + " | ".join(r) + " |" for r in rows))

    def definitions(self, node: Node):
        out = []
        for child in node.children:
            if isinstance(child, str):
                continue
            if child.tag == "dt":
                out.append("- " + self.line(child))
            elif child.tag == "dd" and out:
                inner = Markdown(self.page, self.wiki_url)
                inner.block(child)
                if inner.blocks:
                    out[-1] += ": " + "\n".join(inner.blocks).replace("\n", "\n  ")
        self.emit("\n".join(out))


def convert(page: str, html: str, wiki_url: str) -> dict | None:
    """One page as the server holds it, or None for a page without a main part."""
    tree = Tree()
    tree.feed(html)
    main = tree.root.find(lambda n: n.tag == "main")
    if main is None:
        return None
    md = Markdown(page, wiki_url)
    md.block(main)
    heading = main.find(lambda n: n.tag == "h1")
    title = tree.root.find(lambda n: n.tag == "title")
    title = md.line(heading).replace("`", "") if heading is not None else \
        title.text().removesuffix(" - Trunkline wiki") if title is not None else page
    lead = main.find(lambda n: "lead" in n.attrs.get("class", "").split())
    text, starts = "", []
    for block in md.blocks:
        starts.append(len(text))
        text += block + "\n\n"
    text = text.rstrip() + "\n"
    anchors = {}
    for number, (ident, level, index) in enumerate(md.headings):
        end = next((starts[i] for _, other, i in md.headings[number + 1:] if other <= level), len(text))
        anchors[ident] = [starts[index], end, level, md.blocks[index].lstrip("# ").replace("`", "")]
    folder = page.split("/")[0] if "/" in page else ""
    return {"id": page.removesuffix(".html"), "kind": KINDS.get(folder, "page"), "title": title,
            "summary": md.line(lead) if lead is not None else "",
            "url": f"{wiki_url}/{wiki.address(page)}", "text": text, "anchors": anchors}


def api_data(api: dict) -> dict:
    """Functions, the classes they belong to and the modules, named as the reference pages name them."""
    modules, classes, functions = [], {}, []
    for entry in api["entries"]:
        page = api_reference.page_name(entry)
        title = api_reference.heading(entry)
        module = {"id": f"api/{page}", "name": title, "kind": entry["kind"], "summary": entry["summary"],
                  "classes": [c["name"] for c in entry["classes"]]}
        modules.append(module)
        for cls in entry["classes"]:
            classes[cls["name"]] = {"parents": cls["parents"], "module": title}
            for function in cls["functions"]:
                if function["private"]:
                    continue
                call = api_reference.call_name(entry, cls, function)
                functions.append({
                    "id": f"api/{page}#{call.replace(':', '.')}", "name": call, "class": cls["name"],
                    "module": title, "require": f"trunkline.{entry['name']}" if entry["kind"] == "module" else "",
                    "signature": api_reference.signature(entry, cls, function),
                    "description": function["description"],
                    "params": [{k: p[k] for k in ("name", "type", "optional", "doc")} for p in function["params"]],
                    "returns": [{k: r[k] for k in ("name", "type", "doc")} for r in function["returns"]],
                    "errors": function["fails"], "on": function["on"] or entry["on"], "waits": function["waits"],
                    "unstable": function["unstable"],
                    "examples": [e["code"] for e in function["examples"]]})
    return {"modules": modules, "classes": classes, "functions": functions, "errorCodes": api["errorCodes"]}


def build(wiki_dir: Path, props: dict) -> dict:
    wiki_url = props.get("wiki_url", "").strip().rstrip("/")
    if not wiki_url.startswith("https://"):
        raise SystemExit("set wiki_url (https://...) in gradle.properties: the server's links point there")
    if not (wiki_dir / "api.json").is_file():
        raise SystemExit(f"{wiki_dir} holds no built wiki; run scripts/wiki.py first")
    pages = []
    for path in sorted(wiki_dir.rglob("*.html")):
        page = path.relative_to(wiki_dir).as_posix()
        if page == "404.html":
            continue
        found = convert(page, path.read_text(encoding="utf-8"), wiki_url)
        if found:
            pages.append(found)
    data = {"version": props.get("mod_version", ""), "minecraft": props.get("minecraft_version", ""),
            "wikiUrl": wiki_url, "pages": pages,
            **api_data(json.loads((wiki_dir / "api.json").read_text(encoding="utf-8")))}
    by_id = {p["id"]: p for p in pages}
    for function in data["functions"]:
        page, _, anchor = function["id"].partition("#")
        if page not in by_id or anchor not in by_id[page]["anchors"]:
            raise SystemExit(f"api.json names {function['id']}, which the wiki pages do not have")
    return data


def properties(root: Path) -> dict:
    lines = (root / "gradle.properties").read_text(encoding="utf-8").splitlines()
    return dict(line.split("=", 1) for line in lines if "=" in line and not line.startswith("#"))


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parent.parent)
    parser.add_argument("--wiki", type=Path, help="the built wiki; default: build/wiki")
    parser.add_argument("--out", type=Path, help="default: build/mcp/data.json")
    parser.add_argument("--print-host", action="store_true", help="print the host name of mcp_url and stop")
    args = parser.parse_args(argv)
    props = properties(args.root)
    if args.print_host:
        print(urlsplit(props.get("mcp_url", "").strip()).hostname or "")
        return 0
    data = build(args.wiki or args.root / "build/wiki", props)
    out = args.out or args.root / "build/mcp/data.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    text = json.dumps(data, ensure_ascii=False, separators=(",", ":"))
    if re.search(r"/(Users|home)/\w|[A-Za-z]:\\\\Users\\\\", text):
        raise SystemExit("the data holds a local file path")
    out.write_text(text, encoding="utf-8")
    print(f"wrote {len(data['pages'])} pages and {len(data['functions'])} functions, "
          f"{len(text.encode()) / 1024:.0f} KiB")
    return 0


if __name__ == "__main__":
    sys.exit(main())
