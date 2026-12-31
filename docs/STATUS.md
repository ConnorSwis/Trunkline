# Status

What is true now. Keep it to one page and correct it when it changes; history is in `CHANGELOG.md` and git.
Last checked: 2026-12-31 (`verify.py --full` passed: 64 minutes, both loaders).

## Released
- Version: `mod_version` in `gradle.properties`. 0.4.0-alpha.1 is the first public release, on GitHub and CurseForge.
- Live: the website, the wiki and the documentation server, at the addresses in `gradle.properties`.
- Minecraft 1.21.1 only, Fabric and NeoForge.

## Working on
Nothing is in progress. The next version is not planned yet: ask the owner before starting a feature.

## Known gaps
- Never tested by people: a voice call, two players with clients, a load of several hours, anything but macOS on Apple silicon.
  See [KNOWN_LIMITATIONS.md](KNOWN_LIMITATIONS.md#testing).
- `examples/` and the pastes on Pastebin can differ: `python3 scripts/pastebin.py --check` says so.

## What the owner has allowed
- **Minecraft EULA:** accepted by the owner for isolated, local, throwaway test servers. Set `TRUNKLINE_ACCEPT_EULA=true` for
  the test commands of this repository, and for nothing else.
- Downloading what the build and the tests need.

Everything in "Needs a person" of [VERIFYING.md](VERIFYING.md#needs-a-person) is asked for each time.

## Good to know
- One developer machine with a nearly full disk and 16 GB: few worktrees, remove them and their output when merged.
- A full `verify.py --full` belongs before a release or after a change across parts. When only words changed,
  `--changed` is enough.
