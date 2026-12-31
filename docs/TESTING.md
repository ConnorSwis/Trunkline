# Testing

`scripts/verify.py` runs all of this and explains failures: see [VERIFYING.md](VERIFYING.md). The commands below are what it calls.

Set `JAVA_HOME` to JDK 21.

| Level | Command |
|---|---|
| Everything below in Gradle, both loaders | `scripts/test.sh` |
| One loader | `scripts/test.sh --loader fabric` or `--loader neoforge` |
| Core unit and simulation tests | `./gradlew :core:test` |
| Lua bridge | `./gradlew :luabridge:test` |
| Real CC computers in one JVM | `./gradlew :lua-tests:test` |
| Mod unit tests and asset checks | `./gradlew :common:check` |
| GameTests in a headless server | `./gradlew :fabric:runGametest`, `./gradlew :neoforge:runGametest` |
| Without the voice mod | add `-PwithoutVoicechat` |
| Jar checks | `./gradlew :fabric:check :neoforge:check` |
| Screen checks in a real client | `./gradlew :fabric:runClientShots -PuiShots`, `:neoforge:` likewise (see [UI_KIT.md](UI_KIT.md)) |

The core, bridge, harness and `common` tests have no loader and run once. GameTests and screen checks are written once, in `common/`, and run on
each loader. Reports: `fabric/build/test-results/`, `neoforge/build/test-results/`; screenshots:
`reports/client/` (Fabric), `reports/neoforge/client/` (NeoForge). A GameTest run which finds no tests is a
failure: check the count, not only the exit status.

**EULA.** The Fabric GameTest server does not need the Minecraft EULA. NeoForge's GameTest server accepts it by
itself, so run the NeoForge GameTests only if you accept it (https://aka.ms/MinecraftEULA).

## The Lua test bench
Lua is tested on real CC computers in one JVM (`testing/lua-tests`), with the mod's ROM and no game.
- A suite is a file `testing/lua-tests/src/test/resources/suites/<name>.lua`. Add `<name>` to the list in
  `PureLuaTest.suites()` (`src/test/java/dev/trunkline/testing/`).
- Run it: `./gradlew :lua-tests:test --tests '*PureLuaTest' --max-workers=2`. A failing case is named in the report.
- A suite has `test(name, function)`, `eq(actual, expected, what?)` and `truthy(value, what?)`
  (`support/suite.lua`). `require` finds the mod's modules; write files under `/srv/<something of yours>` and delete
  them at the start of a test.
- There are no chests or phones. Give a module a pretend one: most take it as an option (`wrap` of the counter,
  `approve` of agree). A pretend chest which the counter can use:

```lua
local chests = {}
local function chest()
  local box = { slots = {} } -- slots[n] = { name = "minecraft:emerald", count = 3 }
  function box.list() return textutils.unserialise(textutils.serialise(box.slots)) end
  function box.pushItems(to, slot, most)
    local from, target, at = box.slots[slot], chests[to], 1
    if not from then return 0 end
    local n = math.min(most or from.count, from.count)
    while target.slots[at] do at = at + 1 end
    target.slots[at], from.count = { name = from.name, count = n }, from.count - n
    if from.count == 0 then box.slots[slot] = nil end
    return n
  end
  return box
end
chests.top, chests.back = chest(), chest()
local options = { wrap = function(name) return chests[name] end } -- and dir, booked for counter.new
```

- A whole program of your own: read it, `load` it with an environment whose `require`, `peripheral`, `redstone` and
  `term` are pretend ones, and drive what it sets up, as `suites/shelf.lua` does with the example packages. The
  program has to be on the computer: put it in the ROM you build, or join it in front of the suite in a test class as
  `PureLuaTest.suite` joins `support/suite.lua`.

## Documentation checks
`./gradlew :lua-tests:test --tests '*DocsTest'` checks that every `lua` sample in `docs/` parses and that
the functions in `LUA_API.md` and the public modules match each other, and runs the bank and toll bridge of
`BUSINESS.md`. `WikiGuideTest` and `WikiNetTest` run the programs of the wiki's guides, `TutorialTest` those of the provider
and phone company pages and the locker website of `examples/`. `./gradlew :common:test --tests
'*DocsConfigTest'` checks the `config/trunkline.json` keys and defaults in `CONFIGURATION.md` both ways.
Commands and the Java API are not checked automatically.
`python3 -m unittest discover -s scripts/tests` tests the script tools.

The API reference (`docs/api/`, style in `docs/api/STYLE.md`) is checked by `python3 scripts/api_reference.py --check`, by
`./gradlew :lua-tests:test --tests '*ApiReferenceTest'` (names and parameter counts of Lua modules, example values, every example) and by
`./gradlew :common:test --tests '*ApiPeripheralTest'` (peripheral methods).

## Dedicated server scripts
These start a real Minecraft server under `.work/`, bound to loopback, and write `eula=true`. They run only with
`TRUNKLINE_ACCEPT_EULA=true`: set it if you accept the Minecraft EULA (https://aka.ms/MinecraftEULA). Build first.

The phone benchmarks in `scripts/perf/` predate the move of the mail, chat, phone and business programs to
`examples/`: expect parts of them to fail.

- `python3 scripts/server-test/run.py`: end-to-end scenario on both loaders from the built jars.
- `python3 scripts/robustness/<name>.py --loader L`: kills, damaged data, block removal, racks, radio, calls.
- `python3 scripts/perf/run_core.py`, `python3 scripts/perf/run_server.py`: benchmarks.
- `python3 scripts/load/loadtest.py --build --size small --minutes 5`: load test.
- `python3 scripts/client-test/session.py`: real game clients; opens windows.
- `python3 scripts/worlds/check.py --loader L --name <label> --world <zip or folder>`: opens a copy of a world twice
  and prints every difference in what it holds of Trunkline and CC: Tweaked.

Their results go to `reports/`, which is not part of the repository.

## In game: devices which keep their state

What the automated tests cannot show. Do each on both loaders unless it says otherwise; survival mode, two players
where a second one is named.

1. **Every device.** Set up a router, switch, access point, tower, backbone pair, registry node, network interface,
   desk phone, fax machine (with stored faxes and paper), locker (with goods in two slots). Break each, check the tooltip (name, short id, things inside), place it elsewhere. Settings, rights,
   goods, service and faxes are there; a client of the router or access point reconnects without being set up again.
2. **Ways of breaking.** By hand with the wrong tool, TNT, a turtle, creative mode: one item each time, nothing spilled.
3. **Fresh devices** break to plain items which stack. An access point which a computer or cellphone was set to join by
   name keeps that name when moved, although nobody edited it.
4. **Clearing.** Craft alone (refused while things are inside), Reset on each screen, `factoryReset()`. A second
   player resets your device; `/trunkline devices list` shows it and `give` brings it back.
5. **Operator.** `give` with a full inventory in creative mode: the item lies at your feet.
6. **Wrenches.** With Create's wrench (or any item of `trunkline:wrenches`): use turns, sneak-use picks up with state;
   a claim mod refuses both breaking and pick-up.
7. **Refused placement (NeoForge, with a claim or protection mod).** Place a configured router and a locker with goods
   inside another player's claim. The item stays in your hand, nothing drops, and placing it on your own land gives
   the device with everything.
8. **Copies.** `/clone` a configured locker without touching them: within a second the copy has no rights
   or assignments. (Things in slots are copied by `/clone` itself, as with chests.)
9. **Crash.** Break a locker with goods, wait ten seconds, kill the server before the next autosave (`/save-off`
   first), start it. The locker stands with its goods; the item places a blank one.
10. **Calls on paid Wi-Fi.** A cellphone without service is rung through its exchange at a free address and the call
    holds for several minutes. A program which sends bulk data to such a phone's port gets almost nothing through.

## Not tested
No call between two real people with microphones has been made. Voice relay is tested against the voice mod's
API in automated tests only. See [Known limitations](KNOWN_LIMITATIONS.md#testing).
