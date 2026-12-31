# Trunkline

A CC: Tweaked add-on for Minecraft 1.21.1, on Fabric and NeoForge: an internet inside the game (cables, routers, domains,
https, websites, phones) which players build and program on ComputerCraft computers. Java 21, Lua, plus a website, a wiki
and a documentation server. The mod gives tools; it never ships a finished business.

Start with `docs/STATUS.md` (what is true now) and `docs/AGENT_MAP.md` (where things are). Read more only when the task
needs it: `docs/CHANGING.md` says which files a kind of change touches, `docs/DECISIONS.md` what is settled and why.

## Commands

```sh
scripts/doctor.py                       # what this machine lacks, and how to get it
scripts/verify.py --changed             # checks what your changes can break: run before you say "done"
scripts/verify.py                       # quick set: no game, no real-time Lua
scripts/verify.py core --tests '*StreamTest'         # one class: core, luabridge, common, lua
scripts/verify.py fabric --tests screengametests     # GameTests whose names contain this
scripts/verify.py --full                # everything; about an hour
scripts/verify.py --list                # all targets; docs/VERIFYING.md explains them
scripts/build.sh --loader fabric        # a jar, in fabric/build/libs/
```

Each failure is printed with its test, message, place in our code and the command which repeats it; logs are in
`reports/verify/`. Exit 3 means something could not run: that is not a pass, say so.
Gradle by hand needs `JAVA_HOME` at a JDK 21 (`verify.py` finds it on macOS).

## Shape

| Where | What | May use |
|---|---|---|
| `core/` | the network engine, in plain Java | the JDK only |
| `luabridge/` | the `trunkline` Lua global | core, CC's Lua API |
| `common/` | blocks, screens, packets, saves; all of the mod for both loaders | core, luabridge, Minecraft |
| `fabric/`, `neoforge/` | thin bindings to each loader | common and its own loader |
| Lua ROM, below `common/src/main/resources/data/computercraft/lua/rom` | libraries and programs on computers | the `trunkline` global |
| `testing/lua-tests/` | Lua tests on real CC computers without a game | |
| `examples/` | programs players may copy; not in the jar | the Lua libraries |
| `wiki/`, `site/`, `deploy/` | the wiki, the website, and what serves them | |

## Rules

- Write it once in `common/` or `core/`. A class copied into both loaders is a mistake.
- Tools, not businesses: no built-in bank, shop, provider or phone app. Those are examples at most.
- Clients, Lua programs and packets are untrusted. Limit sizes when decoding; check reach, rights and rate on the server.
- Nothing slow on the server thread: no scan per tick, no block entity renderer, no work or callback under the engine lock.
- Words shown to players go in `common/src/main/resources/assets/trunkline/lang/en_us.json`: plain, short, sentence case.
- Never weaken, skip or delete a test to get a pass. If the behaviour was meant to change, change what the test expects
  and say so.
- Behaviour players or programs see is described in `docs/` and `CHANGELOG.md`, and tested.
- No migration code for old worlds or programs while versions are 0.x; say in one line what stops working.
- Style: that of the code around it. Four spaces in Java, two in Lua, lines to about 120, comments say why.

## Pitfalls

- Generated, so change the source and run the generator: `docs/api/generated/` (`scripts/api_reference.py`), textures,
  models and blockstates (`scripts/gen_*.py`), `site/scene/out/` (npm build), `examples/pastes.json`
  (`scripts/pastebin.py`). `docs/api/vendor/` is third-party.
- A GameTest class is listed in both `GameTests.CLASSES` and `fabric/src/gametest/resources/fabric.mod.json`, a Lua
  suite in `PureLuaTest.suites()`. Forgotten, it does not run.
- The whole `lua` target runs in real time and is by far the slowest. Name a class while you work.
- One Minecraft server at a time on a machine: all share the voice chat port. `verify.py` takes turns between worktrees.
- Servers need the Minecraft EULA: `docs/STATUS.md` says whether the owner accepted it, and for what.
- The first Gradle run in a new worktree remaps Minecraft for minutes. `scripts/worktree.sh add NAME` copies that instead.

## Limits

- Ask the owner before: pushing, releasing, deploying the sites, uploading to Pastebin or CurseForge, or anything with an
  account. `docs/VERIFYING.md` lists what needs a person, and why.
- No names, email addresses, tokens or paths of a person's machine in any file, commit or request.
- Commits carry no credit lines for tools or assistants.
- Stop only processes you started. Never touch a real Minecraft folder or launcher. Scratch goes in `.work/` or `reports/`.
- When you finish: update `docs/STATUS.md` if a fact in it changed, add to `docs/DECISIONS.md` if something was settled.
