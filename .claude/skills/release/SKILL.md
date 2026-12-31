---
name: release
description: Prepare and check a release of the mod - version, changelog, full checks, jars, notes, download links. Use when the owner asks to release or to change the version. The public steps are the owner's.
disable-model-invocation: true
---
# A release

Versions are 0.x.y with `-alpha.N` or none; never 1.x unless the owner says so.

**Prepare**
1. `mod_version` in `gradle.properties`; the new heading in `CHANGELOG.md` (what is new, what stops working); `.github/RELEASE_NOTES.md`,
   `README.md` and `publishing/curseforge/` where they name the old version (`git grep` it).
2. `export TRUNKLINE_ACCEPT_EULA=true`, then `scripts/verify.py --full`. Everything passed, nothing "not run".
3. `scripts/build.sh`, `python3 scripts/release.py --skip-build`, `python3 scripts/verify_release.py`: the jars as a stranger gets them.
4. `python3 scripts/pastebin.py --check`: are the pastes those of this version? If not, the owner uploads.
5. No personal data in what is published: search the diff for names, addresses and home folders.

**Then stop and show the owner** the version, the changelog, the results, and the list of public steps. Do only those they agree to:
1. Push to GitHub; a tag `v<mod_version>` makes `.github/workflows/release.yml` publish the jars.
2. Upload both jars on CurseForge (`publishing/curseforge/README.md`).
3. The two new file ids: `curseforge_*_file` in `gradle.properties` and the links in `README.md`.
4. `scripts/deploy_sites.sh all`, then open the live download buttons.
5. `docs/STATUS.md`.
