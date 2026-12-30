import contextlib
import io
import shutil
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "scripts"))
import api_reference as api  # noqa: E402

GOOD = """---@meta trunkline.demo
--- On: computer
---
--- A demonstration.

--- The module.
---@class trunkline.demo
local demo = {}

--- Greets.
--- Fails: timeout
---@param name string
---@param times? integer  Default 1.
---@return trunkline.demo.Hello? hello
---@return string? code
function demo.greet(name, times) end

--- A greeting.
--- Example: {
---   text = "hi" }
---@class trunkline.demo.Hello
---@field text string
"""
ERRORS = """---@meta _
--- Kind: errors
---
--- Codes.

---@alias trunkline.ErrorCode
---| "timeout"  # A wait ran out.
"""


class Project(unittest.TestCase):
    """A small project with one module, complete and passing; each test breaks one thing."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.put("docs/api/demo.lua", GOOD)
        self.put("docs/api/errors.lua", ERRORS)
        self.put("docs/api/pending.txt", "pending module confirm\n")
        self.put(api.ROM_MODULES + "/demo.lua", "return {}\n")

    def put(self, path, text):
        file = self.root / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(text, encoding="utf-8")

    def faults(self, old=None, new=None):
        if old:
            self.assertIn(old, GOOD)
            self.put("docs/api/demo.lua", GOOD.replace(old, new))
        return "\n".join(api.Reference(self.root).faults)

    def run_main(self, *extra):
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            code = api.main(["--root", str(self.root), *extra])
        return code, out.getvalue()

    def test_parses(self):
        reference = api.Reference(self.root)
        self.assertEqual([], list(reference.faults))
        demo = next(e for e in reference.entries if e["name"] == "demo")
        greet = demo["classes"][0]["functions"][0]
        self.assertEqual(["name", "times"], greet["args"])
        self.assertEqual(["timeout"], greet["fails"])
        self.assertEqual('{ text = "hi" }', demo["classes"][1]["example"])

    def test_types(self):
        self.assertEqual(("fun(a: string): boolean", "Yes."), api.split_type("fun(a: string): boolean Yes."))
        self.assertEqual(("true|trunkline.a.B|nil", "x"), api.split_type("true|trunkline.a.B|nil x"))
        self.assertEqual(["fun", "trunkline.a.B", "boolean"],
                         api.type_names('fun(conn: trunkline.a.B): boolean|"not a type"'))

    def test_summary_is_the_first_whole_sentence(self):
        for text, summary, rest in (
                ("Ports are `down`,\n`east`. Reading is free.\nMore.", "Ports are `down`, `east`.",
                 "Reading is free.\nMore."),
                ("Uses `a. b` (e.g. x. y). Next.", "Uses `a. b` (e.g. x. y).", "Next."),
                ("Reads e.g. a file\nat 10.0.0.1 port 7.", "Reads e.g. a file at 10.0.0.1 port 7.", ""),
                ("No stop here\n\nSecond.", "No stop here", "Second."),
                ("A list follows\n- one. Two.", "A list follows", "- one. Two."),
                ("", "", "")):
            with self.subTest(text):
                self.assertEqual((summary, rest), api.first_sentence(text))
        self.put("docs/api/demo.lua", GOOD.replace("--- A demonstration.",
                                                   "--- A demonstration of\n--- `demo`. The rest."))
        demo = next(e for e in api.Reference(self.root).entries if e["name"] == "demo")
        self.assertEqual(("A demonstration of `demo`.", "The rest."), (demo["summary"], demo["description"]))

    def test_long_example_lines_are_counted_but_pass(self):
        lines = "--- ```lua\n--- print(\"" + "x" * 60 + "\")\n--- ```\n"
        self.put("docs/api/demo.lua", GOOD.replace("--- Greets.\n", "--- Greets.\n" + lines))
        self.assertEqual(0, self.run_main()[0])
        code, out = self.run_main("--check")
        self.assertEqual(0, code, out)
        self.assertIn("warning: 1 example lines are over 60", out)

    def test_faults(self):
        for old, new, expected in (
                ("---@param name string\n", "", "differ from the signature"),
                ("integer  Default 1.", "integer", "say what happens without times"),
                ("Hello? hello", "Nothing? hello", "unknown type"),
                ("Fails: timeout", "Fails: wrong", "not in trunkline.ErrorCode"),
                ("--- Greets.\n", "", "no description"),
                ("--- Example: {\n---   text = \"hi\" }\n", "", "needs 'Example:"),
                ("---@return string? code", "---@returns string? code", "unknown annotation")):
            with self.subTest(expected):
                self.assertIn(expected, self.faults(old, new))

    def test_long_example(self):
        lines = "--- ```lua\n" + "--- print(1)\n" * 16 + "--- ```\n"
        self.assertIn("at most 15", self.faults("--- Greets.\n", "--- Greets.\n" + lines))

    def test_every_module_and_event_is_covered(self):
        self.put(api.ROM_MODULES + "/other.lua", 'os.queueEvent("trunkline_new")\n')
        faults = self.faults()
        self.assertIn("module trunkline.other is not documented", faults)
        self.assertIn("event trunkline_new is queued", faults)
        self.put("docs/api/pending.txt", "todo module other\ninternal event trunkline_new\ntodo module demo\n")
        self.assertIn("module demo is documented; delete its line", self.faults())

    def test_a_required_example_module_needs_a_definition(self):
        self.put("examples/farm/farm/crops.lua", "return {}\n")
        self.put("examples/farm/farmd.lua", 'local crops = require("farm.crops")\n')
        self.assertIn("module farm.crops of examples/ has no definition", self.faults())
        self.put("docs/api/examples/farm/farm.crops.lua",
                 "---@meta farm.crops\n--- Crops.\n\n--- The module.\n---@class farm.crops\nlocal crops = {}\n")
        self.assertEqual("", self.faults())

    def test_the_download_holds_every_definition_and_the_editor_settings(self):
        reference = api.Reference(REPO)
        names = set(zipfile.ZipFile(io.BytesIO(reference.types_zip())).namelist())
        wanted = [f"library/trunkline/{p.name}" for p in (REPO / api.API).glob("*.lua")]
        wanted += [f"library/examples/{p.parent.name}/{p.name}" for p in (REPO / api.API / "examples").glob("*/*.lua")]
        wanted += [".luarc.json", ".vscode/extensions.json", "README.txt", "hello.lua", "library/cc-extra.lua",
                   "library/trunkline-cc.lua", "library/cc-tweaked/LICENSE", "library/cc-tweaked/library/fs.lua"]
        self.assertEqual([], [w for w in wanted if api.ZIP_ROOT + w not in names])

    def test_stale_and_release(self):
        self.assertEqual(1, self.run_main("--check")[0])
        self.assertEqual(0, self.run_main()[0])
        self.assertEqual(0, self.run_main("--check")[0])
        code, out = self.run_main("--check", "--release")
        self.assertEqual(1, code)
        self.assertIn("pending module confirm", out)
        self.put("docs/api/demo.lua", GOOD.replace("A demonstration.", "Changed."))
        code, out = self.run_main("--check")
        self.assertEqual(1, code)
        self.assertIn("stale", out)

    def test_zip_is_repeatable(self):
        first, second = (api.Reference(self.root).types_zip() for _ in range(2))
        self.assertEqual(first, second)
        names = zipfile.ZipFile(io.BytesIO(first)).namelist()
        self.assertIn("trunkline-lua-types/library/trunkline/demo.lua", names)


class Repository(unittest.TestCase):
    def test_reference_is_sound_and_generated_files_are_fresh(self):
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            code = api.main(["--check"])
        self.assertEqual(0, code, out.getvalue())


if __name__ == "__main__":
    unittest.main()
