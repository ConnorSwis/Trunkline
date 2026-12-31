#!/usr/bin/env python3
"""Checks that files parse, and that the files which guide coding agents stay short and true. Standard library only.

Usage: lint.py [FILE...]     (default: every tracked or new file; .claude/hooks/check_edit.py passes the edited one)
Prints path:line: problem. Lua is checked by the `syntax` suite of testing/lua-tests, Java by the compiler.
"""
import ast
import json
import pathlib
import re
import shutil
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
# Read into every session, so every line of them costs.
MOST_LINES = {"CLAUDE.md": 110}
MOST_NESTED = 45
VENDORED = ("docs/api/vendor/", "gradle/wrapper/")


def python_file(path, text):
    try:
        ast.parse(text)
    except SyntaxError as error:
        yield error.lineno or 1, error.msg


def json_file(path, text):
    # wrangler and VS Code allow whole-line comments in .jsonc.
    if path.suffix == ".jsonc":
        text = re.sub(r"^\s*//.*$", "", text, flags=re.M)
    try:
        json.loads(text)
    except json.JSONDecodeError as error:
        yield error.lineno, error.msg


def by_command(command, pattern):
    def check(path, text):
        if not shutil.which(command[0]):
            return
        done = subprocess.run([*command, str(path)], text=True, capture_output=True)
        if done.returncode:
            found = re.search(pattern, done.stderr)
            # The last line which says more than where: node ends with its own version.
            said = [line for line in done.stderr.splitlines() if re.search(r"rror", line)] or [done.stderr.strip()[-300:]]
            yield int(found.group(1)) if found else 1, said[0]
    return check


def agent_file(path, text):
    """CLAUDE.md files, rules and skills: short enough, and every path they name exists."""
    name = str(path.relative_to(ROOT))
    lines = text.splitlines()
    if path.name == "CLAUDE.md" and len(lines) > (most := MOST_LINES.get(name, MOST_NESTED)):
        yield most, f"{len(lines)} lines, at most {most}: move detail to docs/ and link it"
    if name.startswith(".claude/rules/"):
        if len(lines) > MOST_NESTED:
            yield MOST_NESTED, f"{len(lines)} lines, at most {MOST_NESTED}: move detail to docs/ and link it"
        globs = re.findall(r'^  - "(.+)"$', text.split("\n---\n")[0], flags=re.M)
        if not globs:
            yield 1, "needs front matter with paths"
        for glob in globs:
            if not any(ROOT.glob(re.sub(r"\*\*$", "**/*", glob))):
                yield 1, f"path {glob} matches no file, so the rule is never read"
    if path.name == "SKILL.md" and not re.match(r"---\nname: [a-z0-9-]+\ndescription: \S.*\n(?:[\w-]+: .*\n)*---\n", text):
        yield 1, "needs front matter with name and description"
    for number, line in enumerate(lines, 1):
        for target in re.findall(r"\]\(([^)#\s]+)(?:#[^)]*)?\)", line):
            if "://" not in target and not (path.parent / target).exists():
                yield number, f"dead link {target}"
        for quoted in re.findall(r"`([^`\s]+/[^`\s]*)`", line):
            # Only plain paths which start at a folder of the repository; patterns and placeholders are no paths.
            if re.search(r"[<>*{}$:|]", quoted) or not (ROOT / quoted.split("/")[0]).is_dir() or quoted.startswith("/"):
                continue
            if quoted.split("/")[0] not in ("reports", "build", "dist", ".work") and "/build/" not in quoted \
                    and not (ROOT / quoted).exists():
                yield number, f"names {quoted}, which does not exist"


CHECKS = {".py": python_file, ".json": json_file, ".jsonc": json_file,
          ".sh": by_command(["bash", "-n"], r"line (\d+)"), ".js": by_command(["node", "--check"], r":(\d+)\n"),
          ".mjs": by_command(["node", "--check"], r":(\d+)\n")}


def problems(path):
    name = str(path.relative_to(ROOT))
    if not path.is_file() or name.startswith(VENDORED) or "node_modules" in path.parts:
        return
    checks = [CHECKS[path.suffix]] if path.suffix in CHECKS else []
    if path.name in ("CLAUDE.md", "SKILL.md") or name.startswith(".claude/rules/") or name in ("docs/AGENT_MAP.md", "docs/STATUS.md", "docs/DECISIONS.md",
                                                         "docs/VERIFYING.md"):
        checks.append(agent_file)
    for check in checks:
        yield from check(path, path.read_text(encoding="utf-8"))


def main():
    if sys.argv[1:]:
        files = [pathlib.Path(name).resolve() for name in sys.argv[1:]]
        files = [path for path in files if path.is_relative_to(ROOT)]
    else:
        listed = subprocess.run(["git", "ls-files", "--cached", "--others", "--exclude-standard"], cwd=ROOT, text=True,
                                capture_output=True, check=True).stdout
        files = [ROOT / name for name in listed.splitlines()]
    count = 0
    for path in files:
        for line, problem in problems(path):
            print(f"{path.relative_to(ROOT)}:{line}: {problem}")
            count += 1
    return 1 if count else 0


if __name__ == "__main__":
    sys.exit(main())
