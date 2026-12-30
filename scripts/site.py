#!/usr/bin/env python3
"""Builds the Trunkline website (site/) into build/site/ for static hosting.

Pictures are the wiki's, named in PICTURES and resized at build time (needs ImageMagick: `magick`).
--check builds into a temporary folder and fails on dead links, missing pictures and unfilled placeholders.
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import html
import json
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path
from urllib.parse import quote, urlsplit

sys.path.insert(0, str(Path(__file__).resolve().parent))
from downloads import downloads  # noqa: E402

HEADLINE = "Trunkline adds the internet to Minecraft"
MARKER = ".trunkline-site"
# name in the page: (wiki picture references, the first which exists is used; widths; "sizes"; lossless)
_HALF = "(min-width: 60rem) 44rem, 100vw"
_PHONE = "(min-width: 40rem) 20rem, 50vw"
PICTURES = {
    "hero-scene": (("scene:site-website-beside-server",), (640, 1280, 1920), "100vw", False),
    "registry": (("screen:registry-find",), (640, 1260), _HALF, True),
    "customers": (("screen:router-customers", "screen:router-overview"), (640, 1260), _HALF, True),
    "town": (("scene:site-town-dusk",), (640, 1280, 1920), "100vw", False),
    "street": (("scene:site-street-cable",), (640, 1280, 1920), "100vw", False),
    "cell-home": (("screen:cellphone-home",), (480,), _PHONE, True),
    "sim": (("screen:phone-sim-hello",), (480,), _PHONE, True),
    "desk-keypad": (("screen:phone-desk-keypad",), (640,), "(min-width: 40rem) 30rem, 100vw", True),
    "telephone": (("scene:site-telephone",), (640, 1280), _HALF, False),
    "locker": (("scene:site-locker",), (640, 1280), _HALF, False),
    "fax": (("scene:site-fax",), (640, 1280), _HALF, False),
    "slots": (("screen:locker-owner-slots",), (640, 1260), _HALF, True),
    "keypad": (("screen:locker-keypad",), (512,), "16rem", True),
}
# The mod's block renders: the row under the first picture (b-) and the diagram (d-).
for _name, _item in (("b-router", "router"), ("b-switch", "network_switch"), ("b-ap", "access_point"),
                     ("b-tower", "radio_tower"), ("b-registry", "registry_node"), ("b-cell", "cellphone"),
                     ("b-phone", "phone"), ("b-fax", "fax_machine"), ("b-locker", "pickup_locker"),
                     ("b-rack", "server_rack"), ("d-cell", "cellphone"), ("d-ap", "access_point"),
                     ("d-home", "router"), ("d-provider", "router"), ("d-registry", "registry_node"),
                     ("d-server", "computercraft/computer_advanced")):
    PICTURES[_name] = ((f"item:{_item}",), (256,), "8rem", True)
# The world pictures are the ones taken for the website ("scene:site-*"). A picture which does not exist yet is left
# out together with its figure: no stand-ins.
OPTIONAL = {"hero-scene", "town", "street", "telephone", "locker", "fax"}
# The page's motion and the 3D route, built beforehand (site/scene/build.mjs) so that no node is needed here.
# name in the page: (file under site/scene, folder it goes to)
BUNDLES = {"page": ("out/page.js", ""), "scene": ("out/scene.js", ""), "atlas": ("atlas.png", "img")}
CABLE = "common/src/main/resources/assets/trunkline/textures/block/copper_cable.png"
# The logo, in this one place. Each file is used once it exists; until then the router render stands in (and the
# first picture for the sharing picture). "wordmark" replaces mark and name in the header; the page is dark.
LOGO = {
    "mark": "art/logo/trunkline.svg",
    "wordmark": "art/logo/wordmark-dark.svg",
    "favicon": "art/logo/favicon.ico",
    "share": "art/logo/social.png",  # 1200x630
}
STAND_IN = "item:router"
# The wiki's guide pages: the only ones the website may link to.
GUIDES = ("install", "first-network", "networks", "providers", "phones", "phone-company", "websites", "domains",
          "https", "phone-apps", "programs", "devices", "money", "examples", "security", "problems")
TEXT_FILES = ("index.html", "404.html")


def properties(root: Path) -> dict[str, str]:
    lines = (root / "gradle.properties").read_text(encoding="utf-8").splitlines()
    return dict(line.split("=", 1) for line in lines if "=" in line and not line.startswith("#"))


def picture_file(images: Path, ref: str) -> Path:
    kind, name = ref.split(":", 1)
    if kind == "item":
        name = name if "/" in name else f"trunkline/{name}"
    return images / kind / f"{name}.png"


def magick(*args) -> str:
    tool = shutil.which("magick")
    if not tool:
        raise SystemExit("ImageMagick is needed to size the pictures: install it so that `magick` is on PATH")
    return subprocess.run([tool, *map(str, args)], check=True, capture_output=True, text=True).stdout


def hashed(out: Path, path: Path) -> str:
    """Renames a built file after its content, so that it can be cached for ever."""
    digest = hashlib.sha256(path.read_bytes()).hexdigest()[:8]
    target = path.with_name(f"{path.stem}.{digest}{path.suffix}")
    path.replace(target)
    return target.relative_to(out).as_posix()


def pictures(root: Path, images: Path, out: Path, errors: list[str]) -> tuple[dict[str, str], dict[str, str]]:
    """Returns the <img> attributes of each picture, and the favicon and Open Graph paths."""
    (out / "img").mkdir()
    tags, other = {}, {}
    made_already: dict[tuple, str] = {}
    for name, (refs, widths, sizes, lossless) in PICTURES.items():
        source = next((f for f in (picture_file(images, r) for r in refs) if f.is_file()), None)
        if source is None:
            if name in OPTIONAL:
                continue
            errors.append(f"missing picture: {refs[-1]}")
            continue
        if (source, widths) in made_already:  # one file for a picture used twice
            tags[name] = made_already[source, widths]
            continue
        real_w, real_h = map(int, magick("identify", "-format", "%w %h", source).split())
        made = []
        for width in sorted({min(w, real_w) for w in widths}):
            target = out / "img" / f"{name}-{width}.webp"
            quality = ["-define", "webp:lossless=true"] if lossless else ["-quality", "80"]
            magick(source, "-resize", f"{width}x", "-strip", *quality, target)
            made.append((hashed(out, target), width))
        src, width = made[-1]
        lazy = 'fetchpriority="high"' if name == "hero-scene" else 'loading="lazy"'
        srcset = ", ".join(f"{path} {w}w" for path, w in made)
        tags[name] = (f'src="{src}" srcset="{srcset}" sizes="{sizes}" width="{width}" '
                      f'height="{round(real_h * width / real_w)}" {lazy} decoding="async"')
        if len(made) == 1:
            tags[name] = f'src="{src}" width="{width}" height="{round(real_h * width / real_w)}" {lazy} decoding="async"'
        made_already[source, widths] = tags[name]
    for name, path in LOGO.items():
        if (root / path).is_file():
            copy = out / "img" / f"{name}{Path(path).suffix}"
            shutil.copyfile(root / path, copy)
            other["og_image" if name == "share" else name] = hashed(out, copy)
    if "favicon" not in other:
        icon = picture_file(images, STAND_IN)
        if icon.is_file():
            magick(icon, "-resize", "64x64", "-strip", out / "img/favicon.png")
            other["favicon"] = hashed(out, out / "img/favicon.png")
        else:
            errors.append(f"missing picture: {STAND_IN}")
    other.setdefault("mark", other.get("favicon", ""))
    texture = root / CABLE
    if texture.is_file():
        shutil.copyfile(texture, out / "img/cable.png")
        other["cable"] = hashed(out, out / "img/cable.png")
    else:
        errors.append(f"missing texture: {CABLE}")
    other.setdefault("og_image", other.get("favicon", ""))
    return tags, other


def fill(text: str, values: dict[str, str], flags: dict[str, bool], tags: dict[str, str]) -> str:
    text = re.sub(r"[ \t]*<!--if (\w+)-->(.*?)<!--end-->\n?",
                  lambda m: m[2].strip("\n") + "\n" if flags[m[1]] else "", text, flags=re.S)
    text = re.sub(r'data-pic="([\w-]+)"', lambda m: tags.get(m[1], m[0]), text)
    return re.sub(r"\{\{(\w+)\}\}", lambda m: values.get(m[1], m[0]), text)


def wiki_pages(root: Path) -> set[str]:
    """The wiki pages the site may link to."""
    pages = {"index.html"} | {f"guides/{g}.html" for g in GUIDES}
    if (root / "docs/api").is_dir():
        pages.add("api/index.html")
    return pages


def not_yet_written(root: Path) -> list[str]:
    written = {re.sub(r"^\d+-", "", p.stem) for p in (root / "wiki/guides").glob("*.md")}
    return [g for g in GUIDES if g not in written]


def install_links(url: str) -> dict[str, str]:
    """The editors' own one-click links for a remote server (their documented forms), escaped for an attribute."""
    cursor = base64.b64encode(json.dumps({"url": url}).encode()).decode()
    vscode = json.dumps({"name": "trunkline", "type": "http", "url": url}, separators=(",", ":"))
    return {
        "cursor_install": "cursor://anysphere.cursor-deeplink/mcp/install?name=trunkline&amp;config="
                          + quote(cursor, safe=""),
        "vscode_install": "vscode:mcp/install?" + quote(vscode, safe=""),
    }


def download_block(release: dict, wiki: str) -> str:
    """The download, shown in the first view and again at the end."""
    e = lambda text: html.escape(text, quote=True)
    fabric, neoforge = (e(release["jars"][k]) for k in ("Fabric", "NeoForge"))
    if release["curseforge"]:
        button = (f'<p class="halves one"><a href="{e(release["curseforge"])}"><b>Download on CurseForge</b></a></p>')
        direct = f' Or the jar from GitHub: <a href="{fabric}">Fabric</a> <a href="{neoforge}">NeoForge</a>.'
    else:
        button = "".join(f'<a href="{url}"><span>Download for</span> <b>{loader}</b></a>'
                         for loader, url in (("Fabric", fabric), ("NeoForge", neoforge)))
        button, direct = f'<p class="halves">{button}</p>', ""
    return (f'<div class="get">{button}\n'
            f'<p class="for"><b>{e(release["version"])}</b> for Minecraft {e(release["minecraft"])}</p>\n'
            f'<p class="small">{release["stage"]}: back up your world. Also needed: CC: Tweaked and owo-lib, and Fabric API '
            f'on Fabric (<a href="{e(wiki)}guides/install.html">how to install</a>).{direct} '
            f'<a href="{e(release["releases"])}">All releases</a> <a href="{e(release["source"])}">Source</a></p></div>')


def check(root: Path, out: Path, wiki: str) -> list[str]:
    errors = []
    known = wiki_pages(root)
    for name in TEXT_FILES:
        text = (out / name).read_text(encoding="utf-8")
        errors += [f"{name}: unfilled placeholder {p}" for p in re.findall(r"\{\{\w*\}\}|data-pic|<!--(?:if|end)", text)]
        ids = set(re.findall(r'\sid="([^"]+)"', text))
        links = re.findall(r'\s(?:href|src|data-scene|data-atlas)="([^"]*)"', text)
        for srcset in re.findall(r'\ssrcset="([^"]*)"', text):
            links += [part.split()[0] for part in srcset.split(",")]
        for link in links:
            if link.startswith(wiki):
                page = link[len(wiki):].split("#")[0] or "index.html"
                if page not in known:
                    errors.append(f"{name}: no such wiki page: {page}")
            elif link.startswith("#"):
                if link[1:] not in ids:
                    errors.append(f"{name}: no such heading: {link}")
            elif re.match(r"(https?://|mailto:|cursor://|vscode:)", link):
                continue
            elif not link or not (out / (link.lstrip("/") or "index.html")).is_file():
                errors.append(f"{name}: dead link: {link!r}")
    # The versions on the page are the ones the README gives players.
    readme = (root / "README.md").read_text(encoding="utf-8")
    index = (out / "index.html").read_text(encoding="utf-8")
    for cell in re.findall(r"<td>(.*?)</td>", index):
        errors += [f"index.html: version {v} is not in README.md"
                   for v in re.findall(r"\d+\.\d+\.\d+[\w.+-]*", cell) if v.rstrip(".") not in readme]
    return errors


def build(root: Path, out: Path, urls: dict[str, str], images: Path | None = None,
          released: bool = True) -> list[str]:
    """Writes the site into out and returns what is wrong with it."""
    if out.exists():
        if any(out.iterdir()) and not (out / MARKER).is_file():
            raise SystemExit(f"{out} is not empty and was not made by this script; choose another --out")
        shutil.rmtree(out)
    out.mkdir(parents=True)
    (out / MARKER).write_text("made by scripts/site.py; safe to delete\n")
    props = properties(root)
    site, wiki, repo = (urls[k].rstrip("/") for k in ("site", "wiki", "repo"))
    wiki = f"{wiki}/" if wiki else "../wiki/"
    if not released:  # nothing to download or report yet: no link to the repository at all
        repo = ""
    errors: list[str] = []
    tags, other = pictures(root, images or root / "wiki/images", out, errors)
    css = (root / "site/style.css").read_text(encoding="utf-8")
    if "cable" in other:  # relative to the stylesheet, which is at the top of the site
        css = css.replace("var(--cable)", f"url({other['cable']})")
    (out / "style.css").write_text(css, encoding="utf-8")
    for name, (path, folder) in BUNDLES.items():
        source = root / "site/scene" / path
        if source.is_file():
            copy = out / folder / source.name
            shutil.copyfile(source, copy)
            other[name] = hashed(out, copy)
        else:
            errors.append(f"missing file: site/scene/{path}")
    mcp = urls.get("mcp", "").rstrip("/")
    if mcp:
        mcp += "/mcp"
        shutil.copyfile(root / "site/copy.js", out / "copy.js")
        other |= {"mcp": mcp, "js": hashed(out, out / "copy.js"), **install_links(mcp)}
    release = downloads(props | {"released": "true"}, repo, urls.get("curseforge", "")) if released else None
    if release:
        other["download"] = download_block(release, wiki)
    values = {"headline": HEADLINE, "site": site, "wiki": wiki, "repo": repo, "css": hashed(out, out / "style.css"),
              "version": props["mod_version"], "minecraft": props["minecraft_version"], **other}
    flags = {"released": bool(release), "mcp": bool(mcp), "site": bool(site), "repo": bool(repo), "norepo": not repo,
             "unreleased": not released, "wordmark": "wordmark" in other, "nowordmark": "wordmark" not in other,
             **{name.split("-")[-1]: name in tags for name in OPTIONAL}}
    for name in TEXT_FILES:
        (out / name).write_text(fill((root / "site" / name).read_text(encoding="utf-8"), values, flags, tags),
                                encoding="utf-8")
    robots = "User-agent: *\nAllow: /\n"
    if site:
        robots += f"Sitemap: {site}/sitemap.xml\n"
        (out / "sitemap.xml").write_text(
            '<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n'
            f"<url><loc>{site}/</loc></url>\n</urlset>\n", encoding="utf-8")
    (out / "robots.txt").write_text(robots, encoding="utf-8")
    shutil.copyfile(root / "deploy/site/_headers", out / "_headers")
    (out / ".assetsignore").write_text(f"{MARKER}\n")
    return errors + check(root, out, wiki)


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--check", action="store_true", help="check only, keep nothing")
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parent.parent)
    parser.add_argument("--out", type=Path, help="default: build/site")
    parser.add_argument("--images", type=Path, help="pictures to use; default: wiki/images")
    for name in ("site", "wiki", "repo", "mcp", "curseforge"):
        parser.add_argument(f"--{name}-url", help=f"default: {name}_url in gradle.properties")
    parser.add_argument("--print-host", choices=("site", "wiki"), help="print the host name of that address and stop")
    args = parser.parse_args(argv)
    props = properties(args.root)
    urls = {name: (props.get(f"{name}_url", "") if (value := getattr(args, f"{name}_url")) is None else value).strip()
            for name in ("site", "wiki", "repo", "mcp", "curseforge")}
    for name, url in urls.items():
        if url and not re.fullmatch(r"https?://[^\s\"'<>]+", url):
            raise SystemExit(f"{name}_url must start with https:// : {url}")
    if args.print_host:
        print(urlsplit(urls[args.print_host]).hostname or "")
        return 0
    with tempfile.TemporaryDirectory() as temp:
        out = Path(temp) / "site" if args.check else args.out or args.root / "build/site"
        errors = build(args.root, out, urls, args.images, released=props.get("released", "true").strip() != "false")
        if errors:
            print(f"{len(errors)} problems:", file=sys.stderr)
            for error in errors:
                print(f"  {error}", file=sys.stderr)
            return 1
        files = [p for p in out.rglob("*") if p.is_file() and p.name not in (MARKER, ".assetsignore", "_headers")]
        total = sum(p.stat().st_size for p in files)
        if missing := not_yet_written(args.root):
            print(f"note: linked wiki guides not written yet: {', '.join(missing)}")
        print(f"site check passed: {len(files)} files, {total / 1024:.0f} KiB")
        if not args.check:
            print(f"wrote {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
