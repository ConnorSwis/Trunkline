import contextlib
import importlib.util
import io
import shutil
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
# Loaded by path: the standard library has its own module named site.
spec = importlib.util.spec_from_file_location("trunkline_site", ROOT / "scripts/site.py")
website = importlib.util.module_from_spec(spec)
spec.loader.exec_module(website)


@unittest.skipUnless(shutil.which("magick"), "needs ImageMagick")
class SiteTest(unittest.TestCase):
    def test_builds_with_and_without_addresses(self):
        with tempfile.TemporaryDirectory() as temp, contextlib.redirect_stdout(io.StringIO()):
            out = Path(temp) / "site"
            bare = {"site": "", "wiki": "", "repo": ""}
            self.assertEqual([], website.build(ROOT, out, bare))
            page = (out / "index.html").read_text(encoding="utf-8")
            self.assertIn('href="../wiki/index.html"', page)
            self.assertNotIn(">Download<", page)
            self.assertNotIn('rel="canonical"', page)

            full = {"site": "https://example.com", "wiki": "https://wiki.example.com",
                    "repo": "https://git.example/x/y", "mcp": "https://mcp.example.com/"}
            self.assertEqual([], website.build(ROOT, out, full))
            page = (out / "index.html").read_text(encoding="utf-8")
            self.assertIn('href="https://git.example/x/y/releases"', page)
            self.assertIn('<link rel="canonical" href="https://example.com/">', page)
            self.assertTrue((out / "sitemap.xml").is_file())
            self.assertIn("claude mcp add --transport http trunkline https://mcp.example.com/mcp<", page)
            self.assertRegex(page, r'<script src="copy\.[0-9a-f]{8}\.js" defer>')

            self.assertEqual([], website.build(ROOT, out, full, released=False))
            early = (out / "index.html").read_text(encoding="utf-8")
            self.assertIn("Not released yet", early)
            self.assertNotIn(".jar", early)
            self.assertNotIn("git.example", early)

            version = website.properties(ROOT)["mod_version"]
            jar = f'href="https://git.example/x/y/releases/download/v{version}/trunkline-fabric-1.21.1-{version}.jar"'
            self.assertEqual(2, page.count(jar))
            self.assertEqual(2, page.count(f"trunkline-neoforge-1.21.1-{version}.jar"))
            self.assertNotIn("CurseForge", page)
            self.assertNotIn("Not released yet", page)

            props = website.properties(ROOT)
            curse = full | {"curseforge": "https://curse.example/trunkline"}
            self.assertEqual([], website.build(ROOT, out, curse))
            listed = (out / "index.html").read_text(encoding="utf-8")
            for loader in ("Fabric", "NeoForge"):
                file = props[f"curseforge_{loader.lower()}_file"]
                self.assertEqual(2, listed.count(
                    f'<a href="https://curse.example/trunkline/files/{file}"><span>Download for</span> '
                    f"<b>{loader}</b> <span>on CurseForge</span></a>"))
            self.assertNotIn('href="https://curse.example/trunkline"', listed)
            self.assertEqual(2, listed.count(jar))

            # the motion and the 3D route: our own hashed files, cached for ever, under a policy without loopholes
            self.assertRegex(page, r'<script type="module" src="page\.[0-9a-f]{8}\.js">')
            self.assertRegex(page, r'data-scene="scene\.[0-9a-f]{8}\.js" data-atlas="img/atlas\.[0-9a-f]{8}\.png"')
            headers = (out / "_headers").read_text(encoding="utf-8")
            for rule in ("/page.*", "/scene.*"):
                self.assertIn(rule + "\n  Cache-Control: public, max-age=31536000, immutable", headers)
            self.assertIn("script-src 'self';", headers)
            self.assertNotIn("unsafe-", headers)
            self.assertIn('<ol class="route">', page)

            (out / "index.html").write_text(page + '<a href="gone.html">x</a>{{left}}', encoding="utf-8")
            found = website.check(ROOT, out, "https://wiki.example.com/")
            self.assertEqual(2, len([f for f in found if "gone" in f or "{{left}}" in f]), found)

    def test_curseforge_needs_the_page_and_both_files(self):
        props = {"released": "true", "repo_url": "https://git.example/x/y", "mod_version": "1.0",
                 "minecraft_version": "1.21.1", "curseforge_url": "https://curse.example/t/",
                 "curseforge_fabric_file": "11", "curseforge_neoforge_file": "22"}
        self.assertEqual({"Fabric": "https://curse.example/t/files/11", "NeoForge": "https://curse.example/t/files/22"},
                         website.downloads(props)["curseforge"])
        for name in ("curseforge_url", "curseforge_fabric_file", "curseforge_neoforge_file"):
            release = website.downloads(props | {name: ""})
            self.assertEqual({}, release["curseforge"], name)
            block = website.download_block(release, "../wiki/")
            self.assertNotIn("CurseForge", block, name)
            self.assertIn(f'<a href="{release["jars"]["Fabric"]}"><span>Download for</span> <b>Fabric</b></a>', block)

    def test_readme_links_this_versions_files(self):
        release = website.downloads(website.properties(ROOT))
        readme = (ROOT / "README.md").read_text(encoding="utf-8")
        for url in (release or {}).get("curseforge", {}).values():
            self.assertIn(f"]({url})", readme)


if __name__ == "__main__":
    unittest.main()
