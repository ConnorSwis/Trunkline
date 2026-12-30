---
purpose: Reads and drives redstone on its six sides, from a computer nearby or far away.
group: network
keywords: redstone, remote, control, door, output, input
---

## How to use

Reads and drives redstone on its six sides, for a computer beside it or far away. For a computer beside it, switch **Computers beside it** on. For one far away, cable it to your network, press **Make a key** and use the address and key. Sides are named from its front; outputs are 0 to 15 and survive a restart.

## Lua example

```lua
local relays = require("trunkline.relay")
local r = assert(relays.open("10.0.1.30", "KEY"))
r.output("back", 15)
print(r.input("front"))
```

## Tips and faults

- Anyone with the key can switch it. **Replace** makes a new one.
- It works only while its chunk is loaded: see [[server_rack]].
