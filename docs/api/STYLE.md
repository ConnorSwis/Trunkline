# Writing the API reference

One source: the `*.lua` files here, in LuaLS form. Everything in `generated/` and the `API` pages of the site come from them. Read `net.lua`
(a module), `peripheral-locker.lua` with `peripheral-device.lua` (a peripheral) and `event-list.lua` (events) and copy them.

## Files
| File | First lines |
|---|---|
| `<module>.lua` | `---@meta trunkline.<module>` |
| `peripheral-<name>.lua` | `---@meta _`, `--- Kind: peripheral trunkline_<name>` |
| `event-list.lua`, `error-list.lua` | `Kind: events`, `Kind: errors` |
| anything else | `Kind: types` (objects shared by several pages) or `Kind: global <name>` |

The header then has `--- On:` (computer, turtle, pocket, phone page), an empty `---` line, then the text. The first sentence of
the text is the summary (index, search, `llms.txt`), here and for a function.

## Blocks
- A class: description, `---@class Name` (`: Parent` to inherit), `---@field`, then `local X = {}` if it has functions, written as `function X.name(a) end` or `function X:name(a) end`.
  The module's own class is named `trunkline.<module>`, a peripheral's `trunkline_<name>`, an event's `event.<name>` (its fields are the arguments, in order).
- A function: description, `---@async` if it waits, `---@param` for each argument in signature order (`name?` if it may be left out), `---@return type name` for each value.
- Lines in a description: `Fails: a, b` (codes from `error-list.lua`), `On:`, `Unstable: why`, `From:` (events).
- A class of data: `Example: { ... }` (a real value from a run) or `No example: why`. A class with functions outside the module's own: `Probe: <Lua expression making one>`. Classes named `...Options` need neither.
- Something which exists but is not for programs (`_name`): `---@private`; a private field: `---@field private name type`.

## Words
Short, plain, neutral: what a tool does, not how a business should be run. Say unit, limit and default in the field's or argument's text. An optional one says `Default ...`,
`Without it ...`, `Missing ...` or `Omitted`. Take every fact from the code or a run.

## Examples
At most 15 lines, of at most about 60 characters (`--check` counts longer ones), each a different kind of project (farm, door, arcade, station ...). Fences: ` ```lua ` runs in the test bench; ` ```lua serves ` is a server, which passes if it
is still running after 3 s; ` ```lua norun: why ` is not run. The bench (`ApiReferenceTest`) gives: this computer at `10.0.0.1`, a neighbour `peer.mc` (`10.0.0.2`) with a line
echo on port 7 and a datagram echo on 5000, and `peripheral.find("trunkline_locker")` with the slot functions (slot 1 holds three apples). An event class with `Example` and code gets
that event queued. Need more on the stage? Add it in that test.

## Coverage
`pending.txt` lists what has no page yet: `pending` (being changed by others), `todo` (to write: delete the line when you add the file), `never` (leaves the mod), `internal`.
The pending and todo lines must be gone at release. A peripheral or `trunkline_sim` is compared with its Java class by `ApiPeripheralTest`; a module or global by `ApiReferenceTest`
(names, parameter counts, object fields, example values).

## The download for editors
`trunkline-lua-types.zip` is a folder to open in VS Code: the files of `pack/` (settings, starter, `cc-extra.lua` for
corrections to third-party definitions), `vendor/` (third-party, never edited) and every definition here and under
`examples/`, plus `library/trunkline-cc.lua` (peripheral types and event values), which the script writes. A module of
`examples/` which something requires needs a definition. A field named `private`, `public`, `protected` or `package`
is written `---@field public private boolean`. `scripts/tests/test_intellisense.py` asks the language server.

## Commands
```sh
python3 scripts/api_reference.py            # write generated/ (commit it; after a merge conflict run this again)
python3 scripts/api_reference.py --check    # definitions sound, generated files fresh; --release: nothing pending or todo
python3 scripts/wiki.py                     # the site, with the API pages
./gradlew :lua-tests:test --tests '*ApiReferenceTest' :common:test --tests '*ApiPeripheralTest' --max-workers=2
```
