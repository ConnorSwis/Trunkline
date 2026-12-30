# Hardware

What each block and item does, what a computer sees beside it, and who may change it. Recipes and ranges are in
[Gameplay](GAMEPLAY.md); the calls are in the [Lua API](LUA_API.md#peripherals).

## Network

| Block or item | Peripheral | Notes |
|---|---|---|
| Copper, patch and fibre cable | none | copper runs 64 blocks, fibre 1024; they do not join directly |
| Network Interface | `trunkline_nic` | a computer's network card |
| Network Switch | `trunkline_switch` | joins cables |
| Router | `trunkline_router` | six networks, DHCP, firewall, service records, transit |
| Access Point | `trunkline_access_point` | Wi-Fi, 24 blocks; password or carriers' SIMs |
| Radio Tower and Masts | `trunkline_tower` | 128 blocks plus 64 a mast; password or carriers' SIMs |
| Backbone Terminal | `trunkline_backbone` | joins two dimensions |
| Registry Node | `trunkline_registry` | keeps domain names |
| Server Rack | `trunkline_rack` | keeps its own chunk running |
| Network Relay | `trunkline_relay` | redstone on six sides, from a computer beside it or over the network |
| Cable Tap | `trunkline_tap` | copies the packets passing its cable |
| Signal Lamp | `trunkline_lamp` | shows a device's light; any computer beside it can set it |
| Cable Spool | none | lays fibre from your inventory along a route |
| Wireless Network Card | a computer's `wireless` interface | on pocket computers and turtles |
| Network Analyzer | none | draws a device's path; pairs backbone terminals |

## Telephones and paper

| Block or item | Peripheral | Notes |
|---|---|---|
| Telephone | `trunkline_phone` | you answer and speak in person; a program cannot open a microphone |
| Fax Machine | `trunkline_fax` | a computer needs rights set on its screen ([Fax](FAX.md#programs)) |
| CC printer | CC `printer` | used by `printd` |
| Cellphone | none | calls, texts, web, apps; works while carried ([Cellphone](CELLPHONE.md)) |
| SIM Card | none | written with `sim` in a disk drive; sets up a phone: number, name, Wi-Fi, home page, contacts, apps |

## Redstone, lights and listening

| Block | Peripheral | Notes |
|---|---|---|
| Signal Lamp | `trunkline_lamp` | copies the lights of the device it is on; dye and empty hand for its owner, any computer beside it ([more](HOW_IT_WORKS.md#signal-lamp)) |
| Cable Tap | `trunkline_tap` | copies the packets on its cable to a computer beside it ([more](HOW_IT_WORKS.md#cable-tap)) |
| Network Relay | `trunkline_relay` | redstone on six sides for programs, beside it or with its key over the network ([more](HOW_IT_WORKS.md#network-relay)) |

## The locker for programs

It works by hand with no cable and no computer. A computer uses it directly, over a CC wired modem, or over the
network with its key; a cable or Wi-Fi is only needed for the last.

| Block | Peripheral | What it does | Redstone or items |
|---|---|---|---|
| Locker | `trunkline_locker` | six slots, each opened with a 4 digit code | hoppers put in and take nothing out |

Protection of a locker does not stop creative mode, operators, commands or other mods' block movers. Use a land claim
mod to protect a building. Card readers of other mods can be used by programs: [Other mods](OTHER_MODS.md).

## Locker

For a customer: click it, type your 4 digit code, take your things.

For its owner:
1. Place it; only you (and operators) can break it, and it keeps everything when moved.
2. Click it: six slots. Click a free one, put things in, close; the code is shown and can be changed.
3. Click a used slot for a new code, keep code (the code stays, and its holder may put things in) or make it free.
4. Give it a cable or Wi-Fi (**Network** page); a website on an attached computer can manage the codes from afar.
5. A program uses [`trunkline.locker`](LUA_API.md#locker), next to the block or with the key from that page (**Show key**).

Five wrong codes in a minute lock the keypad for 60 seconds for all but the owner. A computer next to the block
controls it only after the owner switched attached control on (**Network** page).

## What happens when

| Event | Result |
|---|---|
| A device's chunk is not loaded | it does nothing until it is; records are kept |
| The server restarts | locker codes and contents are kept |
| Somebody else tries to break a locker | only its owner or an operator can |
| A device is broken | its settings and the things in it stay with the item ([Moving and resetting devices](DEVICES.md)) |
| A device is reset | it is blank; its owner and the things in its slots stay |

Limits: [Lockers](LIMITS.md#lockers).
