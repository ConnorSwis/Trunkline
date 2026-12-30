# Gameplay: blocks, items, recipes, ranges

## Recipes

Grid rows are separated by `/`; `.` is an empty slot.

| Result | Grid | Letters |
|---|---|---|
| Copper Network Cable x8 | `WWW/CCC/WWW` | W string, C copper ingot |
| Patch Cable x4 | shapeless | 1 copper cable, 1 string |
| Fibre Network Cable x6 | `WWW/GGG/TWT` | W string, G glass, T redstone torch |
| SIM Card | shapeless | 1 paper, 1 gold nugget, 1 redstone |
| Locker | `IDI/CRC/III` | I iron ingot, D iron door, C chest, R redstone |
| Network Interface | `ICI/IRI/IGI` | I iron ingot, C copper cable, R redstone, G gold nugget |
| Network Switch | `III/CCC/IRI` | I iron ingot, C copper cable, R redstone |
| Router | `.C./IRI/III` | I iron ingot, C copper cable, R redstone |
| Registry Node | `IBI/CDC/IRI` | I iron ingot, B book, C copper cable, D diamond, R redstone |
| Server Rack | `IBI/IEI/IBI` | I iron ingot, B iron bars, E ender pearl |
| Access Point | `.E./ICI/IRI` | E ender pearl, I iron ingot, C copper cable, R redstone |
| Radio Tower | `IEI/IRI/ICI` | I iron ingot, E ender pearl, R comparator, C copper cable |
| Tower Mast x4 | `I.I/III/I.I` | I iron nugget |
| Backbone Terminal | `DED/FCF/BGB` | D diamond, E eye of ender, F fibre cable, C comparator, B block of iron, G block of gold |
| Handset | `III/R.N` | I iron ingot, R redstone, N note block |
| Telephone | `.H./BRB/ICI` | H handset, B stone button, R redstone, I iron ingot, C copper cable |
| Network Analyzer | `IGI/IRI/ICI` | I iron ingot, G glass pane, R redstone, C copper cable |
| Wireless Network Card | `.E./GRG/ICI` | E ender pearl, G gold nugget, R redstone, I iron ingot, C copper cable |
| Cellphone | `IGI/IHI/IRI` | I iron ingot, G glass pane, H Wireless Network Card, R redstone |
| Fax machine | `.P./HRB/ICI` | P paper, H handset, R redstone, B stone button, I iron ingot, C copper cable |
| Signal Lamp x2 | `.G./NLN` | G glass, N iron nugget, L redstone lamp |
| Cable Tap | `.S./CRC/.I.` | S spyglass, C copper cable, R redstone, I iron ingot |
| Network Relay | `ITI/CMC/III` | I iron ingot, T redstone torch, C copper cable, M comparator |
| Cable Spool | `.I./ISI/.I.` | I iron ingot, S stick |
| Advanced Router Upgrade | `GRG/RCR/GRG` | G gold ingot, R redstone, C comparator |
| Enterprise Router Upgrade | `DGD/BCB/DGD` | D diamond, G block of gold, B block of redstone, C comparator |
| Carrier Router Upgrade | `DED/NCN/DED` | D diamond, E echo shard, N netherite ingot, C comparator |

Cables break by hand. The other blocks need a pickaxe.

## Blocks

| Block | What it does |
|---|---|
| Copper cable | Cheap, short runs: up to **64** blocks from a powered or active device. |
| Patch cable | Thin copper for the last stretch: lies on a floor, wall or ceiling, climbs to the cable above or below, joins copper cable and any device beside it. Counts as copper cable (same speed and run length). Needs a solid surface behind it; taking that away drops the piece. |
| Fibre cable | Faster, up to **1024** blocks. Fibre and copper do not join directly; use a switch. |
| Network Interface | A computer's network card. Place it next to the computer (CC wired modems can join them too). |
| Network Switch | Joins cables into one network. |
| Router | A new one is a home router: all sides but the internet one are one network. As access, routed or border router each side is its own network. Gives addresses (DHCP), routes, has a firewall. |
| Registry Node | Connect to your network to register and look up domain names. Answers at `10.255.0.53`. |
| Server Rack | Keeps its own chunk running. |
| Access Point | Small unit for a floor, wall or ceiling. Wireless network, **24** blocks. Cable it to a router or switch. |
| Radio Tower | Wireless, **128** blocks, plus **64** per mast (up to **16** masts, 1152 blocks). |
| Tower Mast | Stack directly on a radio tower. |
| Backbone Terminal | A pair links two dimensions, with a budget of traffic. |
| Locker | Six slots, each opened with a 4 digit code ([how](HARDWARE.md#locker)). |
| Telephone | Calls other phones. Rings with a bell. Stands on a desk or hangs on a wall. Redstone power while it rings. |
| Fax machine | Sends written pages to another fax machine, which prints them ([how](FAX.md)). |
| Signal Lamp | Shows the lights of the device it is on, or a colour and pattern of its own ([how](HOW_IT_WORKS.md#signal-lamp)). |
| Cable Tap | Copies the packets on its cable to a computer beside it ([how](HOW_IT_WORKS.md#cable-tap)). |
| Network Relay | Redstone on six sides for programs ([how](HOW_IT_WORKS.md#network-relay)). |

Network data does not depend on loaded chunks: cables in unloaded chunks still carry traffic. A computer in an
unloaded chunk is off and cannot answer.

## Using blocks

Breaking a device keeps what was set up on it and stored in it; place the item to have it back, or craft it alone to
clear it. A wrench from another mod turns blocks and, while sneaking, picks them up. See
[Moving and resetting devices](DEVICES.md).

Right-click a device to open its screen, within **8** blocks. The pill at the top says what the light on the block
says (**Ready**, **Busy**, **Setup**, **Fault** or **Off**, as on a router or access point); a block without a light
says **Online**, **Needs attention** or **Off**. If something is wrong, a card says what and offers **Fix** or
**Show me**. Pages are
listed on the left, and **?** explains the current page. Deleting something can usually be undone for a few
seconds. Only the player who placed a device, or an operator, can change it; others can look.

| Screen | Pages | What you can do |
|---|---|---|
| Router | Overview, Internet, Computers, Devices, Access, Settings, Ports, Rules, Routes, Customers, Traffic | See the six sides; name ports; choose addresses; rename, reserve or block devices; write rules; add routes; limit data, speed and time; watch traffic; set the access password and trusted routers |
| Switch | Overview, Settings | See what is on its network; name it |
| Network Interface | Overview, Settings | See the computer and its address; **Change** it to a manual address |
| Access Point | Overview, Devices, Network, Settings | Network name, open or password, range, connected devices, block, phone carrier |
| Radio Tower | Overview, Devices, Channel, Settings | The same, plus a channel list showing what is in use nearby, masts and linked towers |
| Backbone Terminal | Overview, Settings | See the link; **Connect** to another of your terminals, or **Unpair** |
| Registry Node | Find a name, My names, Register, Settings | Check names, see yours and the steps to register one |
| Server Rack | Overview, Running, Advanced | See whether it works and what it keeps running; only an operator can switch it on or off |
| Telephone | Keys, Calls, Number | See [Telephones](#telephones) |

On a router:

- **Devices** shows computers by name. Edit one to name it or to **always give it the same address**.
  **Block** stops it reaching other networks through this router.
- **Rules** has presets: **Block a device**, **Block a service**, **Allow only web** and **Custom rule**.
  Services are picked by name (Web, Chat, Mail, Name lookup, Phone calls). The first rule that fits wins;
  anything else is allowed; replies to allowed traffic pass.
- **Access password** (Settings): programs need it to change the device (`unlock`). Without one they cannot.
  With one set, everybody, the owner and operators too, must type it before the screen shows anything.

Blocking on an access point or tower disconnects the device and keeps it out until you **Unblock** it.
Names are at most 32 characters. Two towers with the same channel and password that reach each other link
without cable.

## Service (running a cafe or an internet company)

The whole job, step by step: [Internet providers](../wiki/guides/11-providers.md).

A router counts what it forwards for each device on its own networks and for each customer, sent and received.
Traffic which stays inside one network never reaches the router, so it is neither counted nor limited.

On the router's **Customers** page, one list for houses, phones and devices:

- **Devices without service**: **Let through** (the usual), or **Sign-in page only**. Then a device without
  service reaches only name lookups, the router itself (which gives it its address), up to 16 **free addresses**
  and the sign-in page (`https://...`), of which computers and phones are told.
- **Add customer**: pick a device, then how much **data** (unlimited or 1 MB to 1 GB), how fast, and when it
  **ends** (real time). Service which is used up or out of date stays listed as **Data used up** or **Ended**, and
  the device reaches only what a device without service reaches on a closed router, also on an open one.
- Each row shows the state, speed, data left, end and what was used, and has **Block**.

Traffic with the free addresses and name lookups is counted but uses up nothing and is not slowed. A speed limit
lets a short burst through at once and then paces the rest. Put the sign-up page's server, and any name server its
domain needs, in the free addresses. Records are saved with the world, at most 1024 per router.

A computer behind a closed network shows **No service on this network** in `ip`; a program gets the error
`restricted`. Programs can sell service through the [router peripheral](LUA_API.md#service-and-metering). The phone
exchange can cut a customer off with `pbxd suspend <number>` (no calls or texts either way until
`pbxd resume <number>`), and `pbxd counts` lists calls made and texts sent per number. Phones can also report
how long calls really lasted, without the words ([call records](LUA_API.md#call-records)). Neighbours' routers
can be carried under agreements; see [Carriers](LUA_API.md#carriers).

## Network Analyzer

- Use on a device: a report draws the path from that block step by step, with the broken one in red and its fix
  (page **Path**).
- Use in the air: lists wireless networks that reach you (page **Nearby**).
- **Sneak**-use on one backbone terminal, then on another: pairs them. You must own both (or be an operator).
  Sneak-use in the air forgets the first choice.

## Wireless pocket computers and turtles

Craft the Wireless Network Card onto a pocket computer (put both in the crafting grid), or equip it on a turtle
(`turtle.equipLeft()` or `equipRight()`). Then run `netsetup` to pick a network and enter its password.

## Cellphones

A cellphone works over any access point or radio tower, without a computer: calls, texts, contacts, web pages and apps.
It is on the network only while somebody carries it. See the [cellphone guide](CELLPHONE.md).

## Lockers

A locker has six slots. Anyone takes the things from a slot by typing its 4 digit code. Whoever places it owns it,
and only the owner or an operator can break it. The owner sets codes on its screen, by program, or on a website of their own
(see `examples/locker`). Attached computers may control it only while **Computers next to it** is on, which starts off.

## SIM cards

A SIM card sets up a phone in one move. Put a blank card in a disk drive on top of or behind the computer which runs
`pbxd`, run `/pkg/exchange/sim.lua`, then use the card on a cellphone. `pbxd replace <number>` ends a lost card.

## Server racks

- One working rack per chunk. By default **2** per player and **16** per server.
- In a rack's chunk at most **8** network interfaces are connected to computers.
- Only the rack's own chunk is kept running (with the game's ticket around it). Cables elsewhere need no loading.

## Telephones

- Use the phone block and open **Number** to get a number or set one up by hand, then call from **Keys**.
  **Calls** lists calls since the server started; only the phone's owner or an operator sees it. The owner can also set
  the device password for programs behind **Password** on the **Number** page.
- Without an exchange you can only dial `ip:10.0.1.7`. With one, dial numbers (see [Services](SERVICES.md)).
- You answer or start a call in person: at the phone block, or through a chat prompt for a pocket computer.
  A program can ask for a call but can never open your microphone.
- You are on one phone at a time: answering or dialling on another one ends your call on the first.
- Walk more than **8** blocks away and your microphone closes; use the phone again within **30** seconds to
  take the call back, or it ends.
- **Speaker** mode plays the other side at the block, heard within **12** blocks. It does not pick up bystanders.
- Proximity voice chat keeps working, so people near you hear you talk.
- Without Simple Voice Chat calls still ring and connect, but carry no sound.
