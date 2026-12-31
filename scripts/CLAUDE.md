# scripts

Python 3.11+ with the standard library only; shell for macOS's bash 3.2. The first lines of each script say what it does.
Pictures are resized with ImageMagick (`magick`).

- Checking: `verify.py` (all of it), `lint.py`, `doctor.py`, `services.py`. A new kind of check is a target in `verify.py`:
  its commands, time limit, what it proves and which files can break it.
- Art: `gen_*.py` on `devkit.py` and `devkit_casing.py` write textures, models and blockstates. Same input, same bytes. Run the
  generator, then look at the pictures; `check_zfight.py` finds faces in one plane.
- Servers for tests: `server-test/run.py` (stories), `robustness/` (kills, damaged data), `load/`, `perf/`. They build a throwaway
  server below `.work/`, bound to loopback, and need `TRUNKLINE_ACCEPT_EULA=true`.
- `client-test/session.py` drives real game clients and opens windows.
- `release.py`, `pastebin.py upload` and `deploy_sites.sh` without `--build` or `--dry-run` reach the outside: owner only.

A fault message says what is wrong, where, and what to do. A check which could not run never reports a pass.
Check: `scripts/verify.py lint scripts`.
