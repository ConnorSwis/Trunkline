import contextlib
import io
import json
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "scripts"))
import wiki  # noqa: E402

PNG = b"\x89PNG\r\n\x1a\n0000"
ASSETS = "common/src/main/resources/assets/trunkline"
DATA = "common/src/main/resources/data/trunkline"


class Project(unittest.TestCase):
    """A small project of one block and one item, complete and passing; each test breaks one thing."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.put("gradle.properties", "mod_version=9.9\nminecraft_version=1.21.1\n")
        self.put(wiki.JAVA + "ModContent.java",
                 'Block A = block("alpha", new Block());\nItem B = item("beta", new Item());\n')
        self.put(ASSETS + "/lang/en_us.json", json.dumps(
            {"block.trunkline.alpha": "Alpha Block", "item.trunkline.beta": "Beta <Thing>"}))
        self.put(DATA + "/recipe/alpha.json", json.dumps({
            "type": "minecraft:crafting_shaped", "pattern": ["II", "B "],
            "key": {"I": {"item": "minecraft:iron_ingot"}, "B": {"item": "trunkline:beta"}},
            "result": {"id": "trunkline:alpha", "count": 2}}))
        self.put("wiki/items/alpha.md", self.page("See [[beta]] and [the guide](guide:start#step-one)."))
        self.put("wiki/items/beta.md", self.page("Use it.", "no-recipe: Found, not made."))
        self.put("wiki/guides/01-start.md",
                 "---\ntitle: Start\npurpose: Begin.\n---\n\n## Step one\n\n1. Place [[alpha]].\n\n"
                 '   ![The block placed](scene:placed "Placed")\n\n2. Read [more](doc:ADMIN.md#deep-part).\n')
        self.put("docs/ADMIN.md", "# More\n\n## Deep part\n\nBack to [this](#deep-part) and [code](../x.java).\n")
        self.pictures = [{"id": "trunkline/alpha", "kind": "item", "shows": "a"},
                         {"id": "trunkline/beta", "kind": "item", "shows": "b"},
                         {"id": "minecraft/iron_ingot", "kind": "item", "name": "Iron Ingot", "shows": "i"},
                         {"id": "placed", "kind": "scene", "shows": "p"}]
        self.list_pictures()
        for entry in self.pictures:
            self.put(f"wiki/images/{entry['kind']}/{entry['id']}.png", PNG)
        self.put("wiki/images/NOTICE.md", "- item/minecraft/iron_ingot.png: Mojang\n")
        shutil.copytree(REPO / "wiki/theme", self.root / "wiki/theme")

    def put(self, path, content):
        file = self.root / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_bytes(content if isinstance(content, bytes) else content.encode())

    def list_pictures(self):
        self.put("wiki/pictures.json", json.dumps({"pictures": self.pictures}))

    def page(self, body, extra=""):
        return f"---\npurpose: A thing.\ngroup: parts\n{extra}\n---\n\n## How to use\n\n{body}\n"

    def build(self, allow=False):
        site = wiki.Site(self.root, allow)
        site.build()
        return site

    def assertFails(self, text, **kwargs):
        errors = self.build(**kwargs).errors
        self.assertTrue(any(text in e for e in errors), errors)

    def reference(self, functions):
        """Adds API definitions with one module of so many functions, and builds."""
        import api_reference
        module = ("---@meta trunkline.demo\n--- On: computer\n---\n--- Uses `demo`\n--- files. More text.\n\n"
                  "--- The module.\n---@class trunkline.demo\nlocal demo = {}\n\n")
        module += "".join(f"--- Does `thing` {n}. And more.\nfunction demo.call{n}() end\n\n"
                          for n in range(functions))
        self.put("docs/api/demo.lua", module)
        self.put("docs/api/pending.txt", "")
        self.put(api_reference.ROM_MODULES + "/demo.lua", "return {}\n")
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(0, api_reference.main(["--root", str(self.root)]))
        site = self.build()
        self.assertEqual([], site.errors)
        return site

    def test_api_summaries_show_code_and_search_is_plain(self):
        site = self.reference(2)
        self.assertIn('<p class="lead">Uses <code>demo</code> files.</p>', site.pages["api/demo.html"])
        self.assertIn("<span>Uses <code>demo</code> files.</span>", site.pages["api/index.html"])
        hits = {entry["u"]: entry["s"] for entry in site.search}
        self.assertEqual("Uses demo files.", hits["api/demo.html"])
        self.assertEqual("Does thing 0.", hits["api/demo.html#demo.call0"])

    def test_api_function_list_is_grouped_and_folds(self):
        page = self.reference(3).pages["api/demo.html"]
        nav = page[page.index('<nav class="toc" id="contents"'):]
        nav = nav[:nav.index("</nav>")]
        self.assertNotIn("<details", nav)
        self.assertNotIn("<li", nav)
        self.assertIn('<a href="#trunkline.demo">Functions</a></strong> <a href="#demo.call0">call0</a> <a', nav)
        self.assertIn('<a class="to-list" href="#contents">', page)
        page = self.reference(13).pages["api/demo.html"]
        self.assertIn('<nav class="toc" id="contents" aria-label="On this page"><details>'
                      "<summary>On this page: 13 functions</summary>", page)

    def test_complete_project_builds(self):
        site = self.build()
        self.assertEqual([], site.errors)
        out = self.root / "build/wiki"
        self.assertEqual(0, wiki.main(["--root", str(self.root)]))
        self.assertTrue((out / "index.html").is_file())
        self.assertTrue((out / "images/scene/placed.png").is_file())
        self.assertTrue((out / "ref/ADMIN.html").is_file())
        page = (out / "items/alpha.html").read_text()
        self.assertIn("Alpha Block", page)
        self.assertIn("Top row: Iron Ingot, Iron Ingot, empty.", page)
        self.assertIn("Makes 2 Alpha Block.", page)
        self.assertIn('href="../guides/start.html#step-one"', page)
        self.assertIn("Beta &lt;Thing&gt;", page)
        self.assertNotIn("<Thing>", page)
        self.assertIn("Guides which use it", page)
        self.assertIn("Used to make", (out / "items/beta.html").read_text())
        self.assertNotIn("fetch(", (out / "assets/search.js").read_text())
        for html_page in out.rglob("*.html"):
            text = html_page.read_text()
            self.assertNotIn('src="/', text)
            self.assertNotIn('src="http', text)
            self.assertNotIn('href="/', text)

    def test_guides_are_grouped(self):
        self.put("wiki/guides/30-deep.md", "---\ntitle: Sites\npurpose: All of it.\ngroup: Websites\n---\n\n"
                 "1. A step.\n\n![a](scene:placed)\n")
        self.put("docs/api/pending.txt", "")
        self.put("docs/api/generated/trunkline-lua-types.zip", b"PK")
        self.put("wiki/guides/02-start-too.md",
                 "---\ntitle: Later\npurpose: p\ngroup: Networks\n---\n\n1. A step.\n\n![a](scene:placed)\n")
        self.assertNotIn("downloads/trunkline-lua-types.zip", self.build().copies)
        site = wiki.Site(self.root, extras=True)
        site.build()
        self.assertEqual([], site.errors)
        listed = site.pages["guides/index.html"]
        order = [listed.index(f'id="{g}"') for g in ("networks", "websites", "help")]
        self.assertEqual(sorted(order), order)
        self.assertIn("downloads/trunkline-lua-types.zip", site.copies)

    def test_front_page_lists_each_guide_once(self):
        front = self.build().pages["index.html"]
        self.assertEqual(1, front.count('href="guides/start.html"'))
        self.assertIn('class="banner"', self.front_with_scene())

    def front_with_scene(self):
        self.pictures.append({"id": "first-network-layout", "kind": "scene", "shows": "n"})
        self.list_pictures()
        self.put("wiki/images/scene/first-network-layout.png", PNG)
        return self.build().pages["index.html"]

    def test_what_is_not_released_is_left_out(self):
        self.put("wiki/items/beta.md", self.page(
            "Always.\n<!-- extras -->\nRun pastebin run x.\n<!-- /extras -->\n<!-- no-extras -->\nWrite your own."
            "\n<!-- /no-extras -->\nSee <!-- extras -->the list<!-- /extras -->.", "no-recipe: r."))
        self.put("wiki/guides/43-ex.md", "<!-- extras -->\n---\ntitle: Ex\npurpose: p\ngroup: Help\n---\n\n1. a\n\n"
                 "![a](scene:placed)\n<!-- /extras -->\n")
        hidden = self.build()
        self.assertEqual([], hidden.errors)
        page = hidden.pages["items/beta.html"]
        self.assertIn("Write your own.", page)
        self.assertNotIn("pastebin", page)
        self.assertNotIn("guides/ex.html", hidden.pages)
        shown = wiki.Site(self.root, extras=True)
        shown.build()
        self.assertEqual([], shown.errors)
        self.assertIn("pastebin run x.", shown.pages["items/beta.html"])
        self.assertNotIn("Write your own.", shown.pages["items/beta.html"])
        self.assertIn("guides/ex.html", shown.pages)

    def test_a_named_extra_fails_the_check(self):
        for words in ("Run pastebin now.", "See /x/pbxd.", "In examples/mail."):
            with self.subTest(words=words):
                self.put("wiki/items/beta.md", self.page(words, "no-recipe: r."))
                self.assertFails("names what is not released")

    def test_only_reference_documents_are_published(self):
        self.put("docs/HANDBOOK.md", "# Handbook\n")
        self.put("docs/ADMIN.md", "# More\n\n## Deep part\n\nSee [the handbook](HANDBOOK.md).\n")
        site = self.build()
        self.assertEqual([], site.errors)
        self.assertNotIn("ref/HANDBOOK.html", site.pages)
        self.assertIn("the handbook", site.pages["ref/ADMIN.html"])
        self.put("wiki/items/beta.md", self.page("[x](doc:HANDBOOK.md)", "no-recipe: r."))
        self.assertFails("dead link")

    def test_unknown_guide_group(self):
        text = (self.root / "wiki/guides/01-start.md").read_text().replace("purpose: Begin.", "purpose: B.\ngroup: X")
        self.put("wiki/guides/01-start.md", text)
        self.assertFails("group must be one of")

    def test_addresses_of_the_website_and_the_wiki(self):
        plain = self.build()
        self.assertIn("404.html", plain.pages)
        self.assertNotIn("sitemap.xml", plain.pages)
        self.assertNotIn(">Trunkline</a>", plain.pages["index.html"])
        self.assertNotIn("canonical", plain.pages["index.html"])
        self.put("gradle.properties", "mod_version=9.9\nminecraft_version=1.21.1\n"
                 "site_url=https://example.com\nwiki_url=https://wiki.example.com/\n")
        site = self.build()
        self.assertEqual([], site.errors)
        self.assertIn('<a href="https://example.com">Trunkline</a>', site.pages["items/alpha.html"])
        self.assertIn('rel="canonical" href="https://wiki.example.com/items/alpha"', site.pages["items/alpha.html"])
        self.assertIn('rel="canonical" href="https://wiki.example.com/"', site.pages["index.html"])
        self.assertIn('<base href="https://wiki.example.com/">', site.pages["404.html"])
        self.assertIn("<loc>https://wiki.example.com/items/alpha</loc>", site.pages["sitemap.xml"])
        # The addresses Cloudflare serves: no .html and no index, which it would only redirect from.
        self.assertIn("<loc>https://wiki.example.com/items/</loc>", site.pages["sitemap.xml"])
        self.assertIn('rel="canonical" href="https://wiki.example.com/items/"', site.pages["items/index.html"])
        self.assertNotIn(".html</loc>", site.pages["sitemap.xml"])
        self.assertNotIn("404.html", site.pages["sitemap.xml"])

    def test_mcp_section_takes_its_address_from_mcp_url(self):
        text = "a\n<!-- mcp -->\nadd MCP_URL\n<!-- /mcp -->\nb\n"
        site = self.build()
        self.assertEqual("a\nb\n", site.with_mcp(text))
        site.facts.props["mcp_url"] = "https://mcp.example.com/"
        self.assertEqual("a\nadd https://mcp.example.com/mcp\nb\n", site.with_mcp(text))

    def test_download_links_only_when_released(self):
        base = "mod_version=1.0-alpha.1\nminecraft_version=1.21.1\nrepo_url=https://git.example/x/y\n"
        self.put("gradle.properties", base + "released=false\n")
        self.assertNotIn(".jar", self.build().pages["index.html"])
        self.put("gradle.properties", base + "released=true\n")
        front = self.build().pages["index.html"]
        self.assertIn("releases/download/v1.0-alpha.1/trunkline-fabric-1.21.1-1.0-alpha.1.jar", front)
        self.assertNotIn("CurseForge", front)
        curse = base + "released=true\ncurseforge_url=https://curse.example/t\ncurseforge_fabric_file=11\n"
        self.put("gradle.properties", curse)  # one file id is missing: GitHub only
        self.assertNotIn("CurseForge", self.build().pages["index.html"])
        self.put("gradle.properties", curse + "curseforge_neoforge_file=22\n")
        front = self.build().pages["index.html"]
        for loader, file in (("Fabric", 11), ("NeoForge", 22)):
            self.assertIn(f'href="https://curse.example/t/files/{file}" rel="noreferrer">'
                          f"Download for {loader} on CurseForge</a>", front)
        self.assertNotIn('href="https://curse.example/t"', front)
        self.assertLess(front.index("curse.example/t/files/22"), front.index("releases/download/"))

    def test_logo_is_in_the_header_and_the_head(self):
        self.assertNotIn('rel="icon"', self.build().pages["index.html"])
        for name in wiki.LOGO.values():
            self.put(f"art/logo/{name}", b"x")
        self.put("gradle.properties", "mod_version=9.9\nwiki_url=https://wiki.example.com\n")
        site = self.build()
        self.assertEqual([], site.errors)
        page = site.pages["items/alpha.html"]
        self.assertIn('<link rel="icon" href="../assets/favicon.ico">', page)
        self.assertIn('<img src="../assets/trunkline.svg" alt=""', page)
        self.assertIn('content="https://wiki.example.com/assets/social.png"', page)
        self.assertIn("assets/social.png", site.copies)

    def test_check_writes_nothing(self):
        self.assertEqual(0, wiki.main(["--root", str(self.root), "--check"]))
        self.assertFalse((self.root / "build").exists())

    def test_item_without_page(self):
        (self.root / "wiki/items/beta.md").unlink()
        self.assertFails("no page for Beta")

    def test_missing_pages_are_listed_when_allowed(self):
        (self.root / "wiki/items/beta.md").unlink()
        self.put("wiki/items/alpha.md", self.page("[later](guide:later#part)"))
        site = wiki.Site(self.root, allow_missing_pages=True)
        site.build()
        self.assertEqual([], site.errors)
        self.assertEqual(["items/beta.md", "guides/NN-later.md"], site.missing_pages)
        self.assertFails("dead link")

    def test_picture_of_an_item_which_is_gone(self):
        self.pictures.append({"id": "trunkline/gamma", "kind": "item", "shows": "g"})
        self.list_pictures()
        self.assertFails("the mod has no such item", allow=True)

    def test_page_without_item(self):
        self.put("wiki/items/gamma.md", self.page("x"))
        self.assertFails("no such item")

    def test_item_without_recipe_or_reason(self):
        self.put("wiki/items/beta.md", self.page("Use it."))
        self.assertFails("no recipe in the data and no 'no-recipe:' reason")

    def test_missing_picture_fails_unless_allowed(self):
        (self.root / "wiki/images/scene/placed.png").unlink()
        self.assertFails("picture is missing")
        site = self.build(allow=True)
        self.assertEqual([], site.errors)
        self.assertEqual(["images/scene/placed.png"], site.missing)
        self.assertIn('aria-label="The block placed"', site.pages["guides/start.html"])

    def test_unlisted_picture(self):
        self.pictures.pop()
        self.list_pictures()
        self.assertFails("not listed in wiki/pictures.json", allow=True)

    def test_third_party_picture_needs_notice(self):
        self.put("wiki/images/NOTICE.md", "nothing\n")
        self.assertFails("not listed in images/NOTICE.md")

    def test_dead_links(self):
        for link in ("item:gamma", "guide:nowhere", "guide:start#nowhere", "doc:NONE.md", "doc:ADMIN.md#none",
                     "#none", "../x.html"):
            with self.subTest(link=link):
                self.put("wiki/items/beta.md", self.page(f"[x]({link})", "no-recipe: r."))
                self.assertFails("dead link")

    def test_missing_alt_text(self):
        self.put("wiki/items/beta.md", self.page("![](scene:placed)", "no-recipe: r."))
        self.assertFails("has no alt text")

    def test_guide_needs_steps_and_picture(self):
        self.put("wiki/guides/01-start.md", "---\ntitle: Start\npurpose: Begin.\n---\n\n## Step one\n\nText.\n")
        self.assertFails("numbered steps")
        self.assertFails("at least one picture")

    def test_local_path_is_refused(self):
        self.put("wiki/items/beta.md", self.page("Look in /Users/someone/x.", "no-recipe: r."))
        self.assertFails("local file path")

    def test_out_folder_of_others_is_not_deleted(self):
        self.put("keep/file.txt", "mine")
        with self.assertRaises(SystemExit):
            wiki.main(["--root", str(self.root), "--out", str(self.root / "keep")])
        self.assertTrue((self.root / "keep/file.txt").is_file())


class Markdown(unittest.TestCase):
    def render(self, text):
        return wiki.Markdown(lambda h, l: f"<a {h}>{l}</a>", lambda *a: "<img>", lambda r: f"[{r}]").render(text)

    def test_step_with_code_and_nested_list(self):
        out = self.render("1. Run:\n\n   ```\n   ip\n   ```\n\n   - one\n2. Done **now**.")
        self.assertEqual(1, out.count("<ol>"))
        self.assertIn("<code>ip</code></pre>", out)
        self.assertIn("<ul><li>one</li></ul>", out)
        self.assertIn("<li>Done <strong>now</strong>.</li></ol>", out)

    def test_table_with_pipes_in_code_and_empty_cell(self):
        out = self.render("| a | b |\n|---|---|\n| `x|y` |  |")
        self.assertIn("<td><code>x|y</code></td><td></td>", out)

    def test_html_is_escaped(self):
        self.assertEqual("<p>&lt;script&gt; <code>&lt;b&gt;</code></p>", self.render("<script> `<b>`"))


class RealFacts(unittest.TestCase):
    """The facts read from this repository."""

    @classmethod
    def setUpClass(cls):
        cls.errors = wiki.Errors()
        cls.facts = wiki.Facts(REPO, cls.errors)

    def test_read_without_errors(self):
        self.assertEqual([], self.errors)

    def test_every_named_item_is_found(self):
        lang = json.loads((REPO / ASSETS / "lang/en_us.json").read_text())
        named = {k.split(".")[2] for k in lang if k.startswith(("block.trunkline.", "item.trunkline."))
                 and len(k.split(".")) == 3}
        self.assertEqual(named, set(self.facts.items))

    def test_peripheral_methods(self):
        self.assertEqual(set(wiki.PERIPHERALS), set(self.facts.peripherals))
        kind, methods = self.facts.peripherals["router"]
        self.assertEqual("trunkline_router", kind)
        self.assertTrue({"ports", "setPort", "factoryReset", "info"} <= set(methods))
        for name, (_, found) in self.facts.peripherals.items():
            self.assertGreater(len(found), 1, name)

    def test_picture_list_covers_items_and_ingredients(self):
        site = wiki.Site(REPO, True)
        wanted = {f"trunkline/{n}" for n in self.facts.items}
        wanted |= {g.replace(":", "/") for r in self.facts.recipes for g in r["grid"] if g}
        self.assertEqual(set(), wanted - {i for k, i in site.pictures if k == "item"})


if __name__ == "__main__":
    unittest.main()
