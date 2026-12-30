---
title: Lockers, printers, fax and doors
purpose: Use the mod's machines by hand and from your own programs, and decide who else may.
keywords: locker, parcel, code, printer, <!-- extras -->printd, <!-- /extras --> lpr, fax, door, ticket, redstone, relay, peripheral, unlock, password, rights
group: Programs
---

A Trunkline block beside a computer, or on its wired modem, is a peripheral: `peripheral.find("trunkline_locker")` and
call it with a dot, `locker.setCode(3)`.

Most changes need the device's password or a right which its owner granted ([programs and rights](guide:security#programs); lockers differ, below). Some things only a player can do, such as answering a call or switching computer
control on for a locker or relay.

## Lockers

A [[pickup_locker]] has six slots, each with its own 4 digit code. It needs no cable. Anyone who clicks it gets the
keypad; five wrong codes lock it for a minute. The owner presses **Manage**, clicks a free slot, puts things in,
closes, and reads off the code. A used slot offers **Open**, **New code**, **Set code**, **Keep code** (the code stays
after emptying, and its holder may put things in) and **Make free**.

![The locker owner screen with six slots](screen:locker-owner-slots)

For programs, the owner first switches on **Computers next to it** on the **Network** page. It starts off because
whoever can put a computer against the locker, or join its cable, can read and change its codes, so wall in the back
and sides. A program beside it needs no password to set and clear codes or move items in with `load`. Over the network,
`require("trunkline.locker").connect(address, key)` with the values from **Show key** can do codes but cannot move
items. A computer beside it gets the event `trunkline_locker` when a slot is opened, filled or emptied.

With a computer on the locker's left (seen from the locker's front) and a chest on the computer's right, this loads up
to 8 items from the first chest slot into a free slot and prints the code:

<!-- file: load /load.lua -->
```lua
local locker = require("trunkline.locker").wrap("left")
assert(locker, "no locker on the left")
for _, slot in ipairs(assert(locker.slots())) do
  if not slot.used then
    local moved = assert(locker.load(slot.slot, "right", 1, 8))
    if moved == 0 then return print("Nothing in the chest") end
    print("Slot " .. slot.slot .. " code " .. assert(locker.setCode(slot.slot)))
    return
  end
end
print("No free slot")
```

<!-- extras -->
The example `locker` is a website which shows your slots on a phone ([examples](guide:examples)).
<!-- /extras -->

## Printing for other computers

<!-- extras -->
A CC: Tweaked printer beside a computer works as usual with `peripheral.find("printer")`. To let others print on it,
run the print server from the [examples](guide:examples):

1. Put paper and black dye in the printer, then `pastebin run 9J8g5YaS print`.
2. `/pkg/print/printd.lua name Office printer`, then `service enable printd /pkg/print/printd.lua`.
3. Elsewhere: `lpr status 192.168.1.30`, then `lpr 192.168.1.30 notes.txt`. In `browser`, `s` prints the page.

At first only your own network may print. `printd allow accounts` (with `adduser`) or `printd allow all` widen that,
and with `printd price 2` each job waits until you type `printd release <id>`, after you were paid your own way. Type
`/pkg/print/` before these commands and restart the service after. Programs use `require("trunkline.print")`.
<!-- /extras -->
<!-- no-extras -->
A CC: Tweaked printer beside a computer works as usual with `peripheral.find("printer")`. Printing on it from another computer takes a print server which you write. The built-in `lpr` and [trunkline.print](api:print) are only the sending side.
<!-- /no-extras -->

## Fax

A [[fax_machine]] sends a written book, printout or fax page to another, which prints it. It needs a cable, and numbers
need a [phone company](guide:phone-company).

1. On each machine open **Setup**, enter the exchange's domain and press **Get a number**.
2. Put paper and any dye in the slots of the receiving machine.
3. Put the document in the **Document** slot, open **Send**, type the number and press **Send fax**.

**Sent** shows whether it arrived. With no paper, dye or tray space the fax waits, at most 16 of them. Cellphones cannot
receive faxes. Without an exchange, `ip:address:5060` works on your own network.

## Tickets and doors

`trunkline.access` remembers that a ticket may be used so many times; your program does the rest. Put a computer beside
an iron door with redstone from the computer's back, and a printer on another side. `sell.lua` prints three one-use
tickets:

<!-- file: doors /sell.lua -->
```lua
local access = assert(require("trunkline.access").open("/srv/tickets"))
local printer = peripheral.find("printer")
for i = 1, 3 do
  local number = trunkline.crypto.toHex(trunkline.crypto.randomBytes(4))
  assert(access:grant({ subject = number, what = "show", uses = 1,
    op = "sale:" .. number }))
  assert(printer.newPage(), "no paper or ink")
  printer.write("Ticket " .. number)
  printer.endPage()
end
```

`door.lua` lets each one in once:

<!-- file: doors /door.lua -->
```lua
local access = assert(require("trunkline.access").open("/srv/tickets"))
while true do
  write("Ticket: ")
  local number = read()
  if access:use(number, "show", "door:" .. os.epoch("utc")) then
    redstone.setOutput("back", true)
    sleep(3)
    redstone.setOutput("back", false)
  else
    print("No.")
  end
end
```

![A computer beside an iron door with redstone running from the back of the computer](scene:ticket-door)

The tickets are saved in `/srv/tickets`, so used ones stay used after a restart. Keep the computer where only you can
reach it, since Ctrl+T stops the program. A [[network_relay]] does the same redstone from a distance, with its key.
