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

            curse = full | {"curseforge": "https://curse.example/trunkline"}
            self.assertEqual([], website.build(ROOT, out, curse))
            listed = (out / "index.html").read_text(encoding="utf-8")
            self.assertEqual(2, listed.count('<a href="https://curse.example/trunkline"><b>Download on CurseForge</b>'))
            self.assertEqual(2, listed.count(jar))

            (out / "index.html").write_text(page + '<a href="gone.html">x</a>{{left}}', encoding="utf-8")
            found = website.check(ROOT, out, "https://wiki.example.com/")
            self.assertEqual(2, len([f for f in found if "gone" in f or "{{left}}" in f]), found)


if __name__ == "__main__":
    unittest.main()
