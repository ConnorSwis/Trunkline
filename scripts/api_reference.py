#!/usr/bin/env python3
"""The API reference, made from the definition files docs/api/*.lua (LuaLS form; style: docs/api/STYLE.md).

Writes docs/api/generated/ (api.json, llms.txt, llms-full.txt, trunkline-lua-types.zip); the pages are part of
the site which scripts/wiki.py builds. The definitions of modules under examples/ (docs/api/examples) are not
part of the site: they are written to examples.json, only for ApiReferenceTest to compare them with the code. --check writes nothing and fails on a fault in the definitions or a stale
generated file; --release also wants the pending and todo lists empty. Python standard library only.
"""
from __future__ import annotations

import argparse
import fnmatch
import io
import json
import re
import sys
import zipfile
from pathlib import Path

API = "docs/api"
GENERATED = "docs/api/generated"
ROM_MODULES = "common/src/main/resources/data/computercraft/lua/rom/modules/main/trunkline"
JAVA_SOURCES = ("core/src/main/java", "common/src/main/java", "luabridge/src/main/java")
BUILTIN = {"any", "nil", "boolean", "number", "integer", "string", "table", "function", "thread", "userdata",
           "true", "false", "fun", "self"}
MAX_EXAMPLE = 15
LINE_WIDTH = 60  # an example line longer than this is counted: a narrow screen has to scroll for it
FOLD_LIST = 12  # a page's list of its contents with more links than this starts closed
KINDS = [("module", "Modules"), ("global", "Globals"), ("peripheral", "Peripherals"), ("events", "Events"),
         ("types", "Shared objects"), ("errors", "Error codes")]
# The download for editors: the files of PACK as they are, and under library/ the definitions.
PACK = "docs/api/pack"
VENDOR = "docs/api/vendor"  # third-party definitions, unchanged
ZIP_ROOT = "trunkline-lua-types/"


class Faults(list):
    def add(self, where, message):
        self.append(f"{where}: {message}")


# ---------------------------------------------------------------------------------------------------- types

def split_type(text: str) -> tuple[str, str]:
    """The type at the start of `text`, and what follows it. A type may hold spaces inside brackets or
    around `|`, `:` and `,`."""
    depth, quote, i = 0, "", 0
    while i < len(text):
        char = text[i]
        if quote:
            if char == quote:
                quote = ""
        elif char in "\"'":
            quote = char
        elif char in "([{<":
            depth += 1
        elif char in ")]}>":
            depth -= 1
        elif char.isspace() and depth <= 0:
            before, after = text[:i].rstrip(), text[i:].lstrip()
            if not (before.endswith(("|", ":", ",")) or after.startswith("|")):
                break
        i += 1
    return text[:i].strip(), text[i:].strip()


TYPE_NAME = re.compile(r"""("[^"]*"|'[^']*')|([A-Za-z_][\w]*(?:\??\s*:(?!:))?)((?:\.[\w]+)*)""")


def type_names(type_text: str) -> list[str]:
    """The names of types in a type expression: not strings, not parameter or field names."""
    out = []
    for quoted, head, tail in TYPE_NAME.findall(type_text):
        if quoted or head.endswith(":"):
            continue
        out.append(head + tail)
    return out


def nullable(type_text: str) -> bool:
    return type_text.endswith("?") or "nil" in type_text.split("|") or type_text == "any"


# ---------------------------------------------------------------------------------------------------- parser

TAG = re.compile(r"^@(\w+)\s*(.*)$")
FUNCTION = re.compile(r"^function\s+([A-Za-z_]\w*)\s*([.:])\s*(\w+)\s*\(([^)]*)\)\s*end\s*$")
BINDING = re.compile(r"^(?:local\s+)?([A-Za-z_]\w*)\s*=\s*\{\}\s*$")
# Lines of a description which carry data. They stay readable in an editor's hover text.
KEYS = ("Fails", "On", "Unstable", "Example", "No example", "Probe", "No probe", "From", "Kind")
KEY_LINE = re.compile(r"^(%s):\s*(.*)$" % "|".join(KEYS))


def table_literal(lines: list[str], i: int, first: str) -> tuple[str, int]:
    """A Lua table which may go over several lines, from `first` on line i."""
    text = first
    while i + 1 < len(lines) and text.count("{") > text.count("}"):
        i += 1
        text += " " + lines[i].strip()
    return text, i


def describe(lines: list[str], where: str, faults: Faults) -> dict:
    """Splits the text of a comment block into description, key lines and examples."""
    out = {"text": [], "keys": {}, "examples": []}
    i = 0
    while i < len(lines):
        line = lines[i]
        stripped = line.strip()
        if stripped.startswith("```"):
            info = stripped[3:].strip()
            body = []
            i += 1
            while i < len(lines) and lines[i].strip() != "```":
                body.append(lines[i])
                i += 1
            if i == len(lines):
                faults.add(where, "a code fence is not closed")
            i += 1
            example = {"code": "\n".join(body), "mode": "run", "reason": ""}
            if info == "lua serves":
                example["mode"] = "serves"
            elif info.startswith("lua norun:") and info[10:].strip():
                example["mode"], example["reason"] = "norun", info[10:].strip()
            elif info != "lua":
                faults.add(where, f"example fence must be lua, lua serves or lua norun: <why>, not '{info}'")
            if len(body) > MAX_EXAMPLE:
                faults.add(where, f"an example is {len(body)} lines; at most {MAX_EXAMPLE}")
            out["examples"].append(example)
            continue
        key = KEY_LINE.match(stripped)
        if key:
            value = key[2]
            if key[1] == "Example":
                value, i = table_literal(lines, i, value)
            out["keys"][key[1]] = value
        else:
            out["text"].append(line)
        i += 1
    while out["text"] and not out["text"][0].strip():
        out["text"].pop(0)
    while out["text"] and not out["text"][-1].strip():
        out["text"].pop()
    out["text"] = "\n".join(out["text"])
    return out


# Where a first paragraph stops without a blank line: a list, a table, a heading, a quote or a fence.
NEW_BLOCK = re.compile(r"^([-*]|\d+\.) |^[|#>]|^```")
NOT_AN_END = ("e.g.", "i.e.", "vs.", "cf.")


def first_sentence(text: str) -> tuple[str, str]:
    """The first whole sentence of `text`, on one line, and everything after it. A stop inside a code span or
    brackets does not end a sentence; a first paragraph without an end is taken whole."""
    lines = text.strip().split("\n")
    count = 1
    while count < len(lines) and lines[count].strip() and not NEW_BLOCK.match(lines[count].strip()):
        count += 1
    paragraph = "\n".join(line.strip() for line in lines[:count])
    end, depth, code = len(paragraph), 0, False
    for i, char in enumerate(paragraph):
        if char == "`":
            code = not code
        elif code:
            continue
        elif char in "([":
            depth += 1
        elif char in ")]":
            depth -= 1
        elif char in ".!?" and depth <= 0 and paragraph[i + 1:i + 2].isspace() \
                and not paragraph[:i + 1].lower().endswith(NOT_AN_END):
            end = i + 1
            break
    rest = "\n".join([paragraph[end:].strip()] + lines[count:])
    return " ".join(paragraph[:end].split()), rest.strip()


def split_list(text: str) -> list[str]:
    return [part.strip() for part in text.split(",") if part.strip()]


class Parser:
    """One definition file into an entry of the reference."""

    def __init__(self, name: str, source: str, faults: Faults):
        self.file, self.faults = name, faults
        self.entry = {"file": name, "name": "", "kind": "", "summary": "", "description": "", "on": [],
                      "classes": [], "aliases": []}
        self.variables: dict[str, dict] = {}
        self.parse(source.split("\n"))

    def where(self, line: int) -> str:
        return f"{API}/{self.file}:{line + 1}"

    def parse(self, lines: list[str]):
        i, header = 0, True
        while i < len(lines):
            if not lines[i].startswith("---"):
                line = lines[i].strip()
                if line and not BINDING.match(line) and not line.startswith(("return ", "--")):
                    self.faults.add(self.where(i), f"a line without a comment block above it: {line}")
                i += 1
                continue
            start, block = i, []
            while i < len(lines) and lines[i].startswith("---"):
                block.append(lines[i][4:] if lines[i].startswith("--- ") else lines[i][3:])
                i += 1
            code = lines[i].strip() if i < len(lines) else ""
            if header:
                header = False
                self.header(block, start)
                continue
            if code and self.block(block, code, start):
                i += 1
            elif not code:
                self.block(block, "", start)
        if not self.entry["kind"]:
            self.faults.add(self.where(0), "no '---@meta' header with a kind")

    def header(self, block: list[str], line: int):
        meta = next((b for b in block if b.startswith("@meta")), None)
        if meta is None:
            self.faults.add(self.where(line), "the first block must hold ---@meta")
            return
        module = meta[5:].strip()
        doc = describe([b for b in block if not b.startswith("@")], self.where(line), self.faults)
        keys, entry = doc["keys"], self.entry
        entry["on"] = split_list(keys.get("On", ""))
        kind, _, name = keys.get("Kind", "").partition(" ")
        if module and module != "_":
            entry["kind"], entry["name"] = "module", module.removeprefix("trunkline.")
        elif kind in dict(KINDS):
            entry["kind"] = kind
            entry["name"] = name.strip() or Path(self.file).stem
        else:
            self.faults.add(self.where(line), "'---@meta _' needs a 'Kind:' line")
        entry["summary"], entry["description"] = first_sentence(doc["text"])
        if not entry["summary"]:
            self.faults.add(self.where(line), "the header has no summary")

    def block(self, block: list[str], code: str, line: int) -> bool:
        """True if the code line under the block was used."""
        where = self.where(line)
        text, tags, variants = [], [], []
        for entry in block:
            tag = TAG.match(entry)
            if tag:
                tags.append((tag[1], tag[2].strip()))
            elif entry.startswith("|"):
                variants.append(entry[1:].strip())
            else:
                text.append(entry)
        names = [t for t, _ in tags]
        for tag in names:
            if tag not in ("class", "field", "param", "return", "alias", "async", "private"):
                self.faults.add(where, f"unknown annotation @{tag}")
        function = FUNCTION.match(code)
        if function:
            self.function(function, describe(text, where, self.faults), tags, where)
            return True
        binding = BINDING.match(code)
        if "class" in names:
            cls = self.cls(describe(text, where, self.faults), tags, where)
            if binding:
                self.variables[binding[1]] = cls
            return bool(binding)
        if "alias" in names:
            name, rest = split_type(dict(tags)["alias"])
            values = []
            for variant in variants:
                value, comment = split_type(variant)
                values.append({"value": value.strip("\"'"), "doc": comment.lstrip("# ").strip()})
            self.entry["aliases"].append({"name": name, "type": rest, "values": values,
                                          "description": describe(text, where, self.faults)["text"]})
            return False
        self.faults.add(where, "a comment block which documents nothing (no function, @class or @alias)")
        return False

    def cls(self, doc: dict, tags, where: str) -> dict:
        declared = next(v for t, v in tags if t == "class")
        name, _, parents = declared.partition(":")
        cls = {"name": name.strip(), "parents": split_list(parents), "description": doc["text"],
               "examples": doc["examples"], "fields": [], "functions": [], "where": where}
        for key, field in (("Example", "example"), ("No example", "noExample"), ("Probe", "probe"),
                           ("No probe", "noProbe"), ("From", "from")):
            cls[field] = doc["keys"].get(key, "")
        cls["on"] = split_list(doc["keys"].get("On", ""))
        for tag, value in tags:
            if tag != "field":
                continue
            private = value.startswith("private ")
            value = value.removeprefix("private ").removeprefix("public ").strip()
            field, _, rest = value.partition(" ")
            kind, comment = split_type(rest)
            cls["fields"].append({"name": field.rstrip("?"), "optional": field.endswith("?"), "type": kind,
                                  "doc": comment, "private": private})
        self.entry["classes"].append(cls)
        return cls

    def function(self, found, doc: dict, tags, where: str):
        variable, dot, name, signature = found[1], found[2], found[3], split_list(found[4])
        cls = self.variables.get(variable)
        if cls is None:
            self.faults.add(where, f"function on '{variable}', which no @class block declares with 'local {variable} = {{}}'")
            return
        params, returns = [], []
        for tag, value in tags:
            if tag == "param":
                param, _, rest = value.partition(" ")
                kind, comment = split_type(rest)
                params.append({"name": param.rstrip("?"), "optional": param.endswith("?"), "type": kind,
                               "doc": comment})
            elif tag == "return":
                kind, rest = split_type(value)
                result, _, comment = rest.partition(" ")
                returns.append({"type": kind, "name": result, "doc": comment.strip()})
        private = any(t == "private" for t, _ in tags)
        if not private:
            if not doc["text"]:
                self.faults.add(where, f"{name} has no description")
            if [p["name"] for p in params] != signature:
                self.faults.add(where, f"{name}: @param names {[p['name'] for p in params]} differ from the "
                                       f"signature {signature}")
        fails = split_list(doc["keys"].get("Fails", ""))
        if fails and returns and not nullable(returns[0]["type"]):
            self.faults.add(where, f"{name} fails with a code, so its first @return must allow nil")
        cls["functions"].append({
            "name": name, "method": dot == ":", "args": signature, "params": params, "returns": returns,
            "waits": any(t == "async" for t, _ in tags), "private": private, "fails": fails,
            "unstable": doc["keys"].get("Unstable", ""), "on": split_list(doc["keys"].get("On", "")),
            "description": doc["text"], "examples": doc["examples"], "where": where})


# ---------------------------------------------------------------------------------------------------- the whole

def read_pending(root: Path, faults: Faults) -> list[tuple[str, str, str]]:
    out = []
    path = root / API / "pending.txt"
    if not path.is_file():
        faults.add(f"{API}/pending.txt", "missing")
        return out
    for number, line in enumerate(path.read_text(encoding="utf-8").splitlines()):
        words = line.partition("#")[0].split()
        if not words:
            continue
        if len(words) != 3 or words[0] not in ("pending", "todo", "never", "internal") \
                or words[1] not in ("module", "global", "peripheral", "event"):
            faults.add(f"{API}/pending.txt:{number + 1}", "expected: pending|todo|never|internal, "
                                                          "module|global|peripheral|event, name")
            continue
        out.append(tuple(words))
    return out


class Reference:
    def __init__(self, root: Path):
        self.root = root
        self.faults = Faults()
        self.lists = read_pending(root, self.faults)
        self.entries = []
        for path in sorted((root / API).glob("*.lua")):
            self.entries.append(Parser(path.name, path.read_text(encoding="utf-8"), self.faults).entry)
        order = [k for k, _ in KINDS]
        self.entries.sort(key=lambda e: (order.index(e["kind"]) if e["kind"] in order else 99, e["name"]))
        # Modules of examples/: checked like the others, but not part of the reference.
        self.examples = []
        for path in sorted((root / API / "examples").glob("*/*.lua")):
            entry = Parser(path.relative_to(root / API).as_posix(), path.read_text(encoding="utf-8"),
                           self.faults).entry
            entry["example"] = True
            self.examples.append(entry)
        # Every type name, with the entry which declares it.
        self.types: dict[str, dict] = {}
        for entry in self.entries + self.examples:
            for declared in entry["classes"] + entry["aliases"]:
                if declared["name"] in self.types:
                    self.faults.add(f"{API}/{entry['file']}", f"{declared['name']} is declared twice")
                self.types[declared["name"]] = entry
        self.codes = {v["value"]: v["doc"] for e in self.entries for a in e["aliases"]
                      if a["name"] == "trunkline.ErrorCode" for v in a["values"]}
        self.check()

    def listed(self, kind: str, name: str, lists=("pending", "todo", "never", "internal")) -> bool:
        return any(k == kind and which in lists and fnmatch.fnmatchcase(name, pattern)
                   for which, k, pattern in self.lists)

    def trim(self, extras: bool):
        """For the wiki: the marked parts of the descriptions are built or left out (scripts/wiki.py, edit). An
        entry or a class whose description holds <!-- extras-only --> is left out whole without them."""
        import wiki

        def clean(value):
            if isinstance(value, str):
                return wiki.edit(value, True) if extras else wiki.edit(value, False).strip()
            if isinstance(value, list):
                return [clean(v) for v in value]
            if isinstance(value, dict):
                return {key: clean(v) for key, v in value.items()}
            return value

        def only(thing):
            return not extras and "<!-- extras-only -->" in thing["summary" if "summary" in thing else "description"
                                                                 ] + thing["description"]

        gone = set()
        kept = []
        for entry in self.entries:
            if only(entry):
                gone.update(cls["name"] for cls in entry["classes"])
                continue
            gone.update(cls["name"] for cls in entry["classes"] if only(cls))
            entry["classes"] = [cls for cls in entry["classes"] if not only(cls)]
            kept.append(entry)
        self.entries = [clean(entry) for entry in kept]
        self.types = {name: entry for name, entry in self.types.items()
                      if name not in gone and any(entry["file"] == e["file"] for e in self.entries)}

    def check(self):
        faults = self.faults
        for entry in self.entries + self.examples:
            for alias in entry["aliases"]:
                self.check_types(f"{API}/{entry['file']}", alias["type"])
            for cls in entry["classes"]:
                self.check_class(entry, cls)
        self.check_modules()
        self.check_events()
        self.check_example_modules()
        for entry in self.entries:
            if entry["kind"] in ("module", "global", "peripheral") \
                    and self.listed(entry["kind"], entry["name"], ("pending", "todo")):
                faults.add(f"{API}/pending.txt", f"{entry['kind']} {entry['name']} is documented; delete its line")

    def check_types(self, where: str, type_text: str):
        for name in type_names(type_text):
            if name not in BUILTIN and name not in self.types:
                self.faults.add(where, f"unknown type '{name}' in '{type_text}'")

    def check_class(self, entry: dict, cls: dict):
        faults, where = self.faults, cls["where"]
        event = cls["name"].startswith("event.")
        if not cls["description"]:
            faults.add(where, f"{cls['name']} has no description")
        for parent in cls["parents"]:
            self.check_types(where, parent)
        for field in cls["fields"]:
            if field["private"]:
                continue
            self.check_types(where, field["type"])
            if field["optional"] and not re.search(r"\b(Default|Missing|Without|Omitted)\b", field["doc"]):
                faults.add(where, f"{cls['name']}.{field['name']} is optional: say its Default, or when it is Missing")
        if event and not cls["from"]:
            faults.add(where, f"{cls['name']} needs a 'From:' line")
        methods = cls["functions"]
        own = entry["name"] if entry.get("example") else "trunkline." + entry["name"]
        is_module = entry["kind"] == "module" and cls["name"] == own
        if event or (entry["kind"] in ("module", "types") and not is_module and not methods and cls["fields"]
                     and not cls["name"].endswith("Options") and not cls["noProbe"]) \
                or (entry["kind"] == "peripheral" and not methods):
            if not cls["example"] and not cls["noExample"]:
                faults.add(where, f"{cls['name']} needs 'Example: {{ ... }}' or 'No example: <why>'")
        if entry["kind"] in ("module", "global") and not is_module and methods \
                and not cls["probe"] and not cls["noProbe"]:
            faults.add(where, f"{cls['name']} needs a 'Probe:' line (how a test makes one)")
        for function in methods:
            if function["private"]:
                continue
            where = function["where"]
            for param in function["params"]:
                self.check_types(where, param["type"])
                if param["optional"] and not re.search(r"\b(Default|Without|Omitted)\b", param["doc"]
                                                       + " " + function["description"]):
                    faults.add(where, f"{function['name']}: say what happens without {param['name']} "
                                      "(Default, Without or Omitted)")
            for result in function["returns"]:
                self.check_types(where, result["type"])
            for code in function["fails"]:
                if code not in self.codes:
                    faults.add(where, f"error code '{code}' is not in trunkline.ErrorCode")

    def check_modules(self):
        folder = self.root / ROM_MODULES
        documented = {e["name"] for e in self.entries if e["kind"] == "module"}
        files = {p.relative_to(folder).with_suffix("").as_posix().replace("/", ".") for p in folder.rglob("*.lua")}
        for name in sorted(files - documented):
            if not self.listed("module", name):
                self.faults.add(API, f"module trunkline.{name} is not documented and not in pending.txt")
        for name in sorted(documented - files):
            self.faults.add(API, f"module trunkline.{name} is documented but the ROM has no such file")

    def check_example_modules(self):
        """A module of examples/ which a program there requires needs a definition, for the editor."""
        folder = self.root / "examples"
        modules = {}
        for path in folder.rglob("*.lua"):
            parts = path.relative_to(folder).with_suffix("").parts
            if len(parts) > 2:  # <example>/<package>/<module>.lua is required as package.module
                modules[".".join(parts[1:])] = parts[0]
        required = set()
        for path in folder.rglob("*.lua"):
            required.update(re.findall(r"""\brequire\b\s*[(,]?\s*["']([\w.]+)["']""", path.read_text(encoding="utf-8")))
        defined = {e["file"] for e in self.examples}
        for name in sorted(required & set(modules)):
            wanted = f"examples/{modules[name]}/{name}.lua"
            if wanted not in defined:
                self.faults.add(API, f"module {name} of examples/ has no definition: {API}/{wanted}")

    def queued_events(self) -> set[str]:
        """The names of events which the mod's sources queue on computers."""
        found = set()
        java = re.compile(r"(?:queueEvent|[eE]mit|\bevents|events\.send|streamEvent)\(")
        folders = [(self.root / f, "*.java", java) for f in JAVA_SOURCES]
        folders.append((self.root / ROM_MODULES.partition("/modules/")[0], "*.lua", re.compile(r"queueEvent\(")))
        for folder, pattern, call in folders:
            for path in folder.rglob(pattern):
                for line in path.read_text(encoding="utf-8").splitlines():
                    if call.search(line):
                        found.update(re.findall(r'"(trunkline_\w+)"', line))
        return found

    def check_events(self):
        documented = {c["name"].removeprefix("event."): c for e in self.entries if e["kind"] == "events"
                      for c in e["classes"] if c["name"].startswith("event.")}
        queued = self.queued_events()
        for name in sorted(queued - set(documented)):
            if not self.listed("event", name):
                self.faults.add(API, f"event {name} is queued by the sources but not documented or in pending.txt")
        for name in sorted(set(documented) - queued):
            self.faults.add(API, f"event {name} is documented but nothing queues it")

    def long_lines(self) -> int:
        """How many lines of code examples are wider than LINE_WIDTH."""
        found = []
        for entry in self.entries:
            for cls in entry["classes"]:
                found += cls["examples"]
                for function in cls["functions"]:
                    if not function["private"]:
                        found += function["examples"]
        return sum(len(line) > LINE_WIDTH for example in found for line in example["code"].split("\n"))

    def release_faults(self) -> list[str]:
        left = [f"{which} {kind} {name}" for which, kind, name in self.lists if which in ("pending", "todo")]
        return [f"{API}/pending.txt: still to write: {line}" for line in left]

    # ---------------------------------------------------------------- data

    def data(self) -> dict:
        def strip(value):
            if isinstance(value, dict):
                return {k: strip(v) for k, v in value.items() if k != "where"}
            if isinstance(value, list):
                return [strip(v) for v in value]
            return value
        lists: dict[str, dict[str, list[str]]] = {}
        for which, kind, name in self.lists:
            lists.setdefault(which, {}).setdefault(kind, []).append(name)
        return {"format": 1, "entries": strip(self.entries), "errorCodes": self.codes, "notCovered": lists}

    def examples_data(self) -> dict:
        entries = [{**e, "classes": [{k: v for k, v in c.items() if k != "where"} for c in e["classes"]]}
                   for e in self.examples]
        for entry in entries:
            for cls in entry["classes"]:
                cls["functions"] = [{k: v for k, v in f.items() if k != "where"} for f in cls["functions"]]
        return {"format": 1, "entries": entries}

    # ---------------------------------------------------------------- plain text

    def llms(self) -> str:
        out = ["# Trunkline", "",
               "> Lua API of Trunkline, an in-game Internet for Minecraft with CC: Tweaked. A call which fails returns "
               "nil, code, message.", "",
               "- [Whole reference as one file](llms-full.txt)", "- [Everything as data](api.json)",
               "- [Definitions for editors](trunkline-lua-types.zip)"]
        for kind, title in KINDS:
            entries = [e for e in self.entries if e["kind"] == kind]
            if entries:
                out += ["", f"## {title}", ""]
                out += [f"- [{heading(e)}](api/{page_name(e)}.html): {e['summary']}" for e in entries]
        return "\n".join(out) + "\n"

    def llms_full(self) -> str:
        out = ["# Trunkline API reference", "",
               "A call which fails returns `nil, code, message`. \"Waits\" means the call yields until it is done. "
               "`?` after a name or type means it may be missing."]
        for entry in self.entries:
            out += ["", f"## {heading(entry)}", "", entry["summary"]]
            if entry["description"]:
                out += ["", entry["description"]]
            if entry["on"]:
                out += ["", "Works on: " + ", ".join(entry["on"])]
            for alias in entry["aliases"]:
                out += ["", f"### {alias['name']}", "", alias["description"]]
                out += [f"- `{v['value']}`: {v['doc']}" for v in alias["values"]]
            for cls in entry["classes"]:
                parents = f" (also has everything of {', '.join(cls['parents'])})" if cls["parents"] else ""
                out += ["", f"### {cls['name']}{parents}", "", cls["description"]]
                for label, key in (("From", "from"), ("Example", "example"), ("No example", "noExample")):
                    if cls[key]:
                        out += ["", f"{label}: `{cls[key]}`" if key == "example" else f"{label}: {cls[key]}"]
                if cls["on"]:
                    out += ["", "Works on: " + ", ".join(cls["on"])]
                fields = [f for f in cls["fields"] if not f["private"]]
                if fields:
                    out += [""] + [f"- `{f['name']}{'?' if f['optional'] else ''}` ({f['type']}) {f['doc']}".rstrip()
                                   for f in fields]
                for example in cls["examples"]:
                    out += fence(example)
                for function in cls["functions"]:
                    if function["private"]:
                        continue
                    out += ["", f"#### {signature(entry, cls, function)}", "", function["description"]]
                    notes = [n for n, on in (("Waits.", function["waits"]),
                                             ("Unstable: " + function["unstable"], function["unstable"])) if on]
                    if notes:
                        out += ["", " ".join(notes)]
                    if function["on"]:
                        out += ["", "Works on: " + ", ".join(function["on"])]
                    out += [""] + [f"- `{p['name']}{'?' if p['optional'] else ''}` ({p['type']}) {p['doc']}".rstrip()
                                   for p in function["params"]]
                    out += [f"- returns `{r['name']}` ({r['type']}) {r['doc']}".rstrip() for r in function["returns"]]
                    if function["fails"]:
                        out += ["", "Fails: " + ", ".join(function["fails"])]
                    for example in function["examples"]:
                        out += fence(example)
        return re.sub(r"\n{3,}", "\n\n", "\n".join(out)) + "\n"

    def glue(self) -> str:
        """What ties Trunkline to CC: Tweaked's definitions: its globals, peripheral.find by type and
        os.pullEvent by name."""
        out = ["---@meta _", "-- Written by scripts/api_reference.py from the definitions."]
        for entry in self.entries:
            name = entry["name"]
            if entry["kind"] == "global" and "." not in name and name in self.types:
                out += ["", f"---@type {name}", f"{name} = nil"]
        types = [e["name"] for e in self.entries if e["kind"] == "peripheral"
                 and any(c["name"] == e["name"] for c in e["classes"])]
        if types:
            out += ["", "---@alias ccTweaked.peripherals.type"] + [f"---| '\"{t}\"'" for t in types]
        if types:
            # So that the trunkline methods of a wrapped peripheral are not "undefined".
            out += ["", "---@alias ccTweaked.peripherals.wrappedPeripheral"] + [f"---| {t}" for t in types]
        for name in types:
            out += ["", f'---@param peripheralType "{name}"',
                    "---@param filter? fun(name: string, wrapped: table): boolean",
                    f"---@return {name}? ...",
                    "function peripheral.find(peripheralType, filter) end"]
        events = [c for e in self.entries if e["kind"] == "events" for c in e["classes"]
                  if c["name"].startswith("event.")]
        if events:
            out += ["", "---@alias ccTweaked.os.event"]
            out += [f"---| '\"{c['name'][6:]}\"' # {first_sentence(c['description'])[0]}" for c in events]
        for cls in events:
            name = cls["name"][6:]
            for function in ("pullEvent", "pullEventRaw"):
                out += [""] + [f"--- {line}".rstrip() for line in cls["description"].split("\n")]
                out += [f'---@param event "{name}"', f'---@return "{name}" event']
                for field in cls["fields"]:
                    kind = field["type"]
                    if field["optional"] and not nullable(kind):
                        kind = f"({kind})?" if "|" in kind or kind.startswith("fun") else kind + "?"
                    out.append(f"---@return {kind} {field['name']} {field['doc']}".rstrip())
                out.append(f"function os.{function}(event) end")
        return "\n".join(out) + "\n"

    def types_zip(self) -> bytes:
        files = {}
        for folder, under in ((PACK, ""), (VENDOR, "library/")):
            for path in (self.root / folder).rglob("*"):
                if path.is_file():
                    files[under + path.relative_to(self.root / folder).as_posix()] = path.read_bytes()
        # The one file of ours in PACK which is a definition belongs with the others.
        if "cc-extra.lua" in files:
            files["library/cc-extra.lua"] = files.pop("cc-extra.lua")
        for path in sorted((self.root / API).glob("*.lua")):
            # A code is one of a fixed set: the editor completes it.
            text = re.sub(r"^(---@return )string\?( code)\b", r"\1trunkline.ErrorCode?\2",
                          path.read_text(encoding="utf-8"), flags=re.M) if "trunkline.ErrorCode" in self.types \
                else path.read_text(encoding="utf-8")
            files[f"library/trunkline/{path.name}"] = text.encode()
        for path in sorted((self.root / API / "examples").glob("*/*.lua")):
            files[f"library/examples/{path.parent.name}/{path.name}"] = path.read_bytes()
        files["library/trunkline-cc.lua"] = self.glue().encode()
        out = io.BytesIO()
        # A fixed date and no compression: the same definitions give the same bytes on every machine.
        with zipfile.ZipFile(out, "w", zipfile.ZIP_STORED) as archive:
            for name, data in sorted(files.items()):
                info = zipfile.ZipInfo(ZIP_ROOT + name, date_time=(1980, 1, 1, 0, 0, 0))
                info.external_attr = 0o644 << 16
                info.create_system = 3
                archive.writestr(info, data)
        return out.getvalue()

    def outputs(self) -> dict[str, bytes]:
        data = json.dumps(self.data(), ensure_ascii=False, indent=1) + "\n"
        examples = json.dumps(self.examples_data(), ensure_ascii=False, indent=1) + "\n"
        return {"api.json": data.encode(), "examples.json": examples.encode(), "llms.txt": self.llms().encode(),
                "llms-full.txt": self.llms_full().encode(), "trunkline-lua-types.zip": self.types_zip()}


def fence(example: dict) -> list[str]:
    note = ["", f"Not run here: {example['reason']}."] if example["mode"] == "norun" else []
    return note + ["", "```lua", example["code"], "```"]


def heading(entry: dict) -> str:
    if entry["kind"] == "module":
        return f"trunkline.{entry['name']}"
    if entry["kind"] in ("events", "types", "errors"):
        return {"events": "Events", "errors": "Error codes"}.get(entry["kind"], entry["name"])
    return entry["name"]


def page_name(entry: dict) -> str:
    stem = Path(entry["file"]).stem
    # api/index.html is the overview; the module of that name needs a page of its own.
    return "module-index" if stem == "index" else stem


def call_name(entry: dict, cls: dict, function: dict) -> str:
    """How the reference writes a function: net.connect, Conn:receive, locker.slots."""
    if entry["kind"] == "module" and cls["name"] == "trunkline." + entry["name"]:
        owner = entry["name"]
    else:
        owner = cls["name"].rsplit(".", 1)[-1].removeprefix("trunkline_")
        if entry["kind"] == "peripheral" or cls["name"] == "trunkline.Device":
            owner = owner.lower()
    return f"{owner}{':' if function['method'] else '.'}{function['name']}"


def signature(entry: dict, cls: dict, function: dict) -> str:
    optional = {p["name"] for p in function["params"] if p["optional"]}
    args = ", ".join(a + "?" if a in optional else a for a in function["args"])
    return f"{call_name(entry, cls, function)}({args})"


# ---------------------------------------------------------------------------------------------------- pages

def add_pages(site):
    """The reference pages of the wiki (scripts/wiki.py calls this), in its look and its search."""
    import wiki

    reference = Reference(site.root)
    for fault in reference.faults:
        site.errors.append(fault)
    reference.trim(site.extras)
    esc = wiki.esc
    anchors = {}
    for name, entry in reference.types.items():
        anchors[name] = (f"api/{page_name(entry)}.html", name)

    def linked(page: str, type_text: str) -> str:
        def one(found):
            quoted, head, tail = found.group(1, 2, 3)
            name = (head or "") + (tail or "")
            if quoted or head.endswith(":") or name not in anchors:
                return esc(found[0])
            target, anchor = anchors[name]
            short = name.removeprefix("trunkline.").removeprefix("event.")
            return site.anchor(page, "api", f"{target}#{anchor}", esc(short))

        out, last = [], 0
        for found in wiki_type.finditer(type_text):
            out.append(esc(type_text[last:found.start()]))
            out.append(one(found))
            last = found.end()
        out.append(esc(type_text[last:]))
        return "".join(out)

    wiki_type = TYPE_NAME

    def prose(page: str, text: str) -> str:
        return site.markdown(page, "api").render(text) if text else ""

    def line(page: str, text: str) -> str:
        """Text which stays inside its paragraph: code spans and links, no blocks."""
        return site.markdown(page, "api").inline(text)

    def contents_list(page: str, groups: list[dict]) -> str:
        """The list at the top of a page: a wrapping line of links for each section with functions, and one
        line for the sections without. A long list starts closed."""
        def link(anchor: str, label: str) -> str:
            return site.anchor(page, "api", "#" + anchor, esc(label))

        out, plain = [], []
        for group in groups:
            if not group["functions"]:
                plain.append(link(group["anchor"], group["label"].removeprefix("trunkline.")))
                continue
            calls = " ".join(link(a, name) for a, name in group["functions"])
            out.append(f'<p><strong>{link(group["anchor"], group["label"])}</strong> {calls}</p>')
        if plain:
            out.append(f'<p class="calls">{" ".join(plain)}</p>')
        functions = sum(len(g["functions"]) for g in groups)
        count = functions + len(plain)
        if functions + len(groups) <= 1:
            return ""
        inner = "".join(out)
        if count > FOLD_LIST:
            what = f"{functions} functions" if functions else f"{len(plain)} sections"
            inner = f"<details><summary>On this page: {what}</summary>{inner}</details>"
        return f'<nav class="toc" id="contents" aria-label="On this page">{inner}</nav>'

    def examples(page: str, found: list[dict]) -> str:
        out = []
        for example in found:
            if example["mode"] == "norun":
                out.append(f'<p class="api-note">Not run here: {line(page, example["reason"])}.</p>')
            out.append(f'<pre tabindex="0"><code>{esc(example["code"])}</code></pre>')
        return "".join(out)

    def rows(page: str, items: list[dict]) -> str:
        out = []
        for item in items:
            mark = "?" if item.get("optional") else ""
            out.append(f'<dt><code>{esc(item["name"] + mark)}</code> <span class="type">'
                       f'{linked(page, item["type"])}</span></dt><dd>{prose(page, item["doc"])}</dd>')
        return f'<dl class="api">{"".join(out)}</dl>' if out else ""

    def works_on(on: list[str]) -> str:
        return f'<p class="api-note">Works on: {esc(", ".join(on))}</p>' if on else ""

    def function_html(page: str, entry: dict, cls: dict, function: dict) -> tuple[str, str]:
        anchor = call_name(entry, cls, function).replace(":", ".")
        badges = '<span class="badge">waits</span>' if function["waits"] else ""
        if function["unstable"]:
            badges += '<span class="badge">unstable</span>'
        parts = [f'<section class="api-item"><h3 id="{esc(anchor)}"><code>'
                 f'{esc(signature(entry, cls, function))}</code> {badges}</h3>', prose(page, function["description"]),
                 works_on(function["on"])]
        if function["unstable"]:
            parts.append(f'<p class="api-note">Unstable: {line(page, function["unstable"])}</p>')
        if function["params"]:
            parts.append("<h4>Takes</h4>" + rows(page, function["params"]))
        if function["returns"]:
            parts.append("<h4>Returns</h4>" + rows(page, function["returns"]))
        if function["fails"]:
            codes = ", ".join(site.anchor(page, "api", f"api/{errors_page}.html#code-{c}", f"<code>{esc(c)}</code>")
                              if errors_page else esc(c) for c in function["fails"])
            parts.append(f'<p class="api-note">Fails with: {codes}</p>')
        parts.append(examples(page, function["examples"]))
        parts.append("</section>")
        return anchor, "".join(parts)

    errors_page = next((page_name(e) for e in reference.entries if e["kind"] == "errors"), "")
    for entry in reference.entries:
        page = f"api/{page_name(entry)}.html"
        title = heading(entry)
        body, groups = [], []
        for alias in entry["aliases"]:
            items = "".join(f'<dt id="code-{esc(v["value"])}"><code>{esc(v["value"])}</code></dt>'
                            f'<dd>{esc(v["doc"])}</dd>' for v in alias["values"])
            body.append(f'<h2 id="{esc(alias["name"])}">{esc(alias["name"])}</h2><dl class="api">{items}</dl>')
        for cls in entry["classes"]:
            event = cls["name"].startswith("event.")
            shown = cls["name"].removeprefix("event.")
            main = cls["name"] == "trunkline." + entry["name"] or cls["name"] == entry["name"]
            label = "Functions" if main and entry["kind"] == "module" else "Methods" if main else shown
            body.append(f'<h2 id="{esc(cls["name"])}">{esc(label)}</h2>')
            groups.append({"anchor": cls["name"], "label": label, "functions": []})
            body.append(prose(page, cls["description"]))
            if cls["parents"]:
                parents = ", ".join(linked(page, p) for p in cls["parents"])
                body.append(f'<p class="api-note">Also has everything of {parents}.</p>')
            if cls["from"]:
                body.append(f'<p class="api-note">From: {line(page, cls["from"])}</p>')
            body.append(works_on(cls["on"]))
            body.append(rows(page, [f for f in cls["fields"] if not f["private"]]))
            if cls["example"]:
                body.append(f'<p class="api-note">Example value</p><pre tabindex="0"><code>'
                            f'{esc(cls["example"])}</code></pre>')
            if cls["noExample"]:
                body.append(f'<p class="api-note">No example value: {line(page, cls["noExample"])}</p>')
            body.append(examples(page, cls["examples"]))
            for function in cls["functions"]:
                if function["private"]:
                    continue
                anchor, content = function_html(page, entry, cls, function)
                body.append(content)
                groups[-1]["functions"].append((anchor, function["name"]))
                summary = first_sentence(function["description"])[0]
                site.index_entry(f"{page}#{anchor}", call_name(entry, cls, function), "API", summary,
                                 f"{title} {summary}")
            if event:
                site.index_entry(f"{page}#{cls['name']}", shown, "API", first_sentence(cls["description"])[0],
                                 shown)
        head = [f"<h1>{esc(title)}</h1>", f'<p class="lead">{line(page, entry["summary"])}</p>',
                works_on(entry["on"]), prose(page, entry["description"])]
        toc = contents_list(page, groups)
        if toc:
            head.append(toc)
            body.append(site.anchor(page, "api", "#contents", "&uarr; List", "to-list"))
        site.add_page(page, title, f'<article class="ref api-page">{"".join(head + body)}</article>', "api/index.html")
        site.index_entry(page, title, "API", entry["summary"], f"{title} {entry['summary']} {entry['description']}")

    home = ["<h1>API reference</h1>",
            '<p class="lead">What programs can use: modules, peripherals, events and objects.</p>',
            "<p>A call which fails returns <code>nil, code, message</code>. A call marked <em>waits</em> yields until "
            "it is done. A <code>?</code> marks what may be missing. In the Lua prompt and in programs, load a module "
            'with <code>require("trunkline.net")</code>.</p>']
    if site.mcp_address() and "programs" in site.guides:
        home.append("<p>" + site.anchor("api/index.html", "api", "guides/programs.html#coding-assistants",
                                        "Add this reference to your coding assistant") + ".</p>")
    for kind, label in KINDS:
        entries = [e for e in reference.entries if e["kind"] == kind]
        if not entries:
            continue
        items = "".join("<li>" + site.anchor("api/index.html", "api", f"api/{page_name(e)}.html", esc(heading(e)))
                        + f" <span>{line('api/index.html', e['summary'])}</span></li>" for e in entries)
        home.append(f'<h2 id="{kind}">{label}</h2><ul>{items}</ul>')
    files = ["llms.txt", "llms-full.txt", "api.json"] + (["trunkline-lua-types.zip"] if site.extras else [])
    links = "".join(f'<li><a href="../{name}">{name}</a></li>' for name in files)
    home.append(f'<h2 id="files">For editors and tools</h2><ul>{links}</ul>')
    site.add_page("api/index.html", "API reference", "".join(home), "api/index.html")
    for name, text in (("llms.txt", reference.llms()), ("llms-full.txt", reference.llms_full()),
                       ("api.json", json.dumps(reference.data(), ensure_ascii=False, indent=1) + "\n")):
        if not site.extras:
            text = "".join(line for line in text.splitlines(keepends=True) if "trunkline-lua-types" not in line)
        site.pages[name] = wiki.edit(text, site.extras)
    if not site.extras:
        return
    zipped = site.root / GENERATED / "trunkline-lua-types.zip"
    if zipped.is_file():
        site.copies["trunkline-lua-types.zip"] = zipped
    else:
        site.errors.append(f"{GENERATED}: run scripts/api_reference.py first")


# ---------------------------------------------------------------------------------------------------- command

def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--check", action="store_true", help="check only, write nothing")
    parser.add_argument("--release", action="store_true", help="with --check: nothing may be pending or todo")
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parent.parent)
    args = parser.parse_args(argv)
    reference = Reference(args.root)
    faults = list(reference.faults)
    if args.release:
        faults += reference.release_faults()
    folder = args.root / GENERATED
    if not faults:
        for name, data in reference.outputs().items():
            path = folder / name
            if args.check:
                if not path.is_file() or path.read_bytes() != data:
                    faults.append(f"{GENERATED}/{name}: stale; run python3 scripts/api_reference.py")
            else:
                folder.mkdir(parents=True, exist_ok=True)
                path.write_bytes(data)
    if faults:
        print(f"{len(faults)} problems:", file=sys.stderr)
        for fault in faults:
            print(f"  {fault}", file=sys.stderr)
        return 1
    count = {which: sum(1 for w, _, _ in reference.lists if w == which) for which in ("pending", "todo")}
    if args.check and reference.long_lines():
        print(f"warning: {reference.long_lines()} example lines are over {LINE_WIDTH} characters")
    print(f"{'checked' if args.check else 'wrote'} {len(reference.entries)} definition files; "
          f"{count['pending']} pending and {count['todo']} todo lines")
    return 0


if __name__ == "__main__":
    sys.exit(main())
