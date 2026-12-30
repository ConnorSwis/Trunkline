import contextlib
import io
import json
import shutil
import sys
import tempfile
import unittest
import urllib.parse
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "scripts"))
import pastebin  # noqa: E402

SECRETS = {"PASTEBIN_DEV_KEY": "DEVKEY-123", "PASTEBIN_USERNAME": "someone-9",
           "PASTEBIN_PASSWORD": "p@ss word+&"}
USER_KEY = "SESSION-456"


class Site:
    """Stands in for pastebin.com's API."""

    def __init__(self, limit=1000):
        self.limit, self.pastes, self.error = limit, [], None

    def __call__(self, url, fields):
        if self.error:
            raise OSError(f"{self.error} {urllib.parse.urlencode(fields)} {fields}")
        if url.endswith("api_login.php"):
            return USER_KEY
        if len(self.pastes) >= self.limit:
            return "Post limit, maximum pastes per 24h reached"
        self.pastes.append(fields)
        return f"https://pastebin.com/code{len(self.pastes)}"


class Pastes(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        shutil.copytree(REPO / "examples", self.root / "examples",
                        ignore=shutil.ignore_patterns("pastes.json"))
        shutil.copytree(REPO / "scripts/pastebin", self.root / "scripts/pastebin")
        self.out = self.root / "out"
        self.said = []

    def upload(self, site):
        client = pastebin.Pastebin(site)
        client.sign_in(SECRETS, self.fail, self.fail)
        return pastebin.upload(self.root, self.out, client, say=self.said.append)

    def state(self):
        return json.loads((self.root / "examples/pastes.json").read_text())["pastes"]

    def no_secrets(self):
        texts = ["\n".join(self.said)] + [p.read_text() for p in self.root.rglob("*") if p.is_file()]
        for secret in [*SECRETS.values(), USER_KEY]:
            for text in texts:
                self.assertNotIn(secret, text)
                self.assertNotIn(urllib.parse.quote_plus(secret), text)

    def test_build_is_the_same_twice_and_leaves_tests_out(self):
        first = pastebin.build(self.root, self.out)
        self.assertEqual(first, pastebin.build(self.root, self.out))
        self.assertEqual(len(first), len(pastebin.PASTES) + 1)
        self.assertLessEqual(len(first), 20)
        self.assertNotIn('"tests/', first["exchange"])
        self.assertIn('"README.md"', first["exchange"])
        for text in first.values():
            self.assertLess(len(text.encode()), pastebin.LIMIT)

    def test_upload_records_codes_and_the_index_names_them(self):
        site = Site()
        self.assertEqual(self.upload(site), 0)
        self.assertEqual(len(site.pastes), len(pastebin.PASTES) + 1)
        self.assertEqual(site.pastes[-1]["api_paste_name"], "Trunkline examples")
        for name in pastebin.CATALOG:
            code = self.state()[pastebin.paste_of(name)]["code"]
            self.assertIn(f'name = "{name}", line = "{pastebin.CATALOG[name][1]}", code = "{code}"',
                          site.pastes[-1]["api_paste_code"])
        self.assertEqual(self.upload(site), 0)
        self.assertEqual(len(site.pastes), len(pastebin.PASTES) + 1)
        self.no_secrets()

    def test_a_limit_midway_is_resumed(self):
        first = Site(limit=8)
        self.assertEqual(self.upload(first), 1)
        self.assertEqual(len(self.state()), 8)
        self.assertNotIn("index", self.state())
        second = Site()
        self.assertEqual(self.upload(second), 0)
        self.assertEqual(len(second.pastes), len(pastebin.PASTES) - 8 + 1)
        self.no_secrets()

    def test_only_changed_bundles_go_again_and_the_index_is_edited_by_hand(self):
        self.upload(Site())
        code = self.state()["index"]["code"]
        (self.root / "examples/chat/README.md").write_text("changed\n")
        site = Site()
        self.assertEqual(self.upload(site), 2)
        self.assertEqual([p["api_paste_name"] for p in site.pastes], ["Trunkline example: chat"])
        said = "\n".join(self.said)
        self.assertIn(f"https://pastebin.com/edit/{code}", said)
        self.assertIn(str(self.out / "index.lua"), said)
        self.assertEqual(self.state()["index"]["code"], code)
        pastebin.record(self.root, self.out, "index", code, say=self.said.append)
        self.assertEqual(self.upload(site), 0)

    def test_errors_never_show_credentials(self):
        site = Site()
        client = pastebin.Pastebin(site)
        client.sign_in(SECRETS, self.fail, self.fail)
        site.error = "boom"
        self.assertEqual(pastebin.upload(self.root, self.out, client, say=self.said.append), 1)
        self.assertIn("***", "\n".join(self.said))
        self.no_secrets()
        with self.assertRaises(pastebin.Refused) as caught:
            pastebin.Pastebin(site).sign_in(SECRETS, self.fail, self.fail)
        for secret in SECRETS.values():
            self.assertNotIn(secret, str(caught.exception))

    def test_credentials_are_asked_when_not_set(self):
        asked = []

        def answer(prompt):
            asked.append(prompt)
            return "x" * 8

        client = pastebin.Pastebin(Site())
        client.sign_in({}, answer, answer)
        self.assertEqual(len(asked), 3)

    def test_by_hand_docs_and_check(self):
        (self.root / "docs").mkdir()
        (self.root / "docs/A.md").write_text("pastebin run TRUNKLINE_CODE mail\n")
        quiet = self.said.append
        self.assertEqual(pastebin.fill_docs(self.root, quiet), 1)
        self.assertEqual(pastebin.check(self.root, self.out, quiet), 1)
        self.assertIn("docs/A.md: still says TRUNKLINE_CODE", self.said)
        for number, name in enumerate([*pastebin.PASTES, "index"]):
            pastebin.record(self.root, self.out, name, f"c{number}", say=quiet)
        self.assertEqual(pastebin.fill_docs(self.root, quiet), 0)
        code = f"c{len(pastebin.PASTES)}"
        self.assertEqual((self.root / "docs/A.md").read_text(), f"pastebin run {code} mail\n")
        self.said.clear()
        self.assertEqual(pastebin.check(self.root, self.out, quiet), 0, self.said)

    def test_record_refuses_nonsense(self):
        with contextlib.redirect_stdout(io.StringIO()):
            for name, code in (("nothing", "abc"), ("chat", "http://x")):
                with self.assertRaises(SystemExit):
                    pastebin.record(self.root, self.out, name, code)


if __name__ == "__main__":
    unittest.main()
