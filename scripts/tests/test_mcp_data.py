import contextlib
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "scripts"))
import mcp_data  # noqa: E402

WIKI = "https://wiki.example.com"
PAGE = ('<!DOCTYPE html><html><head><title>Alpha - Trunkline wiki</title></head><body><nav>menu</nav><main>'
        '<article><h1>Alpha</h1><p class="lead">First thing.</p>'
        '<nav class="toc"><a href="#use">Use</a></nav>'
        '<h2 id="use">How to <code>use</code></h2><p>See <a href="../guides/start.html#one">the <strong>guide'
        '</strong></a>, <a href="index.html">all items</a> &amp; more.<br></p>'
        '<ol><li>First<ul><li>inner</li></ul></li><li>Second</li></ol>'
        '<table><thead><tr><th>Mod</th><th>Fabric</th></tr></thead><tbody><tr><td>a|b</td><td>2</td></tr></tbody>'
        '</table><pre><code>local a = 1\n  print(a &lt; 2)</code></pre>'
        '<div class="recipe"><div class="craft"><table><tr><td>grid</td></tr></table></div><p>Makes 1 Alpha.</p></div>'
        '<ul><li><a href="alpha.html">Alpha</a><span>Its purpose.</span></li></ul>'
        '<h2 id="end">End</h2><p><img src="x.png" alt="picture">Done.</p></article></main>'
        '<footer>foot</footer></body></html>')
API_PAGE = ('<!DOCTYPE html><main><h1>trunkline.net</h1><h2 id="trunkline.net.Conn">Conn</h2>'
            '<h3 id="Conn.receive"><code>Conn:receive(n?)</code></h3><p>Reads.</p></main>')
FUNCTION = {"name": "receive", "method": True, "args": ["n"], "private": False, "description": "Reads.",
            "params": [{"name": "n", "type": "integer", "optional": True, "doc": ""}],
            "returns": [{"name": "data", "type": "string?", "doc": ""}], "fails": ["closed"], "on": [],
            "waits": True, "unstable": "", "examples": [{"code": "c:receive()", "mode": "run", "reason": ""}]}
API = {"format": 1, "errorCodes": {"closed": "It is closed."}, "entries": [{
    "file": "net.lua", "name": "net", "kind": "module", "summary": "Sockets.", "on": ["computer"],
    "classes": [{"name": "trunkline.net.Conn", "parents": [],
                 "functions": [FUNCTION, {**FUNCTION, "name": "_fill", "private": True}]}]}]}


class McpData(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.put("gradle.properties", f"mod_version=9.9\nminecraft_version=1.21.1\nwiki_url={WIKI}/\n"
                                      "mcp_url=https://mcp.example.com\n")
        self.put("build/wiki/items/alpha.html", PAGE)
        self.put("build/wiki/api/net.html", API_PAGE)
        self.put("build/wiki/404.html", "<main><h1>Not found</h1></main>")
        self.put("build/wiki/api.json", json.dumps(API))

    def put(self, path: str, text: str):
        target = self.root / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")

    def run_main(self, *extra):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            self.assertEqual(mcp_data.main(["--root", str(self.root), *extra]), 0)
        return out.getvalue()

    def data(self):
        self.run_main()
        return json.loads((self.root / "build/mcp/data.json").read_text(encoding="utf-8"))

    def test_every_built_page_but_the_missing_one(self):
        data = self.data()
        self.assertEqual([p["id"] for p in data["pages"]], ["api/net", "items/alpha"])
        self.assertEqual(data["wikiUrl"], WIKI)
        self.assertEqual((data["version"], data["minecraft"]), ("9.9", "1.21.1"))
        page = data["pages"][1]
        self.assertEqual((page["kind"], page["title"], page["summary"], page["url"]),
                         ("item", "Alpha", "First thing.", f"{WIKI}/items/alpha"))

    def test_markdown(self):
        text = self.data()["pages"][1]["text"]
        self.assertIn("## How to `use`", text)
        self.assertIn(f"See [the **guide**]({WIKI}/guides/start#one), [all items]({WIKI}/items/) & more.", text)
        self.assertIn("1. First\n   - inner\n2. Second", text)
        self.assertIn("| Mod | Fabric |\n| --- | --- |\n| a\\|b | 2 |", text)
        self.assertIn("```lua\nlocal a = 1\n  print(a < 2)\n```", text)
        self.assertIn("Makes 1 Alpha.", text)
        self.assertIn(f"- [Alpha]({WIKI}/items/alpha): Its purpose.", text)
        for gone in ("menu", "foot", "grid", "picture", "(#use)"):
            self.assertNotIn(gone, text)

    def test_headings_mark_their_sections(self):
        page = self.data()["pages"][1]
        start, end, level, heading = page["anchors"]["use"]
        self.assertEqual((level, heading), (2, "How to use"))
        self.assertTrue(page["text"][start:end].startswith("## How to `use`"))
        self.assertNotIn("## End", page["text"][start:end])
        start, end = page["anchors"]["end"][:2]
        self.assertEqual(page["text"][start:end], "## End\n\nDone.\n")

    def test_functions_are_named_like_the_reference(self):
        data = self.data()
        self.assertEqual(len(data["functions"]), 1, "private functions stay out")
        function = data["functions"][0]
        self.assertEqual((function["id"], function["name"], function["signature"], function["require"]),
                         ("api/net#Conn.receive", "Conn:receive", "Conn:receive(n?)", "trunkline.net"))
        self.assertEqual(function["errors"], ["closed"])
        self.assertEqual(function["on"], ["computer"])
        self.assertEqual(function["examples"], ["c:receive()"])
        self.assertEqual(data["modules"][0]["name"], "trunkline.net")

    def test_a_function_without_its_place_on_a_page_fails(self):
        self.put("build/wiki/api/net.html", "<main><h1>trunkline.net</h1></main>")
        with self.assertRaises(SystemExit) as raised:
            self.data()
        self.assertIn("api/net#Conn.receive", str(raised.exception))

    def test_needs_the_built_wiki_and_its_address(self):
        (self.root / "build/wiki/api.json").unlink()
        with self.assertRaises(SystemExit):
            self.data()
        self.put("gradle.properties", "mod_version=9.9\n")
        with self.assertRaises(SystemExit):
            self.data()

    def test_no_local_paths(self):
        self.put("build/wiki/items/alpha.html", "<main><h1>A</h1><p>/Users/somebody/file</p></main>")
        with self.assertRaises(SystemExit):
            self.data()

    def test_host_name(self):
        self.assertEqual(self.run_main("--print-host").strip(), "mcp.example.com")


if __name__ == "__main__":
    unittest.main()
