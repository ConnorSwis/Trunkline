# Card readers and other mods

Trunkline has no cards or readers of its own and needs no other mod. If another mod gives ComputerCraft a card reader
(or a keypad, or a scanner), it is a peripheral of that mod with its own events, and a program can join it to
Trunkline if you choose to.

This example opens a door for a card which was granted `door` with `trunkline.access`. The event name and its values
are placeholders: take the real ones from the documentation of the mod you use.

```lua
local access = assert(require("trunkline.access").open("/srv/door"))
-- once, for each card:  access:grant({ subject = "card-1", what = "door",
--   seconds = 604800, op = "issue:card-1" })

while true do
  local _, _, cardId = os.pullEvent("card_swiped") -- placeholder
  if access:check(tostring(cardId), "door") then
    redstone.setOutput("back", true)
    sleep(2)
    redstone.setOutput("back", false)
  end
end
```

## Example: a member card shows that member's locker code

Needs [Classic Peripherals](https://modrinth.com/mod/F0AMrDjl) (its `nfc_reader`), a locker on the left of the
computer with attached control on. Each time a known card is read, its slot gets a new code and the screen shows it.

```lua
local lockers = require("trunkline.locker")
local l = assert(lockers.wrap("left"))
-- The public key of a card is printed the first time it is read.
local members = { ["public key of a card"] = 1 }

while true do
  local _, _, _, key = os.pullEvent("nfc_data")
  local slot = members[key]
  if slot then
    print("Locker " .. slot .. ", code " .. assert(l.setCode(slot)))
    sleep(10)
    term.clear()
    term.setCursorPos(1, 1)
  else
    print("Unknown card: " .. tostring(key))
  end
end
```

## Events of some readers

| Mod | Event | Values after the name |
|---|---|---|
| [Classic Peripherals](https://peripherals.proto.land/peripherals/nfc-reader/) | `nfc_data` | side, card data, card public key |
| [CC: Keycards](https://www.curseforge.com/minecraft/mc-mods/cc-keycards) | `keycard_scan` | reader, scan id, card (`valid`, `issuer`, `data`); answer with `respond` |
| [CC SmartCard](https://github.com/wxdao/cc-smartcard) | `smart_card_inserted`, `smart_card_removed` | reader |

These names come from the authors' own pages as read on 26 December 2026. Nothing here was run together with those
mods; check their pages for the game version and loader you use.
