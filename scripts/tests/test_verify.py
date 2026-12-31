"""Tests of scripts/verify.py, scripts/lint.py and the edit hook: a check which wrongly says "passed" is worse than none."""
import contextlib
import io
import json
import os
import pathlib
import subprocess
import sys
import tempfile
import time
import unittest
from unittest import mock

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.dont_write_bytecode = True
sys.path.insert(0, str(ROOT / "scripts"))

import lint  # noqa: E402
import verify  # noqa: E402

JUNIT = """<testsuite><testcase classname="dev.trunkline.core.sim.RoutingTest" name="longestPrefix()"/>
<testcase classname="dev.trunkline.core.sim.RoutingTest" name="loops()"><failure message="expected 3, got 4">
org.opentest4j.AssertionFailedError: expected 3, got 4
	at org.junit.Assert.fail(Assert.java:1)
	at dev.trunkline.core.sim.RoutingTest.loops(RoutingTest.java:42)
</failure></testcase></testsuite>"""


def say(text, status=0):
    return [sys.executable, "-c", f"import sys; print({text!r}); sys.exit({status})"]


class Verify(unittest.TestCase):
    """verify.main() with pretend targets, in a folder of its own."""

    def setUp(self):
        folder = tempfile.TemporaryDirectory(dir=ROOT / "scripts" / "tests")
        self.addCleanup(folder.cleanup)
        self.folder = pathlib.Path(folder.name)
        for patch in (mock.patch.object(verify, "REPORTS", self.folder), mock.patch.object(verify, "GAMES", ()),
                      mock.patch.dict(verify.TARGETS)):
            patch.start()
            self.addCleanup(patch.stop)

    def main(self, commands, *arguments):
        for name, command in commands.items():
            verify.TARGETS[name] = (command if callable(command) else lambda options, c=command: c, 60, "", [])
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            status = verify.main([*commands, *arguments])
        return status, out.getvalue(), json.loads((self.folder / "summary.json").read_text())

    def test_all_passed(self):
        status, out, _ = self.main({"lint": [say("fine")], "scripts": [say("fine")]})
        self.assertEqual(0, status)
        self.assertIn("ALL PASSED", out)

    def test_a_failure_is_named_and_the_others_still_run(self):
        status, out, summary = self.main({"lint": [say("scripts/x.py:3: undefined name y", 1), say("later")],
                                          "scripts": [say("fine")]})
        self.assertEqual(1, status)
        self.assertIn("scripts/x.py:3: undefined name y", out)
        self.assertEqual(["failed", "passed"], [result["status"] for result in summary])
        self.assertIn("later", (self.folder / "lint.log").read_text())

    def test_a_chain_stops_at_its_first_failure(self):
        self.main({"mcp": [say("install", 1), say("tests")]})
        self.assertNotIn("\ntests\n", (self.folder / "mcp.log").read_text())

    def test_what_cannot_run_is_not_a_pass(self):
        with mock.patch.dict(os.environ, {"TRUNKLINE_ACCEPT_EULA": ""}):
            status, out, _ = self.main({"e2e": verify.e2e})
        self.assertEqual(3, status)
        self.assertIn("NOT RUN: e2e", out)
        self.assertIn("docs/STATUS.md", out)

    def test_one_failure_among_commands_run_together(self):
        status, out, _ = self.main({"scripts": [verify.Together([say("one"), say("FAIL: test_two", 1), say("three")])]})
        self.assertEqual(1, status)
        self.assertIn("FAIL: test_two", out)

    def test_a_killed_command_is_a_failure(self):
        killed = [sys.executable, "-c", "import os; os.kill(os.getpid(), 9)"]
        self.assertEqual(1, self.main({"scripts": [verify.Together([killed, say("fine")])]})[0])

    def test_a_hung_command_is_stopped(self):
        with open(self.folder / "log", "w") as log:
            started = time.time()
            status, late = verify.run([sys.executable, "-c", "import time; time.sleep(60)"], log, 1)
        self.assertTrue(late and status)
        self.assertLess(time.time() - started, 20)

    def test_a_run_without_tests_is_a_failure(self):
        with mock.patch.object(verify, "reports_of", lambda name: []):
            status, out, _ = self.main({"core": [say("BUILD SUCCESSFUL")]})
        self.assertEqual(1, status)
        self.assertIn("no test ran", out)

    def test_a_failed_test_comes_with_its_place_and_command(self):
        report = self.folder / "report.xml"
        report.write_text(JUNIT)
        with mock.patch.object(verify, "reports_of", lambda name: [report]):
            count, failures = verify.test_failures("core", 0)
            self.assertEqual((2, []), verify.test_failures("core", time.time() + 60), "a report of an older run")
        self.assertEqual((2, 1), (count, len(failures)))
        self.assertEqual("dev.trunkline.core.sim.RoutingTest.loops(RoutingTest.java:42)", failures[0]["at"])
        self.assertEqual("scripts/verify.py core --tests '*RoutingTest'", failures[0]["again"])
        self.assertEqual("expected 3, got 4", failures[0]["message"])


    def test_an_older_count_is_not_shown_for_a_build_which_broke(self):
        report = self.folder / "report.xml"
        report.write_text('<testsuite><testcase classname="A" name="b()"/></testsuite>')
        os.utime(report, (1, 1))
        with mock.patch.object(verify, "reports_of", lambda name: [report]):
            _, _, summary = self.main({"core": [say("x.java:3: error: no", 1)]})
        self.assertNotIn("tests", summary[0])

    def test_a_missing_tool_is_not_a_pass_but_the_rest_runs(self):
        status, out, _ = self.main({"lint": [verify.Unchecked("ruff"), say("the rest")]})
        self.assertEqual(3, status)
        self.assertIn("ruff not installed", out)
        self.assertIn("the rest", (self.folder / "lint.log").read_text())

    def test_a_web_pattern_without_a_match_is_a_failure(self):
        """Node calls a file in which nothing matched one passed test."""
        report = self.folder / "junit.xml"
        for name, wanted in (("/x/site.test.js", 1), ("search: finds a page", 0)):
            report.write_text(f'<testsuites><testcase name="{name}" classname="test"/></testsuites>')
            with mock.patch.object(verify, "WEB_REPORT", report):
                self.assertEqual(wanted, self.main({"web": [say("ok")]})[0], name)

    def test_parity_needs_reports_of_these_sources(self):
        report = self.folder / "junit.xml"
        report.write_text(JUNIT)
        with mock.patch.object(verify, "reports_of", lambda name: [report]):
            self.assertEqual(3, self.main({"parity": verify.parity})[0], "a run of a few tests is not enough")
            report.write_text("<testcase />" * 9999)
            self.assertTrue(verify.parity(None))
            os.utime(report, (1, 1))
            self.assertEqual(3, self.main({"parity": verify.parity})[0])

    def test_a_screen_check_which_failed_is_a_failure(self):
        for text, wanted in (("Screen checks: 9 run, 0 failed", 0), ("Screen checks: 9 run, 2 failed", 1), (None, 1)):
            results = self.folder / "results.txt"

            def commands(options):
                check = verify.screens(options)[1]
                return [say("game"), check] if text is None else [
                    [sys.executable, "-c", f"open({str(results)!r}, 'w').write({text!r})"], check]
            with mock.patch.object(verify, "results_of_screens", lambda loader: results):
                self.assertEqual(wanted, self.main({"screens": commands}, "--loader", "fabric")[0], text)

    def test_a_stop_from_outside_leaves_nothing_behind(self):
        note = self.folder / "pid"
        child = f"import os, time; open({str(note)!r}, 'w').write(str(os.getpid())); time.sleep(60)"
        program = (f"import sys, pathlib; sys.path.insert(0, {str(ROOT / 'scripts')!r}); import verify; "
                   f"verify.REPORTS = pathlib.Path({str(self.folder)!r}); "
                   f"verify.TARGETS['lint'] = (lambda o: [[sys.executable, '-c', {child!r}]], 60, '', []); "
                   "verify.main(['lint'])")
        run = subprocess.Popen([sys.executable, "-c", program], stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, text=True)
        while not (note.is_file() and note.read_text()):
            self.assertIsNone(run.poll())
            time.sleep(0.05)
        run.terminate()
        self.assertIn("SIGTERM", run.communicate(timeout=30)[1])
        self.assertEqual(130, run.returncode)
        with self.assertRaises(ProcessLookupError):
            os.kill(int(note.read_text()), 0)


class Worktrees(unittest.TestCase):
    def test_a_worktree_which_holds_another_is_kept(self):
        """The inner one lies in the ignored .work/, so git alone would delete it with its uncommitted work."""
        with tempfile.TemporaryDirectory() as folder:
            top = pathlib.Path(folder).resolve() / "top"
            (top / "scripts").mkdir(parents=True)
            (top / "scripts/worktree.sh").write_bytes((ROOT / "scripts/worktree.sh").read_bytes())
            (top / ".gitignore").write_text(".work/\n")

            def run(*command, at=top):
                return subprocess.run(command, cwd=at, text=True, capture_output=True)
            run("git", "init", "-q")
            run("git", "add", "-A")
            run("git", "-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-qm", "x")
            outer = top / ".work/wt/outer"
            self.assertEqual(0, run("git", "worktree", "add", "-q", str(outer), "-b", "outer").returncode)
            inner = outer / ".work/wt/inner"
            self.assertEqual(0, run("git", "worktree", "add", "-q", str(inner), "-b", "inner").returncode)
            (inner / "work.txt").write_text("not committed")
            refused = run("bash", "scripts/worktree.sh", "remove", "outer")
            self.assertNotEqual(0, refused.returncode)
            self.assertIn(str(inner), refused.stderr)
            self.assertTrue((inner / "work.txt").is_file())
            (inner / "work.txt").unlink()
            run("git", "worktree", "remove", str(inner))
            self.assertEqual(0, run("bash", "scripts/worktree.sh", "remove", "outer").returncode)
            self.assertFalse(outer.exists())


class Choosing(unittest.TestCase):
    def test_changes_choose_what_they_can_break(self):
        for file, wanted, not_wanted in (
                ("core/src/main/java/dev/trunkline/core/engine/NetEngine.java",
                 {"compile", "core", "luabridge", "common", "lua", "fabric", "neoforge"}, {"web", "mcp"}),
                ("wiki/guides/30-websites.md", {"docs", "web", "lua", "scripts"}, {"core", "fabric"}),
                ("examples/exchange/exchange.lua", {"lua", "docs"}, {"fabric", "compile"}),
                ("common/src/client/java/dev/trunkline/client/screen/RouterGui.java", {"compile", "common"}, {"core"}),
                ("fabric/src/main/java/dev/trunkline/fabric/FabricEvents.java", {"compile", "fabric"}, {"neoforge"}),
                ("neoforge/src/main/java/dev/trunkline/neoforge/NeoForgeEvents.java", {"common", "neoforge"}, {"fabric"}),
                ("docs/GAMEPLAY.md", {"common", "docs"}, {"core"}),
                ("gradle.properties", {"compile", "core", "common", "lua", "fabric", "neoforge"}, {"mcp"}),
                ("deploy/mcp/src/index.js", {"mcp", "web"}, {"core"}),
                ("CLAUDE.md", {"lint"}, {"core", "lua"})):
            chosen = set(verify.targets_for([file]))
            self.assertLessEqual(wanted, chosen, file)
            self.assertFalse(not_wanted & chosen, file)

    def test_every_tracked_source_file_is_covered(self):
        """A source file which no target watches would make --changed say there is nothing to check."""
        files = subprocess.run(["git", "ls-files"], cwd=ROOT, text=True, capture_output=True, check=True).stdout.split("\n")
        missed = [file for file in files if file.endswith((".java", ".lua", ".py", ".js", ".sh", ".gradle", ".json", ".css"))
                  and not file.startswith("docs/api/vendor/") and not verify.targets_for([file])]
        self.assertEqual([], missed)


class Guides(unittest.TestCase):
    def test_a_dead_path_in_a_guide_is_found(self):
        text = "See [x](docs/NOWHERE.md) and `scripts/nothing.py`, `core/`, `scripts/gen_*.py`.\n"
        said = [problem for _, problem in lint.agent_file(ROOT / "CLAUDE.md", text)]
        self.assertEqual(["dead link docs/NOWHERE.md", "names scripts/nothing.py, which does not exist"], said)

    def test_a_rule_which_matches_nothing_is_found(self):
        text = '---\npaths:\n  - "nowhere/**"\n---\n# x\n'
        self.assertIn("matches no file", next(lint.agent_file(ROOT / ".claude/rules/x.md", text))[1])

    def test_a_guide_which_grows_is_found(self):
        self.assertIn("at most", next(lint.agent_file(ROOT / "core/CLAUDE.md", "x\n" * 200))[1])

    def test_the_hook_refuses_generated_files_and_lets_others_pass(self):
        def hook(path):
            event = {"hook_event_name": "PreToolUse", "tool_input": {"file_path": str(ROOT / path)}}
            return subprocess.run([sys.executable, str(ROOT / ".claude/hooks/check_edit.py")], input=json.dumps(event),
                                  text=True, capture_output=True)
        refused = hook("docs/api/generated/api.json")
        self.assertEqual(2, refused.returncode)
        self.assertIn("api_reference.py", refused.stderr)
        self.assertEqual(0, hook("docs/api/http.lua").returncode)


if __name__ == "__main__":
    unittest.main()
