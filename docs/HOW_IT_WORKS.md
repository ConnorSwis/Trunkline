# How Trunkline works

This page states what the mod does. Minecraft 1.21.1, CC: Tweaked, Fabric and NeoForge.
Numbers are the defaults in the code. Where a server can change one, the config key is given in
`config/trunkline.json` (for example `limits.copperRun`). 20 ticks are 1 second. KiB is 1024 bytes.

## Contents

1. [The mod in ten sentences](#1-the-mod-in-ten-sentences)
2. [The model](#2-the-model)
3. [Blocks](#3-blocks)
4. [Items](#4-items)
5. [Addresses, routers, names, service, radio, backbone](#5-addresses-routers-names-service-radio-backbone)
6. [Phones, fax, lockers, relay, tap, lamp](#6-phones-fax-lockers-relay-tap-lamp)
7. [Security and ownership](#7-security-and-ownership)
8. [Chunks, saving, restarts, breaking](#8-chunks-saving-restarts-breaking)
9. [Mechanism and what players build](#9-mechanism-and-what-players-build)
10. [Limits and configuration](#10-limits-and-configuration)
11. [Fault finding](#11-fault-finding)
12. [How it is built](#12-how-it-is-built)
13. [Known limits](#13-known-limits)

## 1. The mod in ten sentences

1. Trunkline adds a simulated computer network and telephone system to ComputerCraft computers.
2. Computers join it through a Network Interface block and cables, or by radio (pocket computers and turtles with a
   Wireless Network Card).
3. Routers give out addresses and carry traffic between networks, much as real home routers and provider routers do.
4. A Registry Node lets players register domain names such as `shop.craft` and look them up.
5. Programs talk with datagrams and streams; HTTP, HTTPS and other protocols are Lua libraries on top.
6. Cellphones, desk phones and fax machines call, text and send pages over the same network.
7. A locker, a network relay, a cable tap and a signal lamp connect the network to items, redstone and light.
8. The mod runs none of the services of a society: no web sites, mail, telephone company or provider exists until a
   player runs one.
9. Server software for those jobs ships as example folders in `examples/`, not inside the mod.
10. Nothing here reaches the real internet; ComputerCraft's own `http` API is not touched and still does that.

### A complete network

```
          [Registry Node]
                |
   [Computer]--[NIC]        (a provider's own computer: DNS helper, mail, exchange)
                |  |
                [Router: access role]==========fibre==========[Backbone Terminal] . . . [Backbone Terminal]
                      |  (street cable)
              [Router: home role]----cable----[Switch]----[NIC]--[Computer "web server"]     one per customer
                      |                           |
                [Access Point]                 [Desk Phone]
                      :
              (Wi-Fi) Cellphone, pocket computer
```

`NIC` is the Network Interface block, placed against a computer. None of the provider half is required: two
computers, two Network Interfaces, cable and one router already make a working network.

## 2. The model

### Words

| Word | Meaning here |
|---|---|
| segment | Everything joined without passing a router: cables, switches, access points, towers, backbone pairs. A message to "everyone" (a broadcast) stays inside one segment. |
| cable | Copper, patch or fibre blocks. They only join things. |
| link | A connection the mod worked out: two device sides which can reach each other. |
| address | A number like `10.0.1.20` which names one interface on the network (IPv4). |
| interface | One network connection of a computer: `eth0` (cable) or `wlan0` (radio). Up to 8 per computer (`limits.maxInterfaces`). |
| packet | One unit of data travelling the network, with a source and destination address. |
| port (software) | A number from 1 to 65535 which says which program on a computer the data is for. 80 is web, 443 secure web, 53 names, 5060 phones. |
| port (router) | One of a router's six sides. |
| router | Joins segments and forwards packets between them. |
| provider | A player who runs routers others connect through. It is a role, not a block. |
| name | A domain such as `shop.craft`, looked up to get an address. |

### How links are worked out

- Two devices which touch are linked with no cable.
- Cable joins on all six sides. Copper and fibre never join each other; both may plug into one device. Two cables
  dyed different colours do not join either (section 3).
- Between two device sides there may be at most 64 copper cable blocks (`limits.copperRun`) or 1024 fibre blocks
  (`limits.fiberRun`). A switch or router in the middle starts a new run.
- Only routers, switches, access points, towers and backbone terminals pass traffic through. A Network Interface,
  phone, fax, locker, relay, tap and Registry Node are end points and never bridge two cables.
- An end device attaches to one thing only: the nearest infrastructure port by cable length.
- End devices with no infrastructure at all on their cable are linked to each other. There is then no DHCP, so set
  fixed addresses by hand.
- A signal lamp, a Server Rack and a tower mast are not part of the network.

### From `http.get` in one house to a web server in another

`http.get` here means `require("trunkline.http").get(url)`. The bare `http.get` of ComputerCraft goes to the real
internet and never sees this network. The example: house A and house B each have a home router on the street cable of
one provider's access router. House B runs `webd` on a computer and has the name `bob.craft`.

| Step | What happens | Blocks passed | What can stop it |
|---|---|---|---|
| 1. Address of A | Long before, the computer asked for an address by DHCP (see below) and got `192.168.1.x`, a gateway (the home router) and a DNS server. | NIC, cable or switch, home router | No router, or DHCP off: `no_address`. Approval on: `not_approved`. |
| 2. Look up the name | The DNS library sends a question (a datagram to port 53) for `bob.craft`. With no Registry Node in the house, the home router is the DNS server and passes the question to the DNS server its provider gave it, normally the registry at `10.255.0.53`. | home router, access router, Registry Node | No Registry Node reachable: the name fails, a numeric address still works. Name not registered or no `A` record: `not_found`. |
| 3. Answer | The registry returns B's public address (an address on the provider's network). The computer caches it for the record's time to live. | the same, backwards | |
| 4. Open a stream | The computer opens a connection to port 80. The packet goes to its gateway. | NIC, cable, home router | |
| 5. Translation out | The home router replaces the private source address with its outside address and remembers the pair (NAT). | home router | Table full: `nat_full`. |
| 6. Provider | The access router receives it over the street cable. It applies its firewall, any block list, and, the record of the house or device: its service, or the router's rule for devices without one. | access router | `firewall`, `restricted`, `suspended`, `queue_full`. |
| 7. Into house B | The access router sends it to B's outside address. | access router | |
| 8. Port forward | B's home router lets it in only if a port forward for stream port 80 points at the web server (or the connection was opened from inside). It rewrites the destination to `192.168.1.x`. | home router B | No forward: dropped with no answer, the caller gets `timeout`. |
| 9. Server | The packet reaches the computer's interface. `webd` must be listening on port 80. | switch, NIC B, computer B | Computer off or chunk unloaded: `host_down`. Nothing listening: `refused`. |
| 10. Answer | The page travels back through the same blocks. The HTTP library reads it and closes the connection. | all of the above | Default deadline 15 s for the whole request, 5 redirects. |

Every router hop takes 1 ms of simulated time, each radio leg (card to base, or tower to tower) adds 10 ms, a
backbone link adds 20 ms (130 ms more while capacity is shared, `limits.backboneExtraUs`). A packet survives 32 router hops
(`limits.ttl`). A packet which visits a router twice is dropped (`loop`). Delivery happens on the server tick, so
a request takes a few ticks at least.

`https://` adds one thing: the server must prove it holds a certificate signed by the key which registered
`bob.craft`, or the library refuses to talk (`untrusted`). See section 7.

## 3. Blocks

Common to every device block (not cables, not the signal lamp unless said):

- Right click with an empty hand opens its screen. Sneak and click with an item places the item instead.
- A dye gives it an accent colour; shears remove it. Needs the right to manage it (section 7). Uses one dye, or one
  point of shears durability. Programs: `set({ accent = rgb })`, `false` for none; `info().accent`.
- It can be given a name of its own (see "Names of devices" below).
- A wrench (any item in the tag `trunkline:wrenches`; Trunkline has no wrench of its own) turns it. Sneak with a
  wrench picks it up with its settings.
- Its front faces the player who placed it. Hardness 2.5. Mining needs a pickaxe.
- It shows a light:

| Light | Looks | Meaning |
|---|---|---|
| off | dark | nothing to do, or not connected |
| setup | blue, slow blink | something still has to be set up |
| idle | green, steady | working |
| busy | amber, flicker | traffic in the last few seconds |
| fault | red, double blink | broken |

  Lights are checked once a second in loaded chunks. Busy is held for 3 checks. A missing address turns into a
  fault after 100 ticks.

- Comparator: off 0, setup 4, idle or busy 8, fault 15. Phone, fax and locker differ. The signal lamp, tower mast
  and cables give nothing.
- Each device is a ComputerCraft peripheral (a block a computer controls from Lua) from any side and through a
  wired modem. A computer beside a device gets only the peripheral. It gets network access only through a Network
  Interface or a radio.
- Shared Lua methods (all except the signal lamp and the card upgrade): `info`, `set`, `unlock(password)`,
  `diagnose`, `factoryReset`, `access`, `requestAccess`, `removeAccess`. `info` answers all facts and settings in
  one table; `set` takes settings by the same names, all or none. Only a router takes requests for rights.
  Failures return `nil, code, message`.
- Screens have a last page, **Facts**: what the block does, its exact limits read from the running server, what each
  light means with the current one marked, what the comparator gives and the peripheral name. A device with a
  password refuses it until the password is typed. The signal lamp, mast and cables have no screen.

### Names of devices

- Router, switch, access point, tower, backbone terminal, network interface, registry node,
  server rack, cable tap, network relay, signal lamp, desk phone, fax machine and pickup locker can each have one
  name: at most 32 characters, no control characters or formatting codes. An empty name removes it. Cables and
  masts have none.
- Set it on the device's screen (router, switch, tap, relay: the Rename button on Settings; access point, tower,
  backbone, interface, registry: "Name of this device" on Settings; server rack: Advanced; locker: Password page; desk phone: the pencil on "This phone"; fax: the pencil on Setup), by placing a
  block whose item was named on an anvil (cut to 32), or from Lua with `set({ name = })` on every
  device peripheral, the signal lamp included; `info().name` reads it.
- Setting a name needs `unlock` (so a password must be set), like the colour. A server rack and a signal lamp need
  none; a locker needs attached control on instead. Reading it needs `unlock` only when the device has a password.
- The name shows in the screen title, in device and waiting lists, in neighbouring routers and in the analyzer. A
  name a router's owner gave a device wins over the device's own; the device's own wins over the computer's label.
  In Lua, a waiting row of `devices({ only = "waiting" })` uses the device's own name where it has no other.
- It stays with the block when mined and placed again. A device with a password gives its name only to whoever has
  typed it. A wrench reset removes it.

A small **padlock lamp** is lit on a router or switch with a password or with "New devices wait for approval" on,
on an access point with a Wi-Fi password, and on a tower whose channel needs a password to join.

### Copper cable, fibre cable, patch cable

| | Copper | Fibre | Patch |
|---|---|---|---|
| Longest run | 64 blocks (`limits.copperRun`) | 1024 (`limits.fiberRun`) | same as copper |
| Recipe gives | 8 | 6 | 4 (from 1 copper cable and string) |
| Shape | block-like | block-like | thin, on floor, wall or ceiling, no collision, can be waterlogged |

A cable has no screen, light or settings. Patch cable is copper in every respect. Speed is set by the routers and
switches at the ends (below), not by the cable alone.

**Colours.** Any of the 16 dyes, right-clicked on a cable, colours its jacket; shears take the colour off (one
durability).

- Two cables of different colours do not connect. An uncoloured cable connects to every colour, so one uncoloured
  piece touching two colours joins them. Devices accept every colour.
- One dye colours one block. Sneak and dye colours the connected run which has the clicked block's colour and
  medium (copper and patch count as one), nearest first, up to 64 blocks, one dye for every 8 blocks begun. With
  fewer dyes in hand only 8 times that many are coloured. Creative pays nothing.
- A cable placed by clicking the side of a coloured cable takes its colour. The cable spool lays in the colour of
  the cable it starts at.
- A dyed cable drops the plain item. Anyone who may build there may dye it.
- The Network Analyzer used on a cable names the colour, as does the action bar when dyeing.

### Network Interface

- For: giving one computer a wired connection, `eth0`, `eth1` and so on.
- Connect: place against a computer (or reach it by wired modem); cable or a device on another side.
- To work: a router with DHCP on that segment, or a fixed address set with the `ip` program.
- Capacity: one computer at a time (the one attached longest). A computer may use 8 interfaces
  (`limits.maxInterfaces`). In a chunk with a working Server Rack **and no player near**, at most 8 Network
  Interfaces serve (`racks.maxInterfaces`); with a player near, every interface there serves, as without a rack.
- States: lights; `computer` (a running computer is bound). Off: no cable or no running computer. Fault: no
  address after 5 s, address conflict, or the rack limit. It never shows setup.
- Peripheral `trunkline_nic`: shared methods; `info` adds computer, interface, address.
- Does not: route, serve addresses, or give radio.

### Router

- For: joining networks, giving addresses (DHCP), translating addresses (NAT), filtering (firewall), sharing lines.
- Screen pages: Overview, Internet, Computers, Devices, Access, Settings; then, set apart, Ports, Rules, Routes,
  Customers, Traffic; last Facts. Access holds device approval, the waiting list, the password and "Lock now". The
  port dialog and the customer dialog are split into parts with tabs.
- Connect: each of its six sides is a port. What the sides do depends on its **role**, set on its screen or with
  `set({ role = })`:

| Role | Behaviour |
|---|---|
| home (a new block) | All sides except the outside one form one home network `192.168.1.0/24`. One outside (WAN) side gets an address from a provider. NAT and port forwards. |
| routed | Every side is its own network, addressed automatically `10.x.y.1/24`. Routes are shared with neighbouring routers. |
| access | As routed, and it serves the home routers cabled to it; per-customer service. |
| border | As routed, and it keeps two owners' routes apart unless both trust each other; transit rules between providers. |

- To work as home router: cable the house to any sides. The side whose cable leads to a router with the access role
  is the internet side. To hang a home router off an ordinary router instead, choose that side by hand on the
  screen's Internet page or with `set({ role = "home", wan = side })`. A side which reaches a provider is never part of the home
  network. With no internet side, all six sides are home network and nothing leaves the house.
- Numbers by tier:

| Tier | Copper per cable | Fibre per cable | Forwarding | NAT entries | Port forwards | Peers | Routes per peer |
|---|---|---|---|---|---|---|---|
| basic (new block) | 16 KiB/s | 256 KiB/s | 64 KiB/s | 64 | 16 | 2 | 32 |
| advanced | 64 | 256 | 256 | 256 | 32 | 4 | 64 |
| enterprise | 64 | 1024 | 1024 | 1024 | 64 | 16 | 256 |
| carrier | 64 | 4096 | 4096 | 4096 | 64 | 32 | 1024 |

  A cable between a basic router and a computer carries
  16 KiB/s: this is the usual reason a new network feels slow. These rates apply while capacity is shared
  (`limits.sharedCapacity`, on by default).
- Also: 64 firewall rules, 32 static routes, 1024 records (256 reserved addresses), 240 addresses given per port
  (`limits.maxLeases`).
- States: lights; tier; `links` (connected sides, at most 4 lamps); `secured` (a password is set). Fault: two
  things with one address, or a cabled side with DHCP off while a device there waits for an address. Setup: a
  cabled side has no address, or every cabled side is disabled.
- Upgrade items raise the tier. Never downgrades.
- Peripheral `trunkline_router`:
  - Facts and settings: `info`, `set`, `unlock`, `diagnose`, `factoryReset`, `access`, `requestAccess`,
    `removeAccess`.
  - Ports and use: `ports`, `setPort`, `history`.
  - Devices and customers, one record each: `devices`, `device`, `setDevice`, `receipt`.
  - Rules and routes: `rules`, `setRules`, `routes`, `setRoute`, `replaceRoutes`.
  - Between providers: `neighbours`, `setNeighbour`.
  - Device approval: `set({ approval = true })`, `devices({ only = "waiting" })`, `setDevice(id, { approved = true })`.
- Does not: provide Wi-Fi, run a web server, charge money, or forward broadcasts.

### Switch

- For: putting everything on its sides into one network.
- To work: nothing. It assigns no addresses.
- Tier changes only the cable speeds (table above). Upgradeable.
- States: lights (off, idle, busy); tier; `links` by number of devices on the segment (none; 1-2; 3-5; 6-9; 10+);
  `secured`.
- Peripheral `trunkline_switch`: shared methods, `ports`, `devices`, `device`, `setDevice(id, {approved=, name=})`;
  `set({ approval = true })` switches approval on. A device which waits comes as `trunkline_device`.
- Does not: separate its sides, or filter anything except unapproved devices when approval is on.

### Registry Node

- For: the name service of the world. Every Registry Node serves the same single registry.
- Connect: cable it to a router's network. It answers on the address `10.255.0.53`, to which routers announce a
  route.
- Right click with a diamond (`registry.creditItem`; empty turns this off), not sneaking: buys one public
  address credit, used by providers.
- States: setup while no router is reachable or no domain is registered.
- Peripheral `trunkline_registry`: shared, `providers`, `names`; `info` adds the domain count and the endings.
- Does not: host files or web sites. It stores names, keys and records.

### Server Rack

- For: keeping its chunk ticking with no player near, so that the computers in it keep running.
- To work: place it. No cable.
- Limits: 2 per player (`racks.maxPerPlayer`), 16 per server (`racks.maxGlobal`), 1 working per chunk, oldest
  wins; `racks.enabled`, `racks.dimensions`, `racks.offlineExpiryHours` (0, never).
- States: lights; `load` = running computers on Network Interfaces in the chunk (0; 1; 2-3; 4-7; 8+). Fault: over
  a limit, a second rack in the chunk, or a forbidden dimension. Dark: racks off or expired.
- Peripheral `trunkline_rack`: shared except `factoryReset`; `info` adds what the screen counts.
- Does not: keep the rest of your network's chunks loaded (the network itself does not need it, section 8), or
  press a computer's power button.

### Access Point

- For: Wi-Fi onto the cabled network, range 24 blocks (`limits.apRange`).
- Connect: cable or adjoin to a switch or router. Mount on floor, wall or ceiling; on the floor it turns to face
  you.
- To work: it starts open, with a name like `net-1a2f`. Set name, key (up to 64 characters) and the carrier
  domain it announces to phones.
- Speed: 32 KiB/s shared by everyone on it (`limits.radioSharedBytes`).
- States: lights; setup while no router is reachable; `secured` (has a key); `clients` (none; 1-3; 4 or more).
- Peripheral `trunkline_access_point`: shared methods, `devices`, `device`, `setDevice(id, {blocked=, name=})`,
  `history`, `subscribers`, `carriers`, `setCarrier(name, changes|false)`. Name, key, announced carrier and
  `joining` (key or carriers) are set with `set`. A carrier's lease has the fields of a router's customer record.
  Events `trunkline_device` and `trunkline_link_alert`. 16 carriers per base (`network.leasesPerBase`).
- Does not: route or hand out addresses.

### Radio Tower and Tower Mast

- For: wide-area radio, range 128 blocks (`limits.towerRange`) plus 64 (`limits.mastRange`) per mast stacked
  directly on top, up to 16 masts (`limits.maxMasts`): 1152 blocks at most.
- Two towers with the same channel and key, within the smaller of their ranges, link to each other with no cable.
  A new tower's channel is made from the owner's id, so one owner's towers link by themselves.
- States and peripheral (`trunkline_tower`): as the access point, with `channel` in place of the network name.
- Using a mast item on a tower places the mast. A mast has no screen or settings; only the top one carries
  the antennas, the dish and the red lamp. A tower without masts has none of them.
- Upgrade items do not apply.

### Backbone Terminal

- For: a link between exactly two terminals at any distance, also across dimensions.
- To work: cable both; sneak and use the Network Analyzer on one, then on the other. You must be allowed to manage
  both. Sneak and use in the air cancels the selection.
- Speed: 64 KiB/s each way (`limits.backboneSharedBytes`); 256 KiB/s only when **both** ends are upgraded to
  enterprise (`limits.backboneFastBytes`). Traffic between dimensions is further limited to 16384 bytes a tick
  per owner and 65536 per world (`network.crossBytesPerTick`, `network.crossWorldBytesPerTick`).
- `network.backbone`: `limited` (the default: only between dimensions, within the budgets above) or `off`.
  `limits.backboneEnabled=false` also turns it off.
- States: `link` (alone, paired, up). Setup: cabled and unpaired. Fault: partner gone.
- Peripheral `trunkline_backbone`: shared methods, `terminals`, `pair`, `unpair`.

### Customer lines

- A home router whose internet side is cabled to a router with the access role is one customer: its own device id.
  It finds that side by itself; a side chosen by hand wins. Several houses may share one provider cable.
- Address and record follow the router, also when it is picked up and placed again. The provider gives service to it
  and blocks it on its access router: in a program (`setDevice`), or on the **Customers** page, where a house opens
  like a phone or device (name, address, usage, data, speed and end, block or restore). A block also covers the
  customer's other home routers there.
- One provider on a cable: the access router which was there first. A later one of another owner serves nobody there
  and its page says that the cable already has a provider. The home router's Internet page names the provider and
  its owner.
- Cables belong to whoever placed them; with "Only the owner can remove it" on at a device of theirs, the cables
  joined to it are theirs alone ([SECURITY.md](SECURITY.md#protected-cables)).
- Two routers giving out addresses on one network are warned about on both routers' pages, by the analyzer and by
  `info().warnings`; the warning goes away by itself.
- The router's Internet page shows: No line, Waiting for the provider, Restricted or Connected. A program reads the
  same in `info().uplink`.
- **Managed router**: the owner of a home router switches "Managed by provider" on (Access page, or `set({ managed = true, homePassword = })`)
  and sets a home password for the customer. See the table in section 7.

### Desk Phone

- For: a telephone block with its own number. Details in section 6.
- Placing: used on the top of a block it stands and faces you; used on the side of a block it hangs on that wall,
  facing away from it. A wall phone does not fall when the wall goes; a wrench turns it to the next side which has
  a wall. Both work the same.
- Connect: cable on any free side (a wall phone also from the wall side); it gets an address by DHCP.
- States: lights (setup, only when cabled: no number; fault: address conflict, no address after 5 s, exchange
  unreachable or refusing); `call` (idle, ringing, active; the handset is off the cradle while active); `notice`
  (a missed call since the screen was last opened).
- Redstone: weak power 15 on all sides while ringing, nothing otherwise; light level 10 while ringing. Comparator: 15 ringing, 10 in a call, 5
  missed call, 0 idle.
- Peripheral `trunkline_phone`: shared methods, `calls`, `dial`, `hold`, `hangup`, `signUp`,
  `recents`; the number is `registration` in `info` and `set`. A program cannot answer a call.
- Does not: send or receive texts, record voicemail, or keep its list of recent calls over a restart.

### Fax Machine

- For: sending and printing text pages between numbers.
- Slots: a document, paper, ink (any dye), six output slots. Hoppers insert from top and sides and take from the
  bottom.
- Prints one page a second, using 1 paper and 1 dye; each printed page fills one output slot.
- States: `paper` (blank paper loaded), `tray` (a page waits). Lights: red only while a received fax waits to be
  printed and there is no paper, no ink or no free output slot, or for an address problem as on the desk phone;
  blue when cabled with no number. Comparator: pages waiting, at most 15. It gives no redstone power.
- Peripheral `trunkline_fax`: shared methods, `send`, `sendStatus`, `sent`, `inbox`, `read`, `ack`, `print`,
  `delete`, `block`, `unblock`, `blocked`, `contacts`, `saveContact`, `deleteContact`, `sendDocument`, `signUp`.
  The number (`registration`), `autoPrint` and `knownOnly` are set with `set`.

### Locker

- For: handing items to people by 4-digit code.
- Six compartments of 9 stacks each. Hoppers cannot touch it. Comparator: 2 for each compartment in use (0-12).
- Only the owner, an operator or a creative player can mine or wrench it. Explosions, withers, dragons and Create
  cannot move or break it (blast resistance 1200).
- Peripheral `trunkline_locker` (after the owner switches on attached control): `slots`, `setCode`, `clearCode`,
  `keepCode`, `find`, `load`, event `trunkline_locker`. Details in section 6.

### Cable Tap

- For: copying the packets which pass its stretch of cable to a computer, for watching and debugging.
- Connect: cable it (or stand it against a device); put a computer beside it, or use its screen.
- Peripheral `trunkline_tap`: `start(filter)`, `stop()`, `read()`, shared methods (`info` has the
  counts), event `trunkline_tap`.
- States: busy while copying. `tap.enabled=false` on the server: blue and copies nothing.
- Does not: change, delay or block traffic, or read encrypted contents. Details in section 6.

### Network Relay

- For: reading and driving redstone on its six sides, from a computer beside it or from far away.
- Sides are named from its front: top, bottom, front, back, left, right. Output strength 0 to 15, kept over a
  restart. Turning the block with a wrench turns the outputs with it, so "back" stays "back". It is the only
  Trunkline block besides a ringing phone which powers redstone.
- It reads and drives redstone only while its chunk is loaded. It answers on the network only once that chunk has
  been loaded; unloaded, it replies with the code `unloaded`.
- States: `powered` (some output above 0). Its comparator reads its light, not its outputs.
- Peripheral `trunkline_relay`: `getInput`, `getOutput`, `setOutput`, `getInputs`, event `trunkline_relay`.
  Details in section 6.

### Signal Lamp

- For: a lamp on a floor, wall or ceiling.
- Untouched, it copies the light of the device it is fixed to: setup blinks, idle is steady, busy pulses, fault
  alarms.
- Owner or operator: dye sets its colour (uses the dye), empty hand cycles off, steady, blink, pulse, alarm,
  shears return it to copying. A password does not apply.
- Light level 12 unless off. No redstone, no comparator, no screen, not a network node.
- Peripheral `trunkline_lamp`: `info`, `set({ name =, rgb =, pattern = })`, `clear`. **Any computer beside
  it can use these; there is no permission check.**

## 4. Items

| Item | What it does | Recipe in short |
|---|---|---|
| Network Analyzer | Use on a device: diagnosis. In the air: list radio networks in reach. Sneak-use: pair backbone terminals. | iron, glass pane, redstone, copper cable |
| Wireless Network Card | Pocket and turtle upgrade giving `wlan0` and peripheral `trunkline_nic` (`info`, `diagnose`). Part of the cellphone. | ender pearl, gold nuggets, redstone, iron, copper cable |
| Handset | Crafting part of the phone and fax. Nothing else. | iron, redstone, note block |
| Cellphone | A telephone, browser and app holder. No computer needed. No battery. | iron, glass pane, wireless card, redstone |
| SIM Card | Holds a number and its login, moves between phones. | paper, gold nugget, redstone |
| Fax Page | A printed page. Comes only from a fax; copy it by crafting with paper and dye. | printed |
| Advanced / Enterprise / Carrier Router Upgrade | Use on a router or switch to raise its tier; the backbone takes enterprise only. Consumed. | gold, redstone, comparator / diamond, redstone blocks / diamond, netherite, echo shards |
| Cable Spool | Click a device or cable, then points along a route: lays fibre from your inventory, at most 64 per click. Stops at obstacles, water, protected and unloaded places. Sneak-use in air cancels. | iron around a stick |

A configured block which you pick up drops as an item carrying a pointer to its stored settings (section 8).
Crafting such an item alone in the grid clears it, and returns a router upgrade it held. This is refused while it
holds items or faxes.

## 5. Addresses, routers, names, service, radio, backbone

### Addresses and DHCP

An address is four numbers. A **prefix** such as `10.0.3.0/24` is a block of 256 addresses. **DHCP** is how a
computer asks the router for one.

| Network | Router address | Handed out | Lease |
|---|---|---|---|
| home router, inside | `192.168.1.1/24` | `.10` to `.199` | 1 hour (`limits.dhcpLeaseTicks` 72000) |
| other router side | `10.x.y.1/24`, chosen automatically when cabled | `.10` to `.250` | 1 hour |

- The range `10.255.0.0/16` is reserved. A prefix set by hand must be /22 or smaller to be announced to other
  routers, and nobody else may hold an overlapping one; an owner may hold 64.
- With several DHCP routers on one segment each answers; up to 64 devices can have reserved addresses per router.
- Leases renew by themselves and are saved over restarts.
- DNS given out: the registry, except that a home router with no Registry Node inside the house gives its own
  address and relays questions upward.
- Fixed addresses: the `ip` program on a computer.

### NAT and port forwarding

**NAT** (address translation) lets many private home addresses share one outside address. Only home routers do it.

- Outgoing traffic creates an entry. Replies from the same far end are let back in.
- Unused entries expire after 60 s (datagrams), 300 s (streams), 10 s (pings). A closed stream's entry goes about
  5 s after both sides finish. A full table gives up an idle entry, else `nat_full`.
- A **port forward** says "what arrives on outside port N goes to this inside computer and port". Only the router's
  owner makes them (screen, or `setRules({ forwards = })`). Limit 16 on a basic router. Forwards are saved; entries are not.
- Anything else arriving from outside is dropped without an answer (the sender sees a timeout). The router itself
  answers ping on its outside address.
- A computer inside may use the house's own outside address; the router turns the traffic round.

### Firewall, names of devices, blocking

A router keeps up to 64 ordered rules (protocol, source, destination, port, allow or deny). The first match wins;
**no match means allow**. Replies to allowed conversations pass. Rules apply to traffic the router forwards.
A blocked device (64 per router) gets nothing through that router. At an access router, a blocked home router takes
its owner's other home routers with it.

### Routing between routers and providers

A **route** says which neighbour to hand traffic to for a prefix.

- Routers on the same segment learn each other's networks by themselves, with no password and no setup. A stranger
  who cables a router to yours will be reachable and able to reach your networks, unless your firewall, approval
  or block list stops it. Home routers are the exception: they neither learn nor announce.
- A prefix is announced only if its router's owner holds it and no other owner holds an overlapping one, or both
  routers trust each other.
- A router with the border role exchanges nothing with another owner's router unless both trust each other; then
  the two exchange peer routes (`setNeighbour`, `replaceRoutes`, rules up to 64, 24 hour life).
- **Transit** is one router carrying another's traffic under an agreement (rate, allowance, end date).
- Choice of path: lowest cost (each hop counts 1, plus any preference an owner set), then fewest hops, then
  lowest delay. A way which needs an agreement nobody made is used only if there is no other.
- Static routes: up to 32 per router.
- Public addresses come from `20.0.0.0/8`. Anyone can register a provider (3 per player, 256 per world, 1024
  addresses per player) and request blocks, paid for with credits bought at a Registry Node.

### Names and the registry

- Names end in `.craft`, `.net` or `.mc` (`registry.tlds`; `registry.allowNewTlds` false). Labels are lower-case
  letters, digits and hyphens.
- Registration is by the `domain` program. The computer makes a signing key; whoever holds the key owns the name.
  Copy the key file in `/.trunkline/keys` somewhere safe.
- A name is leased for 90 days of server running time (`registry.leaseDays`; 0 never), with 7 days' grace. A
  computer holding the key renews it when it boots and while its services run, once less than a third is left.
- Quotas: 8 per key, 16 per computer, 32 per player, 4096 per world (`registry.quotaPerOwner`,
  `quotaPerComputer`, `quotaPerPlayer`, `maxDomains`). Up to 4 helper keys (`registry.delegatesMax`) may renew or
  edit records.
- Records: `A` (address), `CNAME` (alias), `NS` (ask another name server, which `dnsd` can be; the
  registry only refers, and whoever is looking asks that server itself), `MX` (mail), `SRV`
  (service and port), `TXT`. 32 KiB per domain.
- Registering costs nothing. There are no prices for names.

### Service

One record for each device, on any router. A house is its home router; a phone or a single device is its own.

| | |
|---|---|
| Sets | speed down and up (at least 1000 B/s), data left, end time, and which of data, voice, text |
| Devices without service | open router: let through (and counted). Closed router: only free addresses (16), DHCP, registry and a `https://` sign-up page: `restricted` |
| With service | it holds, also on an open router and on the provider's own ports; used up or ended is like closed |

Only traffic between networks counts. A network's own `dnsd` is a device like any other: without service it cannot
ask name servers on other networks of a closed router, so delegated names fail through it (its log says so). The
access router's owner's own computers need no service. **The mod takes no money**: a program or the owner gives
service, and how payment happens is up to players.

### Wi-Fi and cell signal

The rule is one distance check: the straight line in blocks from the base to the device, in all three directions,
must be no more than the base's range, in the same dimension. Walls, ground, water and weather change nothing.
The device uses the nearest base whose network it chose (or the nearest open one), with a matching key, which
accepts it. Moving simply switches to another base. A phone shows 4 bars, one per quarter of the range.

| Base | Range |
|---|---|
| Access Point | 24 |
| Tower with no mast | 128 |
| Tower with n masts | 128 + 64 x n, n up to 16 |

A base may admit by **key** (a password) or by **carrier** (passes it sold to devices or SIMs; a pass admits for
at most 72 h).

### The backbone

A pair of Backbone Terminals acts as one long cable with its own speed limit and delay (section 3). It joins
segments, so it does not itself route. Put a router at each end if the two places should be separate networks.

## 6. Phones, fax, lockers, relay, tap, lamp

### Numbers and exchanges

A number is 1 to 32 characters of `0-9 A-Z a-z * # + . _ -`. **The mod assigns no numbers**: you type one, or an
exchange gives you one. You can dial:

- `number`: at your exchange, or a phone nearby;
- `number@domain`: at that domain's exchange;
- `ip:10.0.1.20` or `ip:10.0.1.20:5060`: straight to an address.

An **exchange** is a telephone company: a program (`pbxd`, in `examples/exchange/`) running on a player's computer
with a fixed address and a DNS record for the domain. It registers phones, directs calls (it never carries the
audio), holds texts, forwards, and sells nothing by itself. To run one: copy `examples/exchange/` to
`/pkg/exchange` on the computer, `pbxd.lua init acme.craft`, `pbxd.lua add 100`,
`service enable pbxd /pkg/exchange/pbxd.lua`; its README has the DNS record. `netsetup` does not install it.

What works with no exchange anywhere:

| Works | Does not work |
|---|---|
| Calls by `ip:` address between any two phones which can reach each other | "Get a number" and sign-up |
| Calls by bare number to a phone nearby: same segment, or another side of the same non-home router | Bare numbers further away |
| Cellphone texts the same way | Texts to a phone which is off, forwarding, groups and queues |
| | The verified check mark; computer phones sending texts |
| | Fax by bare number (use `number@domain` or `ip:`) |

Two nearby phones with one number: dial by `ip:`. A phone with an exchange set sends bare numbers only to it.

Exchange limits (in `pbxd`, not the jar): sign-up off until the operator turns it on, range 1000 to 1999, 2 per
address; stored texts 50 per number and 400 in all, kept 7 days; rings 20 s by default (5 to 45).

### A call

1. You dial. A phone holds at most 2 calls of its own, the second only while the first is on hold.
2. With an exchange, the phone asks it and is redirected, then invites the other phone directly.
3. It rings. Unanswered after 45 s (the exchange may shorten this to as little as 5 s) it is a missed call.
4. Answer, decline or busy. Once answered, the phones keep checking each other; 15 s of silence ends the call.
5. More than 6 rings a minute from one address get "busy".

Also: call waiting, hold and swap, transfer (the far party must accept; offer lasts 30 s), conference (the host
and up to 7 others, ends when the host leaves), group pickup (`*8` and the number, if the exchange allows), an
exchange's call time limit.

### Voice

Audio needs the **Simple Voice Chat** mod on the server and both players. Without it everything else works and
calls are silent. In the ear the voice is heard at any distance; if the two players are already in normal voice
range no copy is sent. Speakerphone plays the other side for players within 12 blocks. A microphone opens only
after that player's own click. One player is on one phone at a time. While capacity is shared a call reserves
4096 bytes a second each way (`limits.callBytes`); a crowded link marks the call congested but does not mute it.

### Desk phone, cellphone, computer phone

| | Desk Phone | Cellphone | Computer (`phone` program) |
|---|---|---|---|
| Network | cable | Wi-Fi or tower | cable or radio |
| Runs when | loaded | a living, online player carries it (10 s grace in creative) | the program runs |
| Answer | any player at the block, within 8, unless locked | the holder | pocket computer holder, by a chat prompt |
| Texts | no | yes | only through an exchange |
| Missed call, walking away | 8 blocks: mic closes, call parked 30 s, then ends | - | - |

At most 4 running cellphones per player and 2000 phones per world. A ringing cellphone is heard by players about
16 blocks around; texts and notices make a short ping; in silent mode only the holder gets a buzz.

### The cellphone and its apps

On its own a cellphone has these; anything more is a website installed as an app.

| On the phone | Needs |
|---|---|
| Keypad (calls, 50 recent) and Contacts (100) | an address; an exchange for numbers which are not nearby |
| Texts (200 kept) | the same. 500 **bytes** per text, fewer characters for non-ASCII; 60 received a minute per sender |
| Web (6 tabs, 50 bookmarks) | a network, DNS and a web server |
| Apps (installed from secure sites: notices, and calls, texts and contacts with your permission) | sites with certificates |
| Settings | - |

A web form may ask for location, signal or held item. Nothing is read until you press that field's button; you see
the value and the site, and it is sent only if you agree. A browser on a computer lets anybody type such a value,
so a site must not treat it as proof.

**All of a phone's data is stored in the world under an id on the item. Whoever picks up your phone reads your
texts and contacts and is signed in where you were.** The phone's PIN (4 to 8 digits) guards only confirmations a
site asks for.

Web app notices are fetched every 600 s (`web.noticePollSeconds`, at least 30); 32 kept per phone
(`web.maxNoticesPerPhone`), 16 apps (`web.maxAppsPerPhone`), 8192 per world.

Forwarding is done by the exchange. A blocked number (50) gets "unavailable" for calls; its texts are accepted and thrown away, and the sender sees
"delivered".

**Caller ID** shows what the caller claims. A check mark appears only when the caller's exchange signed it with its
domain key.

### SIM cards

A SIM holds number, domain, exchange, account, password and any carrier pass, stored in the world under the card.
Contacts, texts and apps stay on the phone. A written SIM's number overrides the phone's.

Ways to fill one: a computer beside a disk drive (`sim write`); an activation code from an exchange typed with a
blank SIM inserted; moving the phone's own number onto a blank SIM; signing up while a SIM is in. Any computer can
write any login onto a card; the exchange refuses wrong ones. Whoever finds a lost SIM can use it until the
exchange changes the login. 2000 SIMs per world (`network.simsMax`).

### Fax

- What can be sent: a fax page, a written book, a printout from a ComputerCraft printer, or typed text. No
  pictures. The original is kept.
- Limits: 16 pages, 8 KiB per page, title 64; typed on a phone 4000 characters. Too big is refused, not cut.
- Numbers: a fax has its own number, typed or from an exchange, and is dialled like a phone's. With no exchange a
  bare number reaches a machine on the same network or on another side of the same router (not a home router); if
  several there have that number, use `ip:address`.
- Both ends must be reachable at that moment. There is no stored delivery. 4 sends at once.
- A machine keeps 20 sent entries, 32 contacts and 32 blocked numbers.
- Inbox: 16 (the oldest printed make room). A cellphone takes no faxes: its number refuses them.
- Rates: 6 sends a minute, and as many new faxes a minute accepted from one source address (both
  `fax.sendPerMinute`); 4 arrivals a second per world (`fax.arrivalsPerSecondWorld`). Stored text: 256 KiB per
  book, 8192 KiB per world, 1024 books.

### Lockers

At the keypad (within 8 blocks, anyone):

- A normal code opens its compartment for taking only, and is freed once emptied.
- A **kept** code also lets the visitor put items in.
- 5 wrong codes in 60 s lock the keypad for 60 s for **everybody** (owner and operators excepted), so one person can
  lock out all visitors. The lockout is forgotten on restart.

The owner page sets or randomises codes, keeps them, frees empty compartments, loads items, sets up the Wi-Fi it
may use, and may have its own password (1 to 128 bytes). Listing compartments never returns codes; `setCode`
returns the one it just made.

Over the network: cable or Wi-Fi, port 5075, a 24-character key shown only when the owner presses **Show key**.
`require("trunkline.locker").open(address, key)`. Operations: list, find a code, set, clear, keep. Items cannot be
moved over the network. Network use needs only the key, not the "attached control" switch.

### Network relay

- From a computer beside it: the owner must first switch **attached control** on (off by default), and with a
  password set the computer must `unlock` too.
- From elsewhere: cable it, it takes an address, show its key on the screen, then
  `require("trunkline.relay").open(address, key)` gives `status`, `input`, `output`. Port 5091, message at most 512
  bytes. **The key alone is enough**: neither attached control nor the device password is needed.
- Limits on wrong attempts: 5 bad proofs a minute, 30 hellos in 10 s.
- A wrench turn moves the outputs with the block; the names front, back, left and right keep their powers.
- Needs its chunk loaded: see section 8.

### Cable tap

- Sees all packets on the cable run it touches, or through a device it stands against, **whoever they belong
  to**. No permission from those people is needed. Contents are readable unless encrypted (`https://` and other
  secure streams stay unreadable).
- A tap reads nothing on a run of cable which holds another player's protected cable.
- A switch or router with approval on hides what is behind it until the tap is approved there. A tap on a network
  of a router which holds it back copies nothing from that network.
- `start{proto=, host=, port=}` with proto `datagram`, `stream`, `icmp` or `dhcp` (`udp`, `tcp` accepted).
- Queue 256 packets or 256 KiB, then drops and counts; 64 packets a tick.
- From a computer, `start` and `stop` need `unlock`, which works only on a tap with a password. Set one first, or
  start it from the screen.

### Signal lamp

See section 3. It is display only.

## 7. Security and ownership

### Who is who

- **Owner**: the player who placed the block. Picking it up and placing it elsewhere keeps the original owner.
- **Operator**: permission level 2.
- With no password: owner and operators change things; others see a reduced, read-only view. A block with no owner
  is for operators.
- **With a password, everyone, owner and operators too, must type it** before the screen shows anything, and whoever
  types it gets full management until they log out or it changes, or they press "Lock now". At the screen each
  player has 5 wrong tries a minute per device and 30 across all devices. From computers (`unlock`), each computer
  has 5 tries a minute, and one device takes at most 30 wrong tries a minute from all computers together.
- **Lockers.** Using a locker opens the keypad for everybody, the owner too; a Manage button there (for the owner and
  operators, and on a locker with an owner-page password for anyone) leads to the owner page, asking for that password
  first if there is one.
- `/trunkline password clear <pos>` by owner or operator removes it without knowing it.
- **Where a password is set.** On the block's own screen, except the fax machine: it takes
  one only from `/trunkline password set <pos>`. A server rack, a signal lamp, a mast and cables cannot have one.

### Levels on a router

The server decides for every way in. **Anything not listed needs MANAGE** (the device password; with none, the owner
or an operator; for programs also the rights the owner gave).

| Level | How | What it gives |
|---|---|---|
| none | nothing typed | the password prompt; a bare `info`, `unlock`, `requestAccess`, `access` |
| HOME | the home password of a managed router, at the screen or with `unlock` | name devices, approve or refuse them, home address range and DHCP, port forwards, firewall rules, the home side's ports, its own connection and usage, change the home password |
| MANAGE | the device password, or the owner | everything: role, internet side, tier, service, provider DNS, trust, routes, transit, computer rights, the managed switch, the device password, reset, dye, upgrades, analyzer, diagnose |

Removing a block is apart from the levels: a device with "Only the owner can remove it" on (always on for a managed
router) is broken, wrenched, moved, reset or blown up only by its owner, operators and creative mode. The full table
is in [SECURITY.md](SECURITY.md).

### What each protection covers

| Protection | Protects | Does not protect |
|---|---|---|
| Device password | the screen, configuration from Lua (reads too), analyzer report, diagnose, dye, upgrades, wrench reset | **mining or wrench pick-up** (anyone may take the block, except a locker or a protected device); the network traffic itself; using a desk phone or collecting a fax; a signal lamp |
| Unlock from a computer | 5 tries a minute per computer, 30 wrong a minute per device; lasts until that computer stops | |
| Device approval (routers, switches; off by default) | a new device gets no address and nothing through until approved. Switching it on approves what is connected. 256 approved, 32 waiting | cables, switches, access points and towers themselves; traffic which does not pass that switch or router |
| Locker keypad code | that compartment | the lockout is shared by all visitors |
| Locker password | the owner page | the keypad |
| Locker or relay key | network control | anyone holding the key has it; there is no per-user key |
| Wi-Fi key | joining that radio | people on the wired side |
| Firewall and block list | what the router forwards | traffic inside one segment |
| NAT | unasked connections into a home | traffic inside the home |
| TLS (`https://`, secure streams) | contents and the server's identity | who is talking to whom (a tap still sees addresses, ports, sizes); plain `http://`, datagrams and ordinary streams |
| Signed caller ID | that the caller's exchange vouches for the number | that the person is who you think |

**TLS** (encryption with proof of identity): a site's certificate is signed by the key which registered its
domain, lasts at most 30 days, and is renewed by the computer. The connection is refused without it; there is no
"continue anyway". A padlock proves the domain only. A computer may choose to trust an **authority** which adds a
business name; none is trusted at first.

### A stranger on a network with nothing set

They can: cable to your wire and get an address; see other traffic with a tap; reach every computer and program on
the segment; join an open access point; add a router which routes into your networks; pick up your blocks (except
lockers), subject to claim-protection mods. They cannot change your devices' settings (not the owner) or read
`https://` contents.

To close it: set passwords, turn on approval, give radios keys, use firewall rules, keep a home router between you
and others, use `https://`, and protect the blocks with a claim mod.

### Computer rights

A router owner can approve a particular computer for `lines`, `routes` or `settings` (a computer asks with
`requestAccess`, or an operator uses `/trunkline rights`). Up to 32 computers per device, 8 waiting requests.

### Commands

| Command | Who |
|---|---|
| `/trunkline status` | anyone sees their own racks; operators also the server's counters |
| `/trunkline diagnose <pos>` | operator, a manager, or anyone within 8 blocks (locked devices must be unlocked) |
| `/trunkline diagnose <pos> to <address> [port]` | owner, manager or operator |
| `/trunkline password set|clear <pos>` | owner or operator |
| `/trunkline rack list` | your own; operators see all |
| `/trunkline phone answer|confirm|decline <token>`, `hangup`, `mute on|off`, `status` | the player, for their own pocket phones |
| `rack enable|disable`, `rights`, `devices list|info|give|clear`, `stats`, `stats reset`, `stats storage` | operators |

## 8. Chunks, saving, restarts, breaking

### Unloaded chunks

A **chunk** is a 16 by 16 column of the world which the server loads only when needed. The network is stored as a
list of blocks, so **unloading removes nothing**: cables, switches, routers, routes, access points, towers and
backbone links keep carrying traffic.

| Thing | While its chunk is unloaded |
|---|---|
| Computers (and every program: web server, exchange, mail) | do not run; senders get `host_down`; their connections and unlocks are gone |
| Server Rack chunk | stays loaded, so its computers run |
| Lockers | answer over the network |
| Network relay | answers "unloaded"; reads and drives no redstone |
| Cable tap | stops; resumes when loaded; unread packets are lost |
| Desk phones and fax machines | configured ones are restored after a restart without being visited |

### What a restart keeps and loses

| Kept | Lost |
|---|---|
| every block and its settings, owners, passwords, computer rights, approvals | open connections and sockets |
| DHCP leases, port forwards, routes, firewall, device records and receipts, transit | NAT entries, packets in flight |
| registry domains, providers, address credits, radio passes | computer unlocks and screen unlocks |
| lockers (codes, contents, key), relay outputs, tap running state and filter | calls, desk phone recent calls |
| phone data, SIMs, fax books, installed web apps, rack list | locker keypad lockout, tap queue and counters |

Saved in `data/trunkline.dat` (the network), `data/trunkline/` (lockers, device vault, SIMs, phones, faxes, web
apps) and in the blocks themselves. A damaged or newer network file is left untouched and networking stays off; a
missing or unreadable one falls back to the backup copy. Below 256 MB free disk (`storage.reserveMB`) new records
are refused.

### Breaking and moving

- A device with non-default settings or contents is put in a vault and drops **one item pointing to it**, even in
  creative, with the wrong tool or with tile drops off. A default one drops as an ordinary block.
- Placing that item restores settings, router records, password, rights, locker items, number, keys and the original
  owner. Leases are dropped. A backbone pair is repaired. A tap's filter and running state are not kept.
- An old copy of the item, or one placed as the wrong block, gives a blank device. So does `/clone`.
- The vault holds 4096 devices and 256 per owner (`devices.maxParked`, `maxParkedPerOwner`). When it is full,
  breaking a configured device is refused. A limit of 0 means the server keeps none: configured devices can be
  broken and lose their settings.
- Crafting it clean keeps the record 14 days for operators if someone else did it (`devices.keepClearedDays`).
- Create cannot move network devices, fax machines or lockers (data tags). Cables are not tagged.
- A wrench turn changes which side of a router faces where; a side chosen by hand stays a world direction.

## 9. Mechanism and what players build

The mod gives: links, addresses, routing, NAT, firewall, names and certificates, datagrams and streams, radio with
passes, service records, transit and peering, phone signalling and voice, fax, a locker, redstone over the network,
a tap, lamps, a browser, and Lua libraries (`net`, `dns`, `http`, `web`, `secure`, `trust`, `phone`, `sim`,
`locker`, `relay`, `mail`, `print`, `pkg`, `store`, `db`, `auth`, `ui` and more, all named `trunkline.*`).
Programs in the jar include `netsetup`, `diagnose`, `ip`, `ping`, `traceroute`, `nslookup`, `netstat`, `route`,
`domain`, `dnsd`, `cert`, `certd`, `webd`, `site`, `browser`, `service`, `eventd`, `pkg`, `line`, `phone`, `sim`,
`mail` (login only), `lpr`.

Missing on purpose, for players to write or copy from `examples/`:

| Missing | Example folder |
|---|---|
| money, prices, payment, banks, shops | `business/`, `store/`, `payment/` |
| a telephone company, numbers, voicemail | `exchange/` (no voicemail there either) |
| mail, chat and print servers | `mail/`, `chat/`, `print/` |
| shared accounts for a domain | `members/` |
| renting web space | `hosting/` |
| an owner's management desk | `desk/` |
| selling internet access, peering policy | `provider/` |
| a search engine | `search/` |
| web sites | `blog/`, `business-site/`, `club/`, `forum/`, `status/` |
| certificate authorities whom people trust | none; `certd` is the tool |
| billing for calls, radio, lockers or storage | none |
| rules, courts, support, who may use which name | none |

To use a folder copy it to `/pkg/<folder>` on a computer (site templates to `/pkg/templates/<name>`), read its
README, run it, and `service enable` it to start it at every boot. `netsetup` sets up network, address and name; it
installs no servers.

## 10. Limits and configuration

`config/trunkline.json` is read at each start of a world. It is written with every key only if missing, so keys added
by an update do not appear by themselves. A file which cannot be parsed gives all defaults; one bad value is ignored.

### Network (`limits.*`)

| Key | Default | Meaning |
|---|---|---|
| copperRun, fiberRun | 64, 1024 | longest cable run |
| apRange, towerRange, mastRange, maxMasts | 24, 128, 64, 16 | radio |
| backboneEnabled | true | |
| copperBytesPerTick, fiberBytesPerTick, radioBytesPerTick | 32768, 262144, 16384 | ceiling per sender |
| portBurstBytes, portQueuePackets | 65536, 128 | |
| sharedCapacity | true in game | links are shared; tier rates apply |
| radioSharedBytes, backboneSharedBytes, backboneFastBytes | 32768, 65536, 262144 | bytes a second |
| backboneExtraUs, callBytes | 130000, 4096 | |
| hostPacketsPerTick, hostPacketBurst | 40, 80 | per computer |
| broadcastPerSecond, broadcastBurst | 5, 20 | |
| hopsPerTick, maxInFlight, maxInFlightPerHost, netMillisPerTick | 4000, 16384, 1024, 4 | server load |
| ttl, icmpErrorsPerTick | 32, 64 | |
| maxDatagram, mss, window | 8192, 4096, 32768 | bytes |
| maxSockets, datagramQueue, datagramQueueBytes | 64, 64, 131072 | per computer / socket |
| defaultBacklog, maxBacklog | 32, 64 | waiting connections |
| connectTimeoutTicks, retries, synRetries | 200, 6, 3 | |
| rtoTicks, rtoMinTicks, rtoMaxTicks | 20, 10, 160 | resend timers |
| keepaliveTicks, lingerTicks, timeWaitTicks | 1200, 600, 200 | |
| maxSecurePerHost, maxSecure, secureHandshakeTicks | 64, 1024, 200 | encrypted connections |
| pingTimeoutTicks, traceTimeoutTicks, maxProbes | 100, 40, 16 | |
| maxHostRoutes, maxInterfaces | 16, 8 | per computer |
| dhcpLeaseTicks, dhcpOfferTicks, maxLeases | 72000, 200, 240 | |
| maxPasswordAttemptsPerMinute, maxKeyAttemptsPerMinute | 5, 5 | |
| settingsBurst, settingsRefillTicks | 256, 10 | interface changes |
| topologyDebounceTicks, topologyMaxDelayTicks | 4, 20 | how soon new cable takes effect |
| maxSavedInterfaces | 4096 | |

### Other sections

| Key | Default |
|---|---|
| racks.enabled, maxPerPlayer, maxGlobal, maxInterfaces, offlineExpiryHours, dimensions | true, 2, 16, 8, 0, all |
| registry.tlds, allowNewTlds, quotaPerOwner, quotaPerComputer, quotaPerPlayer | craft net mc, false, 8, 16, 32 |
| registry.leaseDays, maxDomains, delegatesMax, creditItem | 90, 4096, 4, `minecraft:diamond` |
| web.searchEngine, homepage, listRegisteredSites, appsEnabled | empty, empty, false, true |
| web.maxAppsPerPhone, maxNoticesPerPhone, maxNoticesPerWorld | 16, 32, 8192 (the first two never exceed 64) |
| web.noticePollSeconds, phoneFetchesPerTick | 600 (at least 30), 4 (at least 1) |
| storage.reserveMB, asyncSaves | 256, true |
| network.backbone, crossBytesPerTick, crossWorldBytesPerTick | limited, 16384, 65536 |
| network.transitMax, leasesPerBase, statsSubjects, simsMax | 32, 16, 512, 2000 |
| stats.enabled | true (timings only; counters are always kept) |
| fax.sendPerMinute, arrivalsPerSecondWorld, bookTextKiB, worldTextKiB, maxBooks | 6, 4, 256, 8192, 1024 |
| devices.keepClearedDays, maxParked, maxParkedPerOwner | 14, 4096, 256 |
| tap.enabled | true |

Racks with no owner count as offline, so `offlineExpiryHours` expires them.

## 11. Fault finding

Tools: the light on the block and its screen; the Network Analyzer; `diagnose()` or `/trunkline diagnose <pos> to
<address> [port]`; on a computer `ip`, `ping`, `traceroute`, `nslookup`, `netstat`, `diagnose`; a cable tap; the
router's **Traffic** page.

| Code or symptom | Cause | Where to look |
|---|---|---|
| `link_down` | no interface or no link | NIC placed against the computer; cable kind and run length |
| `no_address` | no DHCP answered, or duplicate address | router cabled, side enabled, DHCP on; `ip` |
| `not_approved` | waits for approval | the switch or router's Access page |
| `no_route` | no router knows the destination | gateway (`ip`), routes, home router outside side chosen |
| `unreachable` | address on this segment does not answer | the address; cables |
| `host_down` | computer off or unloaded | that computer; Server Rack |
| `refused` | nothing listens on the port | the server program; `service status` |
| `timeout` | no answer: port forward missing, firewall on the way back, loss | port forwards, firewall |
| `firewall` | a rule or block list | router Rules page |
| `nat_full` / `nat_refused` | table full / unasked from outside | router tier; add a forward |
| `rate_limited`, `queue_full` | too much traffic for the link | router tier, service speed, cable speed |
| `restricted` | no service, or it ran out | provider |
| `suspended`, `no_transit` | providers' agreements | border and transit settings |
| `loop`, `ttl_expired` | static routes pointing in a circle | routes |
| `carrier_denied`, `no_coverage` | radio pass missing / out of range | mast settings; distance |
| `not_found` for a name | not registered, no record, lapsed | `domain info` |
| `untrusted`, `insecure` | certificate missing, expired or wrong; secure page redirected to plain | `cert status` |
| Slow | basic router on copper is 16 KiB/s | upgrade |
| `http.get` cannot find an in-game site | it is ComputerCraft's own `http` | use `require("trunkline.http")` |
| Site works at home, not outside | home address is private | publish the outside address, add a forward |
| Phone "no number" or cannot sign up | no exchange running | section 6 |
| Calls silent | no voice mod, or not connected to it | phone screen |
| Tap `start` says locked | tap has no password | set one or use its screen |

## 12. How it is built

| Module | Holds | Knows about Minecraft |
|---|---|---|
| `core/` | the whole network: graph, routing, DHCP, NAT, firewall, sockets, TLS, registry, phones, fax protocol, lockers, relay | no |
| `luabridge/` | the Lua functions computers call (`trunkline`, secure, crypto) | ComputerCraft only |
| `common/` | blocks, items, screens, peripherals, saving, cellphone, voice, and the Lua programs and libraries | yes |
| `fabric/`, `neoforge/` | registration for each loader | yes |
| `testing/` | tests | |

| Looking for | Path (under `.../dev/trunkline/`) |
|---|---|
| sending and forwarding packets, routes, approvals | `core/engine/NetEngine.java`, `Approvals.java` |
| which blocks link | `core/graph/Topology.java` |
| all `limits.*` | `core/engine/NetLimits.java`; other keys `mod/TrunklineConfig.java` |
| router tiers, shared speed | `core/router/RouterTier.java`, `core/engine/Capacity.java` |
| home routers, NAT | `core/engine/Homes.java`, `HomeNat.java`, `core/nat/NatTable.java` |
| customer lines | `core/engine/LineTable.java`, `core/line/` |
| names and providers | `core/registry/` |
| telephony | `core/phone/`, `mod/phone/`, `mod/cell/`, `mod/voice/` |
| screens | `mod/gui/`, `client/ui/`, `client/screen/`, `client/phone/` |
| lights and block states | `mod/net/StatusLights.java`, `Conditions.java`, `mod/block/DeviceStates.java` |
| peripherals | `mod/peripheral/`, `mod/locker/`, `mod/relay/`, `mod/tap/`, `mod/lamp/` |
| Lua shipped in the game | `common/src/main/resources/data/computercraft/lua/rom/` |

The engine is one object guarded by one lock. It is advanced once a server tick with a time budget of 4 ms
(`limits.netMillisPerTick`); what does not fit is delivered next tick. No block ticks on its own, and no block has
an animated renderer: lights are block states and animated textures.

## 13. Known limits

- A password protects a device's settings, not the block or the wire. Whoever may break a locked router (or mine it
  and place their own) can use its cable. Use a claim-protection mod for the blocks. Lockers alone cannot be taken by
  others.
- Locker codes set or searched over the network travel readable on the cable: the locker checks who is speaking
  (the key) but does not encrypt. A tap on that cable reads them.
- A device with a fixed (hand-set) address on the LAN behind a router with approval still reaches its neighbours on
  that LAN. The router only refuses to carry its traffic. To stop it, switch approval on at the switch.
- Plain routers of different owners on one cable exchange their routes by default, so their networks can reach
  each other. Home routers do not, and access and border routers only with mutual trust.
- Two routers on one cable both give out addresses; both warn of it, and so does any pair of plain routers joined by
  a cable. Two home routers with the same usual range collide: one of them switches that side off ("duplicate
  address"). Keep each home's cable apart (a second cable colour is enough) or switch address assignment (DHCP) off on
  one.
- A basic router limits copper to 16 KiB/s per cable.
- Whoever finds a cellphone can read it: texts, contacts and signed-in sites. The PIN guards only
  confirmations.
- A signal lamp can be driven by any computer beside it, with no permission check.
- A relay key or locker key is the only check on the network: whoever holds it has the control it gives.
