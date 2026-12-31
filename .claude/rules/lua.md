---
paths:
  - "**/*.lua"
  - "examples/**"
  - "testing/lua-tests/**"
---
# Lua

- CC: Tweaked's Lua (Cobalt, 5.2 with parts of 5.3), two spaces, `local` everything, a module returns its table.
- Failures return `nil, code, message`; codes are in `docs/api/error-list.lua`. Raise only for wrong arguments.
- Never wait for an event alone: check the state, then wait with a time limit. `net.wait` in the library `net` does it.
  CC's event queue is bounded and drops, so events are hints.
- Files are written whole to a second name and moved into place. Assume the computer is switched off at any line.
- Data from the network is untrusted: limit its size, never `load` it. Serialised answers must not use one table twice.
- A public function has all of: its text in `docs/LUA_API.md`, its page in `docs/api/` (see `docs/api/STYLE.md`), then
  `python3 scripts/api_reference.py`, and a test. `DocsTest` and `ApiReferenceTest` compare them.
- Programs of the mod are small tools. A server or business belongs in `examples/`, whose folders depend only on what
  their README names. Changing an example makes its paste old: the owner uploads (`scripts/pastebin.py`).

Tests run on real CC computers in one JVM, in real time. A suite is a file in
`testing/lua-tests/src/test/resources/suites/`, listed in `PureLuaTest.suites()`; the bench is described in `docs/TESTING.md`.
Networks of several computers: copy `NetworkTest` (Java sets the stage, Lua runs).
Check: `scripts/verify.py lua --tests '*PureLuaTest'`, or the class which names your module.
