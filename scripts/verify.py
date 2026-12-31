#!/usr/bin/env python3
"""One command which checks the project, or the part of it you name, and says what failed and where.

  scripts/verify.py                    the quick set: everything which needs no game and no real-time Lua tests
  scripts/verify.py --changed          what the changes since the main branch (and uncommitted ones) can break
  scripts/verify.py --full             everything a machine can check, both loaders, no window opened
  scripts/verify.py core lua           only these targets (--list explains them all)
  scripts/verify.py lua --tests '*PureLuaTest'          one test class (core, luabridge, common, lua)
  scripts/verify.py fabric --tests screengametests      GameTests whose names contain this (comma list)

Prints one line per target and, for each failure, the test, the message, the place in our code and the command which
runs it again. Whole logs and summary.json are in reports/verify/. Exit status: 0 all passed, 1 something failed,
2 wrong use, 3 something could not run (a tool is missing, or the Minecraft EULA is not accepted): not a pass.
Python standard library only; scripts/doctor.py explains missing tools.
"""
import argparse
import contextlib
import fnmatch
import json
import os
import pathlib
import re
import shutil
import signal
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ElementTree
from concurrent.futures import ThreadPoolExecutor

try:
    import fcntl
except ImportError:  # Windows: no lock between checkouts there
    fcntl = None

ROOT = pathlib.Path(__file__).resolve().parents[1]
REPORTS = ROOT / "reports" / "verify"
WEB_REPORT = ROOT / "reports" / "web" / "junit.xml"
FOLDER = {"core": "core", "luabridge": "luabridge", "lua": "testing/lua-tests", "common": "common"}
PROJECT = {"core": ":core", "luabridge": ":luabridge", "lua": ":lua-tests", "common": ":common"}
LOADERS = ("fabric", "neoforge")
SHOWN = 12  # failures printed per target; the rest are in summary.json


class CannotRun(Exception):
    """The target needs something this machine or this run does not have."""


class Unchecked(str):
    """In place of a command: the tool it needs is missing. The rest of the target runs, but it is no pass."""


class Together(list):
    """Commands of a target which do not depend on each other: they run at the same time."""


def gradle(*tasks):
    return [str(ROOT / "gradlew"), "--console=plain", *tasks]


def python(script, *arguments):
    return [sys.executable, str(ROOT / script), *arguments]


def need(tool, why):
    if not shutil.which(tool):
        raise CannotRun(f"{tool} is not installed ({why}); see scripts/doctor.py")


def eula():
    if os.environ.get("TRUNKLINE_ACCEPT_EULA") != "true":
        raise CannotRun("starts a Minecraft server: set TRUNKLINE_ACCEPT_EULA=true, only if the project's owner accepts "
                        "https://aka.ms/MinecraftEULA (docs/STATUS.md says whether)")


# ---------------------------------------------------------------------------- targets: each returns its commands

def lint(options):
    shell = sorted(str(path.relative_to(ROOT)) for path in (ROOT / "scripts").glob("*.sh"))
    return [python("scripts/lint.py"), *(command if shutil.which(command[0]) else Unchecked(command[0]) for command in (
        ["ruff", "check", "--quiet", "--output-format", "concise", "."], ["shellcheck", *shell], ["node", "--version"]))]


def compile_all(options):
    sources = ("", "client", "example", "gametest", "servertest", "clientshots")
    return [gradle("--continue", *(f"{project}:testClasses" for project in PROJECT.values()),
                   *(f":{loader}:{name}{'Classes' if name else 'classes'}" for loader in options.loaders for name in sources))]


def module(name):
    def commands(options):
        if options.tests:
            return [gradle(f"{PROJECT[name]}:test", *(a for t in options.tests for a in ("--tests", t)))]
        return [gradle("--continue", f"{PROJECT[name]}:check")]
    return commands


def scripts(options):
    return [Together([sys.executable, "-m", "unittest", "discover", "-s", "scripts/tests", "-p", path.name]
                     for path in sorted((ROOT / "scripts/tests").glob("test_*.py")))]


def docs(options):
    need("magick", "ImageMagick resizes the website's pictures")
    return [python("scripts/api_reference.py", "--check"), python("scripts/wiki.py", "--check"),
            python("scripts/site.py", "--check"), python("testing/lua-tests/check_requires.py")]


def npm_ready(folder):
    """npm ci, only when the lock file is newer than what is installed."""
    need("npm", "Node 22 or newer")
    installed, lock = folder / "node_modules" / ".package-lock.json", folder / "package-lock.json"
    if installed.is_file() and installed.stat().st_mtime >= lock.stat().st_mtime:
        return []
    return [["npm", "--prefix", str(folder), "ci", "--ignore-scripts", "--no-audit", "--no-fund"]]


def mcp(options):
    folder = ROOT / "deploy" / "mcp"
    return [*npm_ready(folder), ["npm", "--prefix", str(folder), "test"]]


def web(options):
    need("magick", "ImageMagick resizes the website's pictures")
    only = ["--test-name-pattern", "|".join(options.tests)] if options.tests else []
    WEB_REPORT.unlink(missing_ok=True)
    WEB_REPORT.parent.mkdir(parents=True, exist_ok=True)
    return [*npm_ready(ROOT / "testing" / "web"), *npm_ready(ROOT / "deploy" / "mcp"),
            python("scripts/services.py", "run", "--", "node", "--test", "--test-reporter=spec",
                   "--test-reporter-destination=stdout", "--test-reporter=junit",
                   f"--test-reporter-destination={WEB_REPORT}",
                   *only, "testing/web/site.test.js", "testing/web/wiki.test.js", "testing/web/mcp.test.js")]


def loader_target(loader):
    def commands(options):
        # A world left by an older run holds its blocks and computers, and makes tests fail which are right.
        for world in (f"{loader}/run/gametest/world", f"{loader}/run/gametest/gametestworld",
                      f"{loader}/build/run/gametest/world"):
            shutil.rmtree(ROOT / world, ignore_errors=True)
        if options.tests:
            (ROOT / loader / "build/test-results/gametest/junit.xml").unlink(missing_ok=True)
            return [gradle(f":{loader}:runGametest", f"-PgameTests={','.join(options.tests)}")]
        return [[str(ROOT / "scripts/test.sh"), "--loader", loader, "--no-shared", "--console=plain"]]
    return commands


def parity(options):
    for loader in LOADERS:
        reports = reports_of(loader)
        inputs = [path.stat().st_mtime for path in map(ROOT.joinpath, git("ls-files", "-co", "--exclude-standard").split("\n"))
                  if path.is_file() and matches(str(path.relative_to(ROOT)), TARGETS[loader][3])]
        written = sum(len(re.findall(r"^\s*@GameTest\b", path.read_text(encoding="utf-8"), re.M))
                      for module in ("common", loader) for path in (ROOT / module / "src/gametest/java").rglob("*.java"))
        if (not reports or reports[0].stat().st_mtime < max(inputs)
                or len(re.findall(r"<testcase\b", reports[0].read_text(encoding="utf-8"))) < written):
            raise CannotRun(f"compares the GameTests of both loaders, and those of {loader} have not all run on these sources")
    return [gradle("compareJars"), python("scripts/test_reports.py")]


def e2e(options):
    return [command for loader in options.loaders for command in
            (gradle(f":{loader}:build", f":{loader}:serverTestJar", "-x", "test"),
             *(python("scripts/server-test/run.py", "--loader", loader, "--only", part)
               for part in options.tests or ("slice", "scenario", "devices", "journeys")))]


def results_of_screens(loader):
    return ROOT / "reports" / ("client" if loader == "fabric" else "neoforge/client") / "ui2" / "results.txt"


def screens(options):
    # The client ends without an error whatever the checks found; they are in this file.
    for loader in options.loaders:
        results_of_screens(loader).unlink(missing_ok=True)
    commands = []
    for loader in options.loaders:
        found = results_of_screens(loader)
        commands += [gradle(f":{loader}:runClientShots", "-PuiShots"),
                     [sys.executable, "-c", "import sys; text = open(sys.argv[1]).read(); print(text); "
                      "sys.exit(' run, 0 failed' not in text or ': 0 run' in text)", str(found)]]
    return commands


# name: (commands, seconds allowed, what it proves, files which can break it: "*" also matches "/")
TARGETS = {
    "lint": (lint, 120, "Python, shell, JavaScript and JSON files parse; no undefined names; agent files are sound",
             ["scripts/*", "testing/*", "deploy/*", "site/*", "*.json", "ruff.toml", "*CLAUDE.md", ".claude/*", ".github/*"]),
    "scripts": (scripts, 600, "the generators, wiki, website, Pastebin and verify tools (unit tests)",
                ["scripts/*", "wiki/*", "site/*", "docs/api/*", "examples/*", "gradle.properties"]),
    "docs": (docs, 600, "API reference is current, wiki and website have no dead link, every Lua require resolves",
             ["docs/*", "wiki/*", "site/*", "scripts/*", "examples/*", "common/src/main/*", "luabridge/src/main/*",
              "gradle.properties", "CHANGELOG.md"]),
    "mcp": (mcp, 300, "the documentation server's tools and protocol, without a network", ["deploy/mcp/*"]),
    "compile": (compile_all, 1800, "every Java source set of both loaders compiles",
                ["*.java", "*.gradle", "gradle.properties", "gradle/*"]),
    "core": (module("core"), 1200, "the network engine: routing, streams, DNS, phones (no Minecraft)",
             ["core/*", "build.gradle", "gradle/*", "gradle.properties"]),
    "luabridge": (module("luabridge"), 600, "the `trunkline` Lua global", ["core/*", "luabridge/*", "build.gradle", "gradle/*", "gradle.properties"]),
    "common": (module("common"), 1200, "mod unit tests, assets, recipes, architecture rules, public API shape",
               ["core/*", "luabridge/*", "common/*", "docs/CONFIGURATION.md", "docs/GAMEPLAY.md", "docs/api/*",
                "examples/*", "testing/lua-tests/src/test/resources/*", "fabric/*", "neoforge/*", "build.gradle",
                "gradle/*", "gradle.properties"]),
    "web": (web, 900, "website, wiki and documentation server as deployed, in a real browser, with screenshots",
            ["site/*", "wiki/*", "deploy/*", "docs/*", "testing/web/*", "scripts/site.py", "scripts/wiki.py",
             "scripts/mcp_data.py", "scripts/services.py", "gradle.properties"]),
    "lua": (module("lua"), 4500, "Lua libraries, programs and tutorials on real CC computers (real time: slow)",
            ["core/*", "luabridge/*", "common/src/main/resources/data/computercraft/*", "examples/*", "docs/*",
             "wiki/guides/*", "testing/lua-tests/*", "scripts/pastebin*", "build.gradle", "gradle/*", "gradle.properties"]),
    "fabric": (loader_target("fabric"), 2400, "jar checks and GameTests in a real Fabric server",
               ["core/src/main/*", "luabridge/src/main/*", "common/src/main/*", "common/src/gametest/*",
                "common/src/example/*", "fabric/*", "gradle.properties", "gradle/*"]),
    "neoforge": (loader_target("neoforge"), 2400, "the same on NeoForge (needs the EULA)",
                 ["core/src/main/*", "luabridge/src/main/*", "common/src/main/*", "common/src/gametest/*",
                  "common/src/example/*", "neoforge/*", "gradle.properties", "gradle/*"]),
    "parity": (parity, 900, "both jars and both GameTest runs hold the same (after fabric and neoforge)", []),
    "e2e": (e2e, 5400, "player stories on a production server from the built jar, with a restart (needs the EULA)", []),
    "screens": (screens, 1800, "every device screen in a real game client. Opens a game window: only when asked", []),
}
QUICK = ("lint", "scripts", "docs", "mcp", "compile", "core", "luabridge", "common")
FULL = tuple(name for name in TARGETS if name != "screens")
# Targets which use the same folders or the same Gradle build run one after the other; these groups run side by side.
LANES = {"lint": "lint", "scripts": "scripts", "docs": "web", "mcp": "web", "web": "web"}  # every other one: "gradle"
GAMES = ("fabric", "neoforge", "e2e", "screens")
# These stop at the first failing command, because the next stands on it; the others run every check they have.
CHAINED = tuple(name for name in TARGETS if name not in ("lint", "docs", "parity"))


# ---------------------------------------------------------------------------- running

@contextlib.contextmanager
def one_game_at_a_time(name):
    """GameTest and test servers of all worktrees share the voice chat port and the machine's memory."""
    if fcntl is None or name not in GAMES:
        yield
        return
    common = subprocess.run(["git", "rev-parse", "--path-format=absolute", "--git-common-dir"], cwd=ROOT, text=True,
                            capture_output=True).stdout.strip()
    folder = pathlib.Path(common or ROOT / "reports")
    with open(folder / "trunkline-game.lock", "w") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:
            print(f"  {name}: waiting for the game server of another worktree", flush=True)
            fcntl.flock(lock, fcntl.LOCK_EX)
        yield


RUNNING = set()
STARTING = threading.Lock()
stopping = False


def run(command, log, seconds):
    """Runs one command into the log: (exit status, whether it ran out of time). What it started ends with it."""
    if isinstance(command, Together):
        parts = [pathlib.Path(f"{log.name}.{at}") for at in range(len(command))]

        def one(single, part):
            with open(part, "w", encoding="utf-8") as own:
                return run(single, own, seconds)
        with ThreadPoolExecutor(len(command)) as pool:
            ends = list(pool.map(one, command, parts))
        for part in parts:
            log.write(part.read_text(encoding="utf-8", errors="replace"))
            part.unlink()
        log.flush()
        return next((status for status, _ in ends if status), 0), any(late for _, late in ends)
    log.write(f"\n$ {' '.join(command)}\n")
    log.flush()
    with STARTING:  # so that a stop sees every process, and none starts after it
        if stopping:
            return 1, False
        process = subprocess.Popen(command, cwd=ROOT, stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT,
                                   start_new_session=True)
        RUNNING.add(process)
    try:
        return process.wait(timeout=seconds), False
    except subprocess.TimeoutExpired:
        stop(process)
        return process.returncode or 1, True
    finally:
        RUNNING.discard(process)


def stop(process):
    for kind, patience in ((signal.SIGTERM, 30), (signal.SIGKILL, None)):
        with contextlib.suppress(ProcessLookupError):
            os.killpg(process.pid, kind)
        with contextlib.suppress(subprocess.TimeoutExpired):
            process.wait(timeout=patience)
            return


def stop_all():
    """Ends everything this run started: nothing may stay behind."""
    global stopping
    with STARTING:
        stopping = True
        left = list(RUNNING)
    with ThreadPoolExecutor(max(1, len(left))) as pool:
        list(pool.map(stop, left))


def stopped(number, frame):
    raise KeyboardInterrupt(signal.Signals(number).name)


def java_home():
    if "JAVA_HOME" not in os.environ and pathlib.Path("/usr/libexec/java_home").exists():
        found = subprocess.run(["/usr/libexec/java_home", "-v", "21"], text=True, capture_output=True)
        if found.returncode == 0:
            os.environ["JAVA_HOME"] = found.stdout.strip()


# ---------------------------------------------------------------------------- what failed, for the reader

def reports_of(name):
    if name in FOLDER:
        return sorted((ROOT / FOLDER[name] / "build" / "test-results" / "test").glob("*.xml"))
    if name == "web":
        return [WEB_REPORT] if WEB_REPORT.is_file() else []
    if name in LOADERS:
        return [p for p in [ROOT / name / "build" / "test-results" / "gametest" / "junit.xml"] if p.is_file()]
    return []


def test_failures(name, since):
    """(tests counted, failures) of the target's JUnit reports. Only failures written by this run count."""
    count, failures = 0, []
    for path in reports_of(name):
        try:
            cases = list(ElementTree.parse(path).getroot().iter("testcase"))
        except ElementTree.ParseError:
            failures.append({"test": str(path.relative_to(ROOT)), "message": "the report is cut off: the run crashed"})
            continue
        # Node counts a file in which no test matched as one passed test, named after the file.
        cases = [case for case in cases if not case.get("name", "").endswith(".test.js")
                 or case.find("failure") is not None]
        count += len(cases)
        if path.stat().st_mtime < since:
            continue
        for case in cases:
            fault = case.find("failure") if case.find("failure") is not None else case.find("error")
            if fault is None:
                continue
            text = fault.text or ""
            message = (fault.get("message") or text).strip()
            if name == "web" and (cause := re.search(r"cause: (.*?)\n\s+at ", text, re.S)):
                message = cause.group(1)
            ours = re.search(r"at (?:\S+//)?(dev\.trunkline\.[\w.$]+\(\w+\.java:\d+\))", text)
            owner = case.get("classname") or ""
            method = re.split(r"[.:]", case.get("name", ""))[-1].lower()
            again = f"'*{owner.rsplit('.', 1)[-1]}'" if name in FOLDER else method
            if name == "web":
                again, owner = f"'{re.escape(case.get('name', '')).replace(chr(92) + ' ', ' ')}'", ""
            failures.append({"test": f"{owner} {case.get('name')}".strip(), "message": message[:1200],
                             "at": ours.group(1) if ours else "", "again": f"scripts/verify.py {name} --tests {again}"})
    return count, failures


# Lines worth reading in a log without a test report.
TELLING = re.compile("|".join((
    r"^\S+\.java:\d+: error:", r"^\S+\.(?:py|js|sh|json|md|toml|yml):\d+", r"^In \S+ line \d+:", r"^(?:FAIL|ERROR): ",
    r"\] FAIL: ", r"^\s*(?:not ok|✖) (?!failing tests)", r"^\* What went wrong", r"^(?!\s*at )\S*(?:Error|Exception): (?!server\.properties$)",
    r"^Caused by: (?!\S*InvocationTargetException$)",
    r"^missing\b", r"^\S+: FAILED$", r"^\d+ problems?:")))


def log_failures(path):
    """The telling lines of a log, each with what follows it; without any, its last lines."""
    # Of a stack trace only the frames in our code help.
    lines = [line for line in path.read_text(encoding="utf-8", errors="replace").splitlines()
             if not re.match(r"\s+(?:at (?!.*dev\.trunkline)|\.\.\. \d+ more)|(?:\* Try:|> Run with )", line)]
    found, end = [], -1
    for at, line in enumerate(lines):
        if at > end and TELLING.search(line):
            # A counted list is worth more lines than what follows an error.
            end = min(at + (20 if "problem" in line else 7), len(lines) - 1)
            end = next((n - 1 for n in range(at + 1, end + 1) if lines[n].startswith("$ ")), end)
            found.append((at, end))
    if not found:
        found = [(max(0, len(lines) - 25), len(lines) - 1)]
    return [{"test": f"{path.relative_to(ROOT)}", "message": "\n".join(lines[at:last + 1])[:1200]}
            for at, last in found]


def verify(name, options):
    commands_of, seconds, _, _ = TARGETS[name]
    log_path = REPORTS / f"{name}.log"
    result = {"target": name, "status": "passed", "seconds": 0, "log": str(log_path.relative_to(ROOT)), "failures": []}
    if name in ("neoforge", "e2e"):  # before the lock: this must not wait for another worktree's server
        try:
            eula()
        except CannotRun as reason:
            return {**result, "status": "not run", "reason": str(reason)}
    unchecked = []
    with one_game_at_a_time(name), open(log_path, "w", encoding="utf-8") as log:
        started = time.time()
        try:
            for command in commands_of(options):
                if isinstance(command, Unchecked):
                    unchecked.append(command)
                    continue
                status, late = run(command, log, max(60, seconds - (time.time() - started)))
                if late:
                    result["failures"].append({"test": name, "message":
                                               f"stopped after {seconds} s: hung, or far slower than usual. The log ends "
                                               "where it stopped"})
                if status:
                    result["status"] = "failed"
                    if late or name in CHAINED:
                        break
        except CannotRun as reason:
            result.update(status="not run", reason=str(reason))
        # Inside the lock: the reports must be those of this run. File times can be a moment behind the clock.
        if result["status"] != "not run":
            count, failures = test_failures(name, started - 2)
            if count:
                result["tests"] = count
            elif name in (*FOLDER, *LOADERS, "web") and result["status"] == "passed":
                result["status"] = "failed"
                failures = [{"test": name, "message": "no test ran: a run which found nothing proves nothing"}]
            if result["status"] == "failed":
                if not failures:  # it never came to the tests: the counted reports are those of an older run
                    result.pop("tests", None)
                result["failures"] += failures or ([] if result["failures"] else log_failures(log_path))
    result["seconds"] = round(time.time() - started, 1)
    if unchecked and result["status"] == "passed":
        result.update(status="not run", reason=f"partly: {', '.join(unchecked)} not installed; see scripts/doctor.py")
    return result


PRINTING = threading.Lock()


def show(result):
    tests = f", {result['tests']} tests" if "tests" in result else ""
    print(f"{result['status'].upper():8} {result['target']:10} {result['seconds']:.0f} s{tests}"
          + (f"  {result['reason']}" if "reason" in result else ""), flush=True)
    for failure in result["failures"][:SHOWN]:
        print(f"  - {failure['test']}")
        for line in failure["message"].strip().splitlines()[:21 if "problem" in failure["message"][:15] else 8]:
            print(f"      {line[:300]}")
        for key in ("at", "again"):
            if failure.get(key):
                print(f"      {key}: {failure[key]}")
    if len(result["failures"]) > SHOWN:
        print(f"  ... and {len(result['failures']) - SHOWN} more in reports/verify/summary.json")
    if result["failures"]:
        print(f"  log: {result['log']}", flush=True)


# ---------------------------------------------------------------------------- choosing

def git(*arguments):
    """What the command prints, or nothing when it fails."""
    done = subprocess.run(["git", *arguments], cwd=ROOT, text=True, capture_output=True)
    return done.stdout if done.returncode == 0 else ""


def matches(file, patterns):
    return any(fnmatch.fnmatchcase(file, pattern) for pattern in patterns)


def changed_files(base):
    base = base or next(name for name in ("origin/main", "public-main", "main", "HEAD") if git("rev-parse", "--verify", "-q", name))
    fork = git("merge-base", base, "HEAD").strip()
    if not fork:
        raise SystemExit(f"no common history with {base}: name the branch you started from with --changed REF")
    named = git("diff", "--name-only", fork) + git("ls-files", "--others", "--exclude-standard")
    return sorted(set(named.split("\n")) - {""})


def targets_for(files, loaders=LOADERS):
    """The targets whose inputs hold one of the files."""
    return [name for name, (_, _, _, patterns) in TARGETS.items()
            if (name not in LOADERS or name in loaders)
            and any(matches(file, patterns) for file in files)]


def main(arguments=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("targets", nargs="*", metavar="target")
    parser.add_argument("--full", action="store_true", help="every target except screens")
    parser.add_argument("--changed", nargs="?", const="", metavar="REF", help="targets the changes since REF can break")
    parser.add_argument("--dry-run", action="store_true", help="name the targets and stop")
    parser.add_argument("--loader", choices=LOADERS, help="leave the other loader out")
    parser.add_argument("--tests", action="append", default=[], metavar="NAME", help="only these tests of one target")
    parser.add_argument("--list", action="store_true", help="explain the targets")
    options = parser.parse_args(arguments)
    options.loaders = [options.loader] if options.loader else list(LOADERS)
    options.tests = [t for value in options.tests for t in value.split(",") if t]
    if options.list:
        for name, (_, _, proves, _) in TARGETS.items():
            print(f"{name:10} {'quick' if name in QUICK else 'full' if name in FULL else 'asked':6} {proves}")
        return 0
    unknown = [name for name in options.targets if name not in TARGETS]
    if unknown:
        parser.error(f"unknown target {', '.join(unknown)}; one of {', '.join(TARGETS)}")
    if options.changed is not None:
        files = changed_files(options.changed)
        chosen = targets_for(files, options.loaders)
        print(f"{len(files)} changed files: {' '.join(chosen) or 'nothing to check'}")
    elif options.targets:
        chosen = options.targets
    else:
        left_out = {name for name in LOADERS if name not in options.loaders}
        chosen = [name for name in (FULL if options.full else QUICK)
                  if name not in left_out and not (left_out and name == "parity")]
    if options.tests and (len(chosen) != 1 or chosen[0] not in (*FOLDER, *LOADERS, "web", "e2e")):
        parser.error("--tests goes with exactly one of core, luabridge, common, lua, fabric, neoforge, web, e2e")
    if options.dry_run:
        print("\n".join(chosen))
        return 0
    if not chosen:
        print("NOTHING WAS CHECKED: no target covers these files")
        return 0
    java_home()
    REPORTS.mkdir(parents=True, exist_ok=True)
    chosen = list(dict.fromkeys(chosen))
    done = {}

    def lane(names):
        for name in names:
            result = verify(name, options)
            with PRINTING:
                done[name] = result
                show(result)
                (REPORTS / "summary.json").write_text(json.dumps([done[n] for n in chosen if n in done], indent=1) + "\n")

    lanes = {}
    for name in chosen:
        lanes.setdefault(LANES.get(name, "gradle"), []).append(name)
    pool = ThreadPoolExecutor(len(lanes))
    before = {}
    if threading.current_thread() is threading.main_thread():
        before = {number: signal.signal(number, stopped) for number in (signal.SIGTERM, signal.SIGHUP)}
    try:
        for future in [pool.submit(lane, names) for names in lanes.values()]:
            future.result()
    except BaseException as reason:  # Ctrl-C, or a fault of this script: nothing it started may stay behind
        print(f"stopped: {type(reason).__name__} {reason}", file=sys.stderr, flush=True)
        stop_all()
        os._exit(130)
    finally:
        for number, handler in before.items():
            signal.signal(number, handler)
    results = [done[name] for name in chosen]
    failed = [r["target"] for r in results if r["status"] == "failed"]
    missing = [r["target"] for r in results if r["status"] == "not run"]
    print(("FAILED: " + ", ".join(failed) if failed else "NOT RUN: " + ", ".join(missing) if missing else "ALL PASSED")
          + "  (reports/verify/summary.json)")
    return 1 if failed else 3 if missing else 0


if __name__ == "__main__":
    sys.exit(main())
