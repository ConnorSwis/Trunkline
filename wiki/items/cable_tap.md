---
purpose: Copies the packets passing its stretch of cable to a computer, for watching.
group: network
keywords: sniff, debug, packets, watch, listen
---

## How to use

Stand it against a device or cable it into the network you want to watch, with a computer directly beside it. Press **Filter** to narrow what is copied, then **Start**, and read the copies on its screen counts or from a program.

## Lua example

Set a password on the tap's screen first.

```lua
local tap = assert(peripheral.find("trunkline_tap"))
assert(tap.unlock("secret"))
assert(tap.start({ proto = "stream", port = 80 }))
os.sleep(10)
print(textutils.serialise(tap.read()))
tap.stop()
```

## Tips and faults

- It sees everything on its cable, whoever it belongs to. `https` stays unreadable.
- It reads nothing on a run which holds another player's protected cable.
- A switch or router with approval hides what is behind it until you approve the tap.
- It changes and blocks nothing. A server can switch taps off.
