#!/usr/bin/env python3
"""The examples as Pastebin pastes: a bundle per folder of examples/ (the small folders share one) and an
index which installs them.

  pastebin.py build             write the pastes into build/pastebin/
  pastebin.py upload            (the owner) upload what changed; codes go to examples/pastes.json
  pastebin.py record NAME CODE  note a paste made or edited by hand on the website
  pastebin.py docs              put the index code into the docs
  pastebin.py --check           report what is not uploaded and docs still without the code

upload reads PASTEBIN_DEV_KEY and PASTEBIN_USERNAME + PASTEBIN_PASSWORD (or PASTEBIN_USER_KEY) from the
environment, or asks. They are never written or printed.
"""
import argparse
import getpass
import hashlib
import json
import os
import re
import sys
import urllib.parse
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
API = "https://pastebin.com/api/"
RAW = "https://pastebin.com/raw/"
PLACEHOLDER = "TRUNKLINE_CODE"
# Free accounts: 512 KB a paste (https://pastebin.com/faq).
LIMIT = 512 * 1024
CODE = re.compile(r"^[A-Za-z0-9]+$")

# name: (folder to install to, line in the list, needs, what to type next)
P, T = "/pkg/", "/pkg/templates/"


def site(name, *more):
    return ["site new " + name, *more]


BANK = 'Set bank = "bank.craft", account = "shop" in /srv/sites/<site>/config'
CATALOG = {
    "members": (P, "shared accounts", [], ["/pkg/members/membersd.lua init acme.craft",
                                           "service enable membersd /pkg/members/membersd.lua"]),
    "mail": (P, "mail server", [], ["/pkg/mail/maild.lua init acme.craft",
                                    "service enable maild /pkg/mail/maild.lua"]),
    "chat": (P, "chat server and client", [], ["/pkg/chat/ircd.lua init irc.acme.craft",
                                               "service enable ircd /pkg/chat/ircd.lua"]),
    "print": (P, "print server", [], ["/pkg/print/printd.lua name Office printer",
                                      "service enable printd /pkg/print/printd.lua"]),
    "hosting": (P, "rent out web space", ["members"], ["/pkg/hosting/hostd.lua init",
                                                       "service enable hostd /pkg/hosting/hostd.lua"]),
    "desk": (P, "owner's dashboard", [], ["/pkg/desk/desk.lua"]),
    "exchange": (P, "telephone company", [], ["/pkg/exchange/pbxd.lua init acme.craft",
                                              "service enable pbxd /pkg/exchange/pbxd.lua"]),
    "provider": (P, "internet provider", [], ["cp /pkg/provider/isp.cfg /etc/isp.cfg (then edit it)",
                                              "service enable isp /pkg/provider/isp.lua /etc/isp.cfg"]),
    "netadmin": (P, "network dashboard", [], ["/pkg/netadmin/netadmin.lua"]),
    "search": (P, "search engine", [], ["/pkg/search/searchd.lua init",
                                        "service enable searchd /pkg/search/searchd.lua"]),
    "business": (P, "bank, shop and more", ["members", "desk"], ["Read /pkg/business/README.md",
                                                                 "/pkg/business/bank/bank.lua"]),
    "locker": ("/", "website for your locker", [], ["Read /locker/README.md",
                                                    "site use /locker"]),
    "blog": (T, "website: blog", [], site("blog")),
    "business-site": (T, "website: firm", [], site("business-site")),
    "club": (T, "website: club", [], site("club")),
    "forum": (T, "website: forum", [], site("forum")),
    "status": (T, "website: up or down", [], site("status")),
    "store": (T, "website: shop", ["business"], site("store", BANK)),
    "payment": (T, "website: payments", ["business"], site("payment", BANK)),
    "dialler": (T, "phone app: calls", [], site("dialler", "Then install it on the phone (needs https)")),
    "messages": (T, "phone app: texts", [], site("messages", "Then install it on the phone (needs https)")),
    "snippets": ("/", "short programs", [], ["Read /snippets/README.md"]),
}


# These share one paste, so that a first upload stays under the 20 new pastes a free account has a day.
SMALL = ("locker", "blog", "business-site", "club", "forum", "status", "store", "payment", "dialler",
         "messages", "snippets")
SHARED = "small"
# The bundles to upload, without the index.
PASTES = [name for name in CATALOG if name not in SMALL] + [SHARED]


def paste_of(name):
    return SHARED if name in SMALL else name


def quote(text):
    level = 1
    while "]" + "=" * level in text:
        level += 1
    return "[" + "=" * level + "[\n" + text + "]" + "=" * level + "]"


def lua_list(items):
    return "{" + ", ".join(quote(x) if "\n" in x else json.dumps(x) for x in items) + "}"


def files_of(folder):
    out = []
    for path in sorted(folder.rglob("*")):
        rel = path.relative_to(folder)
        if path.is_file() and "tests" not in rel.parts and not any(p.startswith(".") for p in rel.parts):
            out.append((rel.as_posix(), path.read_bytes().decode("utf-8")))
    return out


def installer(root):
    return (root / "scripts/pastebin/install.lua").read_text()


def pack(root, name):
    """One example as a Lua table: where it goes, what it needs and says, and its files."""
    prefix, _, needs, nxt = CATALOG[name]
    out = [f"{{ name = {json.dumps(name)}, root = {json.dumps(prefix + name)},\n",
           f"  needs = {lua_list(needs)}, next = {lua_list(nxt)}, files = {{\n"]
    for path, text in files_of(root / "examples" / name):
        if "\r" in text:
            raise SystemExit(f"{name}/{path} has CR line ends; a paste would not keep them.")
        out.append(f"  {{ {json.dumps(path)}, {quote(text)} }},\n")
    out.append("} }")
    return "".join(out)


# Run by itself: a bundle installs its own example; the shared one installs those named.
ALONE = """
local function alone(wanted)
  if install(wanted) then
    for _, each in ipairs(wanted) do
      for _, need in ipairs(each.needs) do
        if not fs.isDir("/pkg/" .. need) then print(each.name .. " also needs the example '" .. need .. "'.") end
      end
    end
  end
end
"""

PICK = """
local names, wanted = { ... }, {}
if #names == 0 then
  local all = {}
  for name in pairs(packs) do all[#all + 1] = name end
  table.sort(all)
  textutils.pagedPrint("In this paste: " .. table.concat(all, ", ") .. "\\nAdd names to the same command to install.")
  return
end
for _, name in ipairs(names) do
  if not packs[name] then
    printError("There is no '" .. name .. "' in this paste. Run it with no name for the list.")
    return
  end
  wanted[#wanted + 1] = packs[name]
end
alone(wanted)
"""


def bundle(root, paste):
    if paste != SHARED:
        return "".join([f"-- Trunkline example: {paste} ({CATALOG[paste][1]}). Run this paste to install it.\n",
                        f"local pack = {pack(root, paste)}\nif ... == \"--data\" then return pack end\n\n",
                        installer(root), ALONE, "alone({ pack })\n"])
    packs = "".join(f"[{json.dumps(name)}] = {pack(root, name)},\n" for name in CATALOG if name in SMALL)
    return "".join(["-- Trunkline example: websites, phone apps and snippets. Run with names to install.\n",
                    f"local packs = {{\n{packs}}}\nif ... == \"--data\" then return packs end\n\n",
                    installer(root), ALONE, PICK])


def index(root, codes, base):
    out = ["-- Trunkline examples: run with no name for the list.\n",
           f"local BASE = {json.dumps(base)}\nlocal CATALOG = {{\n"]
    for name, (_, line, needs, _) in CATALOG.items():
        code = codes.get(paste_of(name))
        code = f" code = {json.dumps(code)}," if code else ""
        shared = " shared = true," if name in SMALL else ""
        out.append(f"  {{ name = {json.dumps(name)}, line = {json.dumps(line)},{code}{shared} "
                   f"needs = {lua_list(needs)} }},\n")
    out.append("}\n\n" + installer(root) + "\n" + (root / "scripts/pastebin/index.lua").read_text())
    return "".join(out)


def digest(text):
    return hashlib.sha256(text.encode()).hexdigest()


def load_state(root):
    path = root / "examples/pastes.json"
    state = json.loads(path.read_text()) if path.exists() else {}
    state.setdefault("pastes", {})
    return state


def save_state(root, state):
    path = root / "examples/pastes.json"
    temp = path.with_suffix(".tmp")
    temp.write_text(json.dumps(state, indent=2, sort_keys=True) + "\n")
    temp.replace(path)


def build(root, out, codes=None, base=RAW):
    """Writes <out>/<name>.lua for every example and <out>/index.lua; returns name -> text."""
    state = load_state(root)
    if codes is None:
        codes = {name: entry["code"] for name, entry in state["pastes"].items()}
    missing = [n for n in CATALOG if not (root / "examples" / n).is_dir()]
    extra = [p.name for p in (root / "examples").iterdir() if p.is_dir() and p.name not in CATALOG]
    if missing or extra:
        raise SystemExit(f"CATALOG and examples/ differ: missing {missing}, not listed {extra}")
    texts = {name: bundle(root, name) for name in PASTES}
    texts["index"] = index(root, codes, base)
    out.mkdir(parents=True, exist_ok=True)
    for name in SMALL:  # left by an earlier build, which gave each its own paste
        (out / (name + ".lua")).unlink(missing_ok=True)
    for name, text in texts.items():
        if len(text.encode()) > LIMIT:
            raise SystemExit(f"{name} is {len(text.encode())} bytes, over Pastebin's {LIMIT}: it must be split.")
        (out / (name + ".lua")).write_bytes(text.encode())
    return texts


class Refused(Exception):
    pass


class Pastebin:
    """The official API (https://pastebin.com/doc_api)."""

    def __init__(self, post=None):
        self.post = post or self._post
        self.secrets = []
        self.dev_key = self.user_key = None

    @staticmethod
    def _post(url, fields):
        request = urllib.request.Request(url, urllib.parse.urlencode(fields).encode(),
                                         {"User-Agent": "trunkline-examples"})
        with urllib.request.urlopen(request, timeout=60) as reply:
            return reply.read().decode("utf-8", "replace")

    def scrub(self, text):
        for secret in self.secrets:
            for form in (secret, urllib.parse.quote_plus(secret)):
                text = text.replace(form, "***")
        return text

    def call(self, page, fields):
        try:
            reply = self.post(API + page, fields).strip()
        except Exception as error:  # the message could carry the request
            raise Refused(self.scrub(f"{type(error).__name__}: {error}")) from None
        if reply.startswith(("Bad API request", "Post limit")):
            raise Refused(self.scrub(reply))
        return reply

    def sign_in(self, env, ask, ask_secret):
        def get(variable, prompt, hidden=True):
            value = env.get(variable) or (ask_secret if hidden else ask)(prompt)
            value = value.strip() if variable != "PASTEBIN_PASSWORD" else value
            if value:
                self.secrets.append(value)
            return value

        self.dev_key = get("PASTEBIN_DEV_KEY", "Pastebin developer key: ")
        self.user_key = env.get("PASTEBIN_USER_KEY")
        if self.user_key:
            self.secrets.append(self.user_key)
            return
        name = get("PASTEBIN_USERNAME", "Pastebin user name: ", hidden=False)
        password = get("PASTEBIN_PASSWORD", "Pastebin password: ")
        self.user_key = self.call("api_login.php", {
            "api_dev_key": self.dev_key, "api_user_name": name, "api_user_password": password})
        self.secrets.append(self.user_key)

    def paste(self, title, text, private):
        reply = self.call("api_post.php", {
            "api_dev_key": self.dev_key, "api_user_key": self.user_key, "api_option": "paste",
            "api_paste_code": text, "api_paste_name": title, "api_paste_format": "lua",
            "api_paste_private": str(private), "api_paste_expire_date": "N"})
        code = reply.rsplit("/", 1)[-1]
        if not reply.startswith("https://pastebin.com/") or not CODE.match(code):
            raise Refused("unexpected reply: " + self.scrub(reply[:200]))
        return code


def upload(root, out, client, private=0, say=print):
    """Uploads what has no code or has changed. Returns 0 when all is up to date."""
    texts = build(root, out)
    state = load_state(root)
    pending = [n for n in PASTES if state["pastes"].get(n, {}).get("sha256") != digest(texts[n])]
    for position, name in enumerate(pending):
        try:
            code = client.paste("Trunkline example: " + name, texts[name], private)
        except Refused as error:
            say(f"Pastebin refused {name}: {error}")
            say(f"{len(pending) - position} bundles and the index are left. Run upload again later "
                "(the limit is per 24 hours); what is done is kept.")
            return 1
        old = state["pastes"].get(name, {}).get("code")
        state["pastes"][name] = {"code": code, "sha256": digest(texts[name])}
        save_state(root, state)
        say(f"{name}: {code}" + (f" (replaces {old}, which you may delete)" if old else ""))

    text = build(root, out)["index"]
    entry = state["pastes"].get("index")
    if entry and entry["sha256"] == digest(text):
        say(f"Up to date. pastebin run {entry['code']}")
        return 0
    if entry:
        say(f"The index changed. The API cannot edit a paste, so keep its code by editing it by hand:\n"
            f"  1. open https://pastebin.com/edit/{entry['code']}\n"
            f"  2. replace everything with the file {out / 'index.lua'}\n"
            f"  3. save, then run: python3 scripts/pastebin.py record index {entry['code']}")
        return 2
    try:
        code = client.paste("Trunkline examples", text, private)
    except Refused as error:
        say(f"Pastebin refused the index: {error}\nRun upload again later; the bundles are done.")
        return 1
    state["pastes"]["index"] = {"code": code, "sha256": digest(text)}
    save_state(root, state)
    say(f"index: {code}\nAll uploaded. Now run: python3 scripts/pastebin.py docs, then commit examples/pastes.json")
    return 0


def record(root, out, name, code, say=print):
    if name != "index" and name not in PASTES:
        raise SystemExit(f"No such paste: {name}. One of: index, {', '.join(PASTES)}")
    if not CODE.match(code):
        raise SystemExit("A paste code is the letters and digits at the end of its address.")
    text = build(root, out)[name]
    state = load_state(root)
    state["pastes"][name] = {"code": code, "sha256": digest(text)}
    save_state(root, state)
    build(root, out)
    say(f"Recorded {name}: {code} (as holding {out / (name + '.lua')})")


def doc_files(root):
    skip = (root / "docs/api", root / "docs/contracts")
    wiki = [p for p in sorted((root / "wiki").rglob("*.md")) if p != root / "wiki/README.md"]
    return [root / "README.md", root / "examples/README.md"] + sorted(
        p for p in (root / "docs").rglob("*.md") if not any(s in p.parents for s in skip)) + wiki


def fill_docs(root, say=print):
    code = load_state(root)["pastes"].get("index", {}).get("code")
    if not code:
        say("No index code yet: run upload (or record index CODE) first.")
        return 1
    for path in doc_files(root):
        text = path.read_text() if path.exists() else ""
        if PLACEHOLDER in text:
            path.write_text(text.replace(PLACEHOLDER, code))
            say(f"filled {path.relative_to(root)}")
    return 0


def check(root, out, say=print):
    texts = build(root, out)
    state = load_state(root)["pastes"]
    problems = []
    for name, text in texts.items():
        if name not in state:
            problems.append(f"{name}: not uploaded")
        elif state[name]["sha256"] != digest(text):
            problems.append(f"{name}: changed since it was uploaded")
    for path in doc_files(root):
        if path.exists() and PLACEHOLDER in path.read_text():
            problems.append(f"{path.relative_to(root)}: still says {PLACEHOLDER}")
    for problem in problems:
        say(problem)
    return 1 if problems else 0


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", nargs="?", choices=["build", "upload", "record", "docs"])
    parser.add_argument("args", nargs="*")
    parser.add_argument("--check", action="store_true")
    parser.add_argument("--out", type=Path, default=ROOT / "build/pastebin")
    parser.add_argument("--unlisted", action="store_true",
                        help="unlisted pastes, not public (a free account holds few of these)")
    parser.add_argument("--codes", help="build: JSON file name -> code, or 'names' (tests)")
    parser.add_argument("--base-url", default=RAW, help="build: where the index fetches pastes (tests)")
    options = parser.parse_args(argv)
    out = options.out.resolve()
    if options.check:
        return check(ROOT, out)
    if options.command == "build":
        codes = None
        if options.codes == "names":  # tests: every paste's code is its name
            codes = {name: name for name in PASTES}
        elif options.codes:
            codes = json.loads(Path(options.codes).read_text())
        texts = build(ROOT, out, codes, options.base_url)
        for name, text in texts.items():
            print(f"{len(text.encode()):8d}  {name}.lua")
        print(f"{len(texts)} pastes in {out}")
        return 0
    if options.command == "upload":
        client = Pastebin()
        try:
            client.sign_in(os.environ, input, getpass.getpass)
        except Refused as error:
            print(f"Could not sign in: {error}")
            return 1
        return upload(ROOT, out, client, 1 if options.unlisted else 0)
    if options.command == "record" and len(options.args) == 2:
        record(ROOT, out, *options.args)
        return 0
    if options.command == "docs":
        return fill_docs(ROOT)
    parser.print_help()
    return 2


if __name__ == "__main__":
    sys.exit(main())
