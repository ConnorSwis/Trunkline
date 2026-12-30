# Changelog

Trunkline is in alpha: worlds and programs may need changes from one version to the next. Versions before
0.4.0-alpha.1 were not released.

## 0.4.0-alpha.1

The first alpha, and the first public release. Changes since 0.4.0-dev.1:

**Programs which read a machine may need a change, and a locker saved by 0.2 loses its contents: empty it first.**
Everybody on a server must update together.

### For players
- A wireless computer belongs to the player who holds it, or to its turtle's player. A computer which belongs to
  nobody cannot register names.
- The browser says what it waits for and for how long. `b` stops it.
- A computer and the phone say what holds a line back: blocked, time over, data used up or waiting for approval.
  `ip` shows the speed limits. Homes without service and blocked customers are told so.
- The phone says why a text from an app is not sent, why a network for carriers' customers does not take it, and
  when a page is only a saved copy. The padlock of a secure page no longer goes missing.
- Calling a number before the phone has one says to get a number first.
- Phones which leave together cost the server less.
- A sign-up page works soon after its name is published. Screens close pages which you may no longer use.
- A protected device and another player's locker say why they cannot be mined.
- An unplugged desk phone says "No network" instead of "Online".
- Water no longer washes away a telephone or a signal lamp.
- With the narrator on, the buttons, tabs and switches of the mod's screens are spoken as the keyboard reaches them.
- A telephone or cellphone without a number says that an exchange on somebody's computer gives it, and
  `help exchange` says how.
- A desk phone's recent calls say why a call got nowhere. Accepting a transfer or answering no longer puts a
  message over the call.
- A new computer with a network says to type `help trunkline`, and the Network Interface's tooltip says so too.
- A router or switch whose cabled computer is off says to turn it on, and empty lists say what fills them.
- The fax machine's screen fits the smallest game window, and the network analyzer's pages no longer stick out or
  scroll; a long path is turned by screenfuls.
- The messages of `domain`, `sim` and `netsetup`, and of a full disk, are clearer.

### For people who write programs
- A computer beside a machine which has an owner reads its lists, rules and settings only with a right on a router,
  or with the password. On a machine which is not a router, set a password first. `info` and `ports` show such a
  computer less.
- The locker's `takeSpare` call and the `spare` field are gone.
- `info` of an interface and `line.state()` carry `service`, `downLimit` and `upLimit`.

### For server owners
- A game with another version of Trunkline is turned away while joining and told both version numbers. Everybody
  on a server must update together.
- `/trunkline status` shows a player only their own racks. The server's counters are for operators.

### Docs and examples
- The recipes in the docs are those of the game again, and list the lamp, tap, relay, fax and upgrades.
- The guides, the quick start and the recipes were corrected by following them in the game.
- A web host's customer no longer needs the members package for `hostd put`. The host still needs it.
- `pkg publish` names the domain to install from.
- The `messages` example marks a conversation whose newest text was not sent.

## 0.4.0-dev.1

**Worlds saved before this version do not load their Trunkline networks and phones, and router and machine programs
must be changed.**

### Phone
- The built-in Phone, Messages, Contacts, Mail, Fax, Print and Lockers pages are gone. A bare phone has a keypad,
  texts (read, reply, delete), the web, apps and settings.
- Favourites, contact e-mail, `mailto:` links, mail accounts on a SIM, and fax or print from the phone are gone. A fax
  to a phone number is not delivered.
- Apps made by players can list contacts, recent calls and texts, call, text and save things on the phone, each only
  with a permission the person gives. A SIM can offer apps. Examples: `dialler`, `messages` and `locker`.
- `trunkline.notify` can ask for calls, texts and contacts.
- A phone's web form shows the page's own values after it was sent; typed text stays on a refresh or a failed send.
- A failed "Install" is said on the web page too, and an installed app has a reload button.

### Router and customers
- One record for each customer device, and one **Customers** list and edit page, in place of plans, grants and pools.
- A small router API (`info`, `set`, `devices`, `setDevice`, `rules`, `neighbours` and a few more) in place of the old
  72 functions.
- A limit which was set holds on an open router too. Old words: plan and grant are now "service".
- On an access router, a house in the list opens like a device: name, address, use, data, speed and end, and Block.
- A blocked customer's other home routers are blocked too, until restored.
- The access router which was first on a cable keeps it, also with no customer yet; a later one of another owner
  serves nobody there and says so. A home router shows whose provider it is on.
- Two routers giving out addresses on one network are warned about.

### Machines
- Every machine has `info`, `set`, `unlock`, `diagnose`, `factoryReset` and the access calls. Programs can do what the
  screens do.
- New event `trunkline_device` (joined, left, blocked, named and more), so a program need not poll.
- Changing settings from a program now needs the right from the owner. Setters allow 40 changes at once, then 10 a
  second.
- A locker program with attached control and the locker's password can read its codes and take things out.
- Cables belong to whoever placed them. While joined through cables to a device of theirs which has "Only the owner can
  remove it" on, nobody else breaks, dyes, moves or blows up such a cable, or joins anything of theirs to it; a home
  router may always be put beside it. Somebody else's cable tap reads nothing on it. Cables laid before have no owner.
- The masts of a protected radio tower are protected with it.

### Moved out of the mod
- The chat client `irc` and its library are in `examples/chat`, `netadmin` in `examples/netadmin`, the mail program in
  `examples/mail` as `mailbox` (`mail login`, `status` and `forget` stay).
- The demonstration town and `/trunkline demo` are no longer in the jar.
- `trunkline learn` and the handbook are in `docs/`; `help <program>` and `help trunkline.<module>` are the manual.

### Removed
- All code which read saves and records of earlier versions.
- The old router, switch, radio and machine calls.

### Faster and fixed
- New program `diagnose` says step by step why something does not work.
- Less server load with many phones: what players carry is looked at once a tick, phones and computers which start
  together have the network worked out once, device data is sent to players only when it changes, and listing a
  router's devices looks only at its own networks.
- A refused password change no longer unlocks a device; a locker password no longer locks computers out again.
- `unlock` takes a locker's own password.
- `webd` says when `index.html` hides `app/_site.lua` and shows the first line of a site's errors.
- `netsetup` on a home router with no line offers to point the name at the computer.
- The network engine was split into smaller parts and counts what working it out costs.

## 0.3.0-dev.5

- Two guides in `docs/tutorials`: a website and phone app, and a provider from scratch.
- Fixed: sending a password change which was refused no longer opens a locked device's full management.
- The Config button in the mods list (on Fabric with Mod Menu) opens a screen for `config/trunkline.json`; the file is now read again at each world start, not only when the game starts.

## 0.3.0-dev.4

- A locker opens to the keypad for everybody; the owner page is behind its Manage button.
- The copper, fibre and patch cables are listed for the NeoForge mod Cable Facades.
- Patch cable lies on surfaces: floor, walls and ceiling, up to six pieces in one block space, always on the grid. It
  turns corners, goes round edges and plugs into every machine it touches. A piece drops when its surface goes.
- The Network Terminal is gone; a home router finds its provider by itself. Terminals in older worlds become copper
  cable, and address, reservation and paid service move to the home router.
- Managed routers: a provider keeps control of a router in a customer's house and gives out a home password for the
  home side only. "Only the owner can remove it" for every device with a password page.
- A customer's router gives the provider no routes and cannot use another customer's address.

## 0.3.0-dev.3

- The pattern on copper and fibre cable runs on across blocks; cables enter machines at full thickness.
- The clock on the phones has the same margin on both sides.

## 0.3.0-dev.2
New block art.

- Router, switch, network interface, registry node, server rack, network terminal, backbone terminal, cable tap, relay
  and the radio tower's base are full blocks. They conduct redstone like solid blocks and can suffocate.
- A radio tower's antennas, dish and red lamp are only on the top mast. The base carries nothing, with or without a
  mast; cables plug into its four sides and underneath.
- The cellphone is a 3D item held lower in the hand.
- The desk phone, wall phone and handset are redrawn. A ringing phone's screen shows a handset, a call shows level
  bars.
- The floor access point, locker and fax machine look as before.

## 0.3.0-dev.1
**Back up your world first**: the network is saved in a new format, and server programs have left the jar. How
everything works: [docs/HOW_IT_WORKS.md](docs/HOW_IT_WORKS.md).

### New blocks
- **Cable tap**: copies the packets which pass its stretch of cable to a computer.
- **Signal lamp**: shows the light of the device it is fixed to, or what a program or a dye sets.
- **Network relay**: reads and drives redstone on six sides, from a computer beside it or over the network with a key.

### New features
- Cables take any of the 16 dyes; two colours do not connect. Shears take the colour off.
- The telephone also hangs on a wall.
- Every device block can have a name, on its screen, from an anvil or from Lua.
- Devices take an accent colour from a dye, turn to face whoever places them, and show their own facts on the block:
  connected links, tier, secured, clients, load, call, paper and tray, locker doors.
- Comparators read devices; a ringing telephone gives redstone power.
- Routers and switches can make new devices wait for approval.
- New models and textures for the devices and icons for the items. An access point on the floor looks like a
  tabletop router; it is still an access point.
- Screens have overviews drawn as what is connected, an Access page on routers and switches, and a **Facts** page
  with each block's exact limits.
- Cellphones are heard by players nearby. Web forms can ask a phone for location, signal or held item, only when
  the holder presses and agrees.

### Changed
- A password now locks a device for everybody, its owner and operators too, until typed. A locker's owner page can
  have its own password.
- A locker no longer lists its codes, and shows its key only on **Show key**.
- Mail, chat, print, shared accounts, web hosting, search and the owner's desk are folders in `examples/`, not in the
  jar. The mod keeps the accounts hook `trunkline.accounts`. `netsetup` installs no server.
- A server rack limits network interfaces only while no player is near.
- A fax can be sent to a bare number of a machine nearby; a machine accepts as many new faxes a minute from one
  address as may be sent.

### Fixed
- A domain delegated to your own name server (`domain ns`) is now found by computers and phones whose name server is
  the registry; before, only a recursive `dnsd` in between could follow the delegation.
- A full translation (NAT) table gives up an idle entry; closed streams free theirs after about 5 seconds.
- A broadcast is charged once per link, not once per receiver.
- A Network Terminal keeps its identity.
- Clearing a device returns its router upgrade.

### Old worlds
Stored settings, computer files and data folders are kept. Running server programs stop until their folder is copied
to the computer. Devices and cables already placed take defaults (facing north, no colour). Programs which read
locker codes back, or read a password-protected device without `unlock`, must change.

## 0.2.0-dev.7
Changes since 0.2.0-dev.6: fixes to calls.

- Calls to and from a home without a plan behind a home router connect, with audio.
- Voice-only lines and lines with used-up data no longer have silent calls.
- A refused call says "This line has no service for that call".

## 0.2.0-dev.6
Changes since 0.2.0-dev.5: fixes to home networks and calls.

- Programs on computers behind a home router no longer crash.
- A provider's own computers work beside a closed access router.
- Call audio and fax pass through home routers.
- Calls use link capacity and show congestion.
- A failed connection says why.

## 0.2.0-dev.5
Changes since 0.2.0-dev.4: home networks and the lines between providers.
**Back up first**.

- Home routers have their own private network and port forwarding.
- A Network Terminal.
- Router tiers and upgrade items, and a fibre cable spool.
- Links share their speed between those who use them.
- Providers have numbers and address blocks, and routes run between providers.
- Computer rights.
- The phone exchange has left the mod; it is an example program in `examples/exchange` of the source.

## 0.2.0-dev.4
Changes since 0.2.0-dev.3: the mod is the platform, and it is lighter and harder to break.
**Back up first**.

### The mod is the platform
- Banks, shops, providers, their modules and the shelf of ready-made packages have left the mod; they are example
  programs in `examples/` of the source. Data on computers is kept; an old program says in one line where it went.
- The phone's Approvals app is gone. A site's installed app asks with `trunkline.confirm`, and the person confirms the
  exact text on the phone's own sheet. Links made under Approvals have to be made again.
- Any page can offer any app for installation, so a store is an ordinary site. Apps open full screen; the page menu
  is behind the name strip. Pages can fill in a call, a text, a mail or a contact for the person to send.
- An exchange asks a player's hook (`hook.lua`) whether a call, text or fax may happen and tells it what was used.
- Small helpers: `trunkline.items`, `store.update`, `mail.receive`, `bcc`, replies to texts.
- With `desk approvals on`, the values typed into a desk form are on the sheet.

### Lighter
- The network does less work for packets to computers which are not there, for long cables with many devices, for
  many routers on one cable, and for world saves.
- Phones which move are handled together, an open phone screen looks through inventories once per action, and less
  of a world save is done on the server thread.
- Server programs do less while nothing changes.
- Screens, the phone and web pages are drawn with far fewer draw calls, and text is no longer measured every frame.
  Status lights cost less to redraw.

### New limits
- A computer may change its network settings (`configure`, `join`, `leave`) 256 times at once, then twice a second
  (`limits.settingsBurst`, `limits.settingsRefillTicks`).
- A router, access point or tower takes 32 grants at once, then one a second.

### Fixed
- The bank forgot the day's payments when it tidied its journal, so a daily spending limit started again.
- A stranger can no longer get the goods in a locker with a machine, a wither or by destroying the dropped item.
  Devices are not moved by mods which respect the usual tags, and `/clone ... move` keeps their settings.
- A full disk no longer doubles goods or deletes a fax machine's faxes.
- One failing device no longer stops the rest of the network.
- Fabric with Sodium older than 0.6 and no Indium: the game log now says why cables are not drawn.

### Changed
- Of two exactly equal routes, a router may now pick the other one.

## 0.2.0-dev.3
Changes since 0.2.0-dev.2. **Back up first**.

### Examples are packages
- New building blocks for programs: `trunkline.counter`, `agree`, `trade` and `portal` (docs/LUA_API.md). The bank
  package is now several small files built from them, with the same settings, books, pages and rules; `shop` and
  `isp` check members through `portal`.
- Two new example packages: `tokens` (an arcade) and `swapshop` (a pawn shop).
- `ledger:history` without a count returns everything kept; new `ledger:entry(id)`, `ledger:intake(name)` and
  `approve:mount(handlers)`. A shop's site name for delivery from a bank account is at most 60 characters. Only the
  package `search` may add the command `searchd`.
- There is one jar for each loader. The separate **Trunkline Examples** mod is gone; **delete its file** (both loaders
  refuse to start beside it). Nothing has to be done on computers: old startup files, `searchd`, desk sections and
  template names go on working.
- The mod holds a shelf of packages: `pkg list examples`, `pkg install examples/bank` (also `shop`, `isp`, `search`,
  and the templates `blog business store club forum status`). Nothing of it runs or is offered until installed, and an
  installed copy is yours to change and publish.
- `netsetup` choice 7, **Ready-made examples**, replaces choices 7 to 10.
- A package may name one `netsetup` choice and one desk section for its own program; `pkg info <host>/<name>` describes
  a package before installing it.
- `/trunkline demo` needs the mod alone. `/trunkline migrate status` no longer lists computers running the businesses.

### Fixed
- Create's moving contraptions (and other movers which respect `c:relocation_not_supported`) no longer pick up
  Trunkline devices. A moved device lost its locker codes, passwords and settings. Cables can still be moved.
- `netsetup` setting up accounts no longer starts a web server which its owner stopped with `service stop`.
- `netsetup` says a service started only when it keeps running, and otherwise that it did not and why. `service status`
  shows the program's error rather than its advice.
- A certificate made while services run is looked at within a minute; it could wait an hour.
- `membersd init` beside a running web server says that `service restart webd` is needed for the sign-in pages.

## 0.2.0-dev.2
Changes since 0.2.0-dev.1. **Back up first**.

### Locker
- The pickup locker is now the **Locker**: six slots, each opened with a 4 digit code, filled by hand by its owner,
  managed from the phone page **Lockers** or with `trunkline.locker`. The old `reserve` and `load(n)` calls are gone.
- A computer beside a locker or on its cable is refused until the owner switches attached control on.
- Lockers of 0.2.0-dev.1 keep their owner and things; used slots get fresh codes, old codes and rights are dropped.

### SIM card
- A SIM card is written in a disk drive beside the computer running `pbxd`, with `sim` or `trunkline.sim`, and sets a
  phone up in one move: put it in from the inventory or with the card in the other hand. It has a smaller picture.

### Codes by mail and text
- `trunkline.verify`: any program can check an email address or phone number by sending it a 6-digit code, with limits
  so that nobody can be flooded. A code proves only that the address can be read at that moment, and never pays.
- Members (both off by default): a code as a second step at web sign-in (`membersd secondstep mail|phone`), and members
  can confirm their mail address and number (`membersd confirm on`).
- A new handbook project: a door that sends a code.

### Fixed
- A computer whose address request or its answer was lost on a bad link asked again only seconds later than it should.
- `netsetup`, accounts on a computer which already runs a website: the account pages answer without restarting `webd`.
- A phone company (`pbxd`) can be started on a computer whose own phone is already on; before, it could not use its
  port and `phone signup` to it timed out. A service added after the accounts now uses them, so codes by text arrive.
- When no code can be sent, the sign-in page says what the owner has to do.
- `sim` and `trunkline.sim` read a disk drive on a computer's left or right from the side CC: Tweaked calls by that name
  (turtles were already right).
- The SIM card is smaller in the hand. Setting a phone up leaves the clock off so the card and button fit, the greeting
  can name the mail address it set up, and **Done** goes to the home screen.
- The text which shares a locker code starts with the code, and the buttons under a new code are centred.

### Removed
- The credential reader, payment terminal, parcel scanner, access card and the phone's Wallet, which 0.2.0-dev.1
  had. In a world which holds them they vanish; their stored records are left on disk and not
  read. `trunkline.till`, `trunkline.label` and the settings `commerce.max*` and `commerce.lockerReserveDaysMax` went
  with them. For card readers of other mods see [Other mods](docs/OTHER_MODS.md).

## 0.2.0-dev.1
**Back up first.**

### Devices keep their state
- A broken device keeps its settings, passwords, numbers, rights and stored things, as a CC: Tweaked computer does.
  Placing the item brings them back. Faxes and the things in a fax machine or locker are no longer lost or
  dropped. A device which was never set up drops as before. See [Moving and resetting devices](docs/DEVICES.md).
- Clear a device by crafting its item alone, with **Reset** on its screen or with `factoryReset()`.
- Wrenches of other mods turn blocks and pick them up.
- Operators: `/trunkline devices`.

### Events and calls
- `eventd`, a service which delivers a computer's journal of events to your other computers and makes events of what
  its routers, wireless devices and fax machines report.
- A closed router without a plan now rings: the exchange names the caller and the router lets that call in.
- A phone which changed network no longer leaves its old registration behind.
- Weak Wi-Fi which needs a paid plan is no longer preferred; clicking the address line selects all of it; the print
  server names the unit of its price (`unit`, default "coins").

### Changed
- The ready-made bank, shop, internet provider, search engine, demonstration and business site templates moved to
  the optional **Trunkline Examples** package (`trunkline-examples-0.2.0-dev.1.jar`). The mod keeps the libraries they
  are built from.
- A phone's start page no longer lists registered sites. Networks and servers may suggest a homepage or search
  engine; each player decides (`web.listRegisteredSites` brings the list back).
- In new worlds backbone terminals link dimensions only, with a budget of traffic. Old worlds keep their pairs.
- Fibre cable: 6 from string, glass and two redstone torches (was 8 from string and glass).
- Members and accounts have a permanent id; a reused name gets nothing of the old holder's.

### Build businesses
- Events with safe retries (`trunkline.events`), "exactly once" operations (`ops`), invoices and standing charges
  (`billing`), passes and uses (`access`), a bank's payment pages (`checkout`).
- The example bank can send its payment events to other computers (its `subscribers` setting).
- A locker (`pickup_locker`) whose slots open with a code.
- SIM cards, call records without content, plan pools, wholesale agreements between routers, masts rented to
  carriers, link statistics and alerts.
- Web apps installed on phones, with notices. Print jobs can be quoted, held and released, also for guests.
- Computers can use a fax machine, with rights set on its screen.
- Sites with releases, preview, rollback and editors; several certificates on one server; customers' own domains.

### Running a server
- `/trunkline stats` shows time, queues, stores and the busiest computers. `/trunkline migrate` shows and adopts new
  defaults. One reference for [limits](docs/LIMITS.md).
- Network changes are worked out for the part they touch, within a time budget per tick.
- Saves are split into smaller files and written off the server thread, with backups and a free-disk reserve.

### In the game
- New handbook pages and projects, among them a toll bridge, a ticket door and a parcel locker.

## 0.1.0-dev.1
The first build for both Fabric and NeoForge (Minecraft 1.21.1).

- Trunkline is built for NeoForge and Fabric from the same source. No gameplay differs by intent. The only owo-lib for
  NeoForge 1.21.1 is a beta.
- Install the one jar of your loader. On NeoForge the dedicated server needs owo-lib as well as the clients.
- Mixing loaders between client and server, and moving worlds between loaders, are not supported.
