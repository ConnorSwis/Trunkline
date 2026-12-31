#!/usr/bin/env python3
"""Edit hook of .claude/settings.json. Before an edit: refuses generated and third-party files, and says what to
change instead. After an edit: says at once when the file no longer parses. Takes well under a second.

Exit status 2 hands the text on stderr to the assistant. Any fault of this script itself lets the edit through.
"""
import json
import pathlib
import shutil
import subprocess
import sys

GENERATED = {
    "docs/api/generated/": "change docs/api/*.lua and run python3 scripts/api_reference.py",
    "docs/api/vendor/": "third-party definitions: replace the whole folder with a newer version, never edit it",
    "site/scene/out/": "change site/scene/*.js and run npm --prefix site/scene run build",
    "examples/pastes.json": "written by scripts/pastebin.py, which the owner runs",
}


def main():
    event = json.load(sys.stdin)
    path = pathlib.Path(event["tool_input"].get("file_path") or event["tool_input"].get("notebook_path") or "").resolve()
    # The checkout which holds the file: a session may edit in a worktree below its own.
    root = next((folder for folder in path.parents if (folder / ".git").exists()), None)
    if root is None or not (root / "scripts/lint.py").is_file():
        return 0
    name = str(path.relative_to(root))
    if event["hook_event_name"] == "PreToolUse":
        for prefix, instead in GENERATED.items():
            if name.startswith(prefix):
                print(f"{name} is not edited by hand: {instead}.", file=sys.stderr)
                return 2
        return 0
    commands = [[sys.executable, "scripts/lint.py", str(path)]]
    if path.suffix == ".py" and shutil.which("ruff"):
        commands.append(["ruff", "check", "--quiet", "--output-format", "concise", str(path)])
    if path.suffix == ".sh" and shutil.which("shellcheck"):
        commands.append(["shellcheck", "--format", "gcc", str(path)])
    said = ""
    for command in commands:
        done = subprocess.run(command, cwd=root, text=True, capture_output=True, timeout=20)
        if done.returncode:
            said += done.stdout + done.stderr
    if said:
        print(said.strip()[:3000], file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (KeyError, ValueError, OSError, subprocess.SubprocessError) as fault:
        print(f"check_edit.py: {fault}", file=sys.stderr)
        sys.exit(0)
