# Trunkline architecture
Mod id `trunkline`, base package `dev.trunkline`, Minecraft 1.21.1. How it behaves in the game: [HOW_IT_WORKS.md](HOW_IT_WORKS.md).

## 1. Module boundaries
| Module | Contents | May depend on |
|---|---|---|
| `core/` (Gradle subproject) | Pure Java: addresses, packets, graph, routing, engine, host stack, streams, DHCP, firewall, DNS codec, registry, phone state machine, crypto facade, persistence codecs | JDK only. No Minecraft, loader, CC or Lua types |
| `luabridge/` (Gradle subproject) | The `trunkline` Lua global and value conversion, shared by the mod AND the JUnit multi-computer harness | core, CC `core-api` jar (`dan200.computercraft.api.lua`) only. No Minecraft |
| `common/` | Minecraft blocks/items/GUI, SavedData, CC adapters, voice adapter, public Java API; shared by both loaders | vanilla, core, luabridge, CC common API, voice API (compileOnly), owo-lib in client code |
| `fabric/`, `neoforge/` | Entry points, metadata and thin bindings (see section 1b) | common and their own loader |
| `common/src/main/resources/data/computercraft/lua/rom` | Lua libraries and programs | the `trunkline` Lua global and CraftOS |
Common, core and luabridge are merged into each loader's single production JAR.

## 1b. One source, two loaders
- `common/src/main` holds all shared Minecraft code, the public API, packets, saves, content, assets, data, Lua ROM and mixin config; `common/src/client` all screens and client logic. `common/src/{test,gametest,example,clientshots,servertest}` hold the shared tests and tools. An ordinary change is written once there and ships on both loaders.
- `common` is compiled on its own against vanilla (Mojang names, Parchment) to catch loader leaks, and its sources and resources are inputs of each loader's compile. No copied trees, no generated forks, no runtime bridge.
- Shared code calls a loader only through `dev.trunkline.platform` (`Platform`, `ClientPlatform`, the sinks), bound once by the loader's entry point. Do not add methods without need. Everything else goes the other way: the loader calls shared static methods (`Lifecycle`, `ClientLifecycle`, `Payloads.register`, `ModContent.register`).
- Geometry is made once in common (`CableShapes`, `CableQuads`, `client/model/CableMesh`); the loaders only translate it.
- The build checks: common names no loader class and no loader the other; `common/src/main` names no client class; only the voice adapter names the voice API; both jars hold the same shared classes, resources and ROM byte for byte; no test or third-party classes are in a jar. Registry ids, payload ids, public API and GameTest names are compared between the loaders.
- Mixed loaders between client and server, and moving worlds between loaders, are not supported.

## 2. Physical layer
- `NetGraph` holds every cable and device as a persisted node `(dimension, blockpos)` with port connections. It is world-scoped SavedData, NOT derived from loaded chunks. An unloaded cable still carries traffic. On chunk load, entries in that chunk are reconciled with real block states.
- Path availability, destination computer availability and program execution are three separate things, and diagnostics report them separately.
- Segment (broadcast domain) = connected component over cables, switches, access-point uplinks, radio links and backbone links. Routers end segments. Recomputed lazily when dirty.
- Media: copper (finite run length from a powered/active device, lower bandwidth), fibre (long, high bandwidth), radio (range-limited), backbone terminal (explicitly paired, any distance or dimension, config-gated).
- Blocks: `copper_cable`, `fiber_cable`, `patch_cable`, `network_interface` (wired NIC next to a computer), `network_switch`, `router`, `access_point`, `radio_tower` + `tower_mast`, `backbone_terminal`, `registry_node`, `server_rack`, `phone`. Items: `network_analyzer`, `wireless_nic` (pocket and turtle upgrade), `handset` (crafting part).
- Three cables of our own, each with a job: fibre for long fast runs, copper for the main run through a building, `patch_cable` for the last stretch to a device. ComputerCraft's networking cable stays separate and carries rednet only.
- `patch_cable` is a thin cable lying on one surface (floor, wall or ceiling, chosen by the clicked side). In the graph it is a copper cable (same medium, run length and speed) and joins copper, devices and other patch cable. What is drawn is what the graph links.
- No flicker: no two faces of our models lie in one plane and overlap with different textures, also across neighbouring blocks. A test enforces it.
- Every cable reaches the body of the device it is linked to, with a plug. Cable textures run along the cable on all three axes.
- `access_point` is a small unit mounted on a floor, wall or ceiling.
- Device lights (`lights` block state), one meaning per colour on every device: `off` dark = no link; `setup` blue, slow = works but still needs setting up; `idle` green, steady = linked and well; `busy` amber, quick = traffic in the last second; `fault` red, slow double blink = a problem the person has to fix, and the device's screen says which in one sentence. Rhythm differs as well as colour. Players read them for fault finding, so they must be true. The server sets them for loaded chunks only, at most once a second per device, never saving or notifying neighbours for it; blinking itself is an animated texture, at most 3 flashes a second.
- `radio_tower` range grows with contiguous masts above it. Towers on the same channel and key within range link to each other (backhaul) and also serve wireless NICs.
- `server_rack` holds a custom expiring chunk ticket (radius 1, refreshed) for its own chunk only, and resets the level's idle timer so block entities tick with nobody online. Rack list lives in SavedData and is restored at server start. Per-player and global quotas, configurable, can be disabled. No other block loads chunks.

## 3. Network layer
- Addresses are 32-bit dotted quads with CIDR prefixes. They are virtual and never touch the host network.
- World pool 10.0.0.0/8. Routers get a unique /24 per LAN port automatically from the world allocator, with DHCP on, so an out-of-box router works. 10.255.0.0/16 is reserved; the registry anycast address is 10.255.0.53.
- Every NIC has a persistent 48-bit device id. Java stamps source addresses; Lua cannot forge them. Duplicate address detection happens per segment.
- Routes: connected > static > automatic. Automatic routes are computed centrally as shortest paths over the router graph on topology change (instant convergence, no protocol traffic). An automatic prefix is only announced if the allocator says the router's owner holds it, or both routers trust each other. This prevents prefix hijacking.
- TTL 32. Broadcast never crosses a router and is rate-limited per host.
- Router: 6 ports, static routes, DHCP, DNS option, ordered firewall rules, counters, per-port bounded queues and token-bucket bandwidth.
- Diagnostics are first-class: every drop has a `DropReason`, ping/traceroute return them.

## 4. Engine and threading
- One `NetEngine` per server. State is guarded by a single engine lock. Lua API calls (computer threads) do short work under it. The server thread ticks it once per tick.
- No callback, Minecraft call or file I/O while holding the lock. Outgoing events go to an outbox dispatched after unlock.
- Core takes time as an explicit tick/millis argument and randomness from an injected seed. Tests are deterministic.
- All queues, buffers, socket counts and tables have hard limits from `NetLimits` (configurable).

## 5. Transport
- `HostStack` is keyed by computer id and owns 0..n interfaces (NICs attached to that computer) and its sockets.
- Datagram sockets: unreliable, max payload 8 KiB. Stream sockets: SYN/ACK/FIN/RST, sequence numbers, cumulative ACK, receive-window backpressure, retransmission with exponential backoff, bounded lifetime.
- Data stays in Java buffers. CC gets only coalesced readiness events, because CC's event queue is bounded: `trunkline_readable`, `trunkline_writable`, `trunkline_connected`, `trunkline_accept`, `trunkline_closed`, `trunkline_datagram`, `trunkline_link`. First argument is always the socket id (or interface name).
- Port numbers 1..65535; 49152+ ephemeral.

## 6. Names
- `registry_node` is a physical block that must be connected; it answers at the anycast address and serves the world root registry (SavedData). It hosts TLDs and domains: ownership, NS delegation, optional hosted records for beginners.
- Ownership is an Ed25519 public key. Changes are signed over a one-time server nonce. Private keys live on the owner's computer. First registration wins; expiry and per-owner quotas are configurable.
- Players run authoritative servers and caching resolvers in Lua (`dnsd`). Resolvers accept other root hints, so the bootstrap registry is not mandatory. Records: A, CNAME, MX, SRV, TXT, NS with TTLs. AAAA does not apply (32-bit model) and is documented as such.

## 7. Services (Lua, run on real computers)
HTTP-like web server and browser; IRC-style chat; mail; PBX. All over the socket API, all use DNS. Logins use a challenge response built on PBKDF2-HMAC-SHA256 from the JDK. The browser never executes remote code. Dynamic pages are server-side Lua owned by the operator.

## 8. Telephony
- `PhoneEndpoint` (core) is a deterministic state machine: IDLE, DIALING, RINGING_OUT, RINGING_IN, ACTIVE, ENDED/BUSY. Signalling is SIP-like messages in datagrams on port 5060 across the virtual network.
- `pbxd` (Lua) registers numbers and redirects calls, including hunt groups and trunks to other PBXs by prefix or domain SRV record.
- Media: Simple Voice Chat, optional dependency. Trunkline decides who may hear whom; audio itself travels over the voice mod's own UDP transport. Documentation must say so.
- Consent: microphone relay only while both endpoints are ACTIVE and each human performed a native action (using the phone block, or confirming the server prompt for a pocket phone). Lua can request a call, never open a microphone. Lua never receives audio. No recording.
- If the network path fails, the call drops with a reason.
- Hold, waiting, transfer, conference, queues, menus, printing and fax: [protocols/phone.md](protocols/phone.md). The consent rule above applies to all of it: a call put on hold is resumed only by the person who held it, and held, queued and ringing callers neither hear nor are heard.

## 8b. Further decisions
- Licence: MIT for our code. Depend on CC: Tweaked, never copy its CCPL files. Simple Voice Chat is All Rights Reserved: optional, compile against the API only, never bundled.
- Packets to an unloaded or powered-off host are dropped with reason HOST_DOWN. Streams recover by retransmission.
- Voice uses direct packet relay with a fresh channel id per call and speaker, not isolated groups. Proximity chat keeps working, so bystanders hear the caller. Speakerphone is playback at the phone block; bystander pickup is not shipped.
- No client-side page scripts at all. No voicemail or recording.
- No code reused from NetCraft (no licence file) or Firewolf. bimg is adopted as an image format.
- Graph nodes are deleted only on real block removal, never in BlockEntity.setRemoved (it also fires on unload).
- CC computer ids are not network identities; NIC device ids are.

## 9. Trust model
- Untrusted: Lua programs, clients, packet contents, other players. Trusted: server JVM, server operators.
- GUI configuration requires the device owner (UUID at placement) or an operator. Peripheral configuration of a locked device requires its admin password (PBKDF2 stored).
- No real network access and no listening ports are opened by Trunkline. No Internet gateway ships.
- Plain traffic is not encrypted. Streams may use TLS 1.3 ([protocols/secure.md](protocols/secure.md)); only that is claimed to be confidential, and not from server operators. There is no sniffing API.

## 10. Persistence
World-scoped SavedData, NBT with integer `version` and stepwise migrations; unknown future versions are refused, not overwritten. Lua services write atomically (temp file then move) in their computer's own storage with quotas.
