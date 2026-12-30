---
purpose: A lamp which shows the lights of the device it is on.
group: parts
keywords: light, status, indicator, lamp
---

## How to use

Put it on a floor, wall or ceiling against a device and it copies that device's status light. Dye it, or click with an empty hand, to give it a colour and pattern of its own; shears make it copy again. It gives light but no redstone.

## Lua example

Any computer beside it, or on its wired modem, can set it, with no password.

```lua
local lamp = assert(peripheral.find("trunkline_lamp"))
lamp.set({ rgb = 0x30C060, pattern = "steady" })
```

## Tips and faults

- `lamp.clear()` goes back to copying.
- Anyone who can reach a computer beside it can change it, so do not use it to prove anything.
