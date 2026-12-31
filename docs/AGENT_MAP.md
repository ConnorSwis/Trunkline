# Architecture map

Where things are and how a request travels, for somebody who has not read the code. Which files a kind of change
touches: [CHANGING.md](CHANGING.md). Why it is built this way: [ARCHITECTURE.md](ARCHITECTURE.md). What it does in the
game: [HOW_IT_WORKS.md](HOW_IT_WORKS.md).

Short names: `core/` = `core/src/main/java/dev/trunkline/core`, `mod/` = `common/src/main/java/dev/trunkline/mod`,
`client/` = `common/src/client/java/dev/trunkline/client`, `rom/` = `common/src/main/resources/data/computercraft/lua/rom`.

## Layers

```
Lua programs (rom/programs, players' own, examples/)
   | require "trunkline.x"                       client screens (client/)
Lua libraries (rom/modules/main/trunkline)             | packets (mod/Payloads)
   | the `trunkline` global      peripherals           |
luabridge: TrunklineLuaApi      mod/peripheral   server screens, rights (mod/gui)
   \________________________________|___________________/
                    NetworkService (mod/net): one per running server
                                    |
                    NetEngine (core): all network state, one lock
```

## Ways in

| From | Goes in at | Then |
|---|---|---|
| Fabric, NeoForge | `TrunklineFabric`, `TrunklineNeoForge` and the `*Events`, `*Content`, `*Payloads` beside them | `TrunklineMod`, `Lifecycle`, `ModContent`, `Payloads` |
| Game client | the loaders' `client` packages | `ClientLifecycle`, `ClientPayloads` |
| A computer starts | `mod/net/ComputerApis` | one `TrunklineLuaApi` per computer |
| Another mod | `common/src/main/java/dev/trunkline/api` | `TrunklineApi` ([JAVA_API.md](JAVA_API.md)) |
| Console and operators | `mod/TrunklineCommands` | |

`Lifecycle` holds the order of everything done at start, each tick and at stop.

## Following one thing through

- **A computer sends data.** `net.connect` (`rom`) → `TrunklineLuaApi` → `HostStack` (core, package `host`) → `NetEngine` queues packets →
  `tick()` moves them hop by hop (`Forwarding`, `Routing`, `HomeNat`, `BaseAccess`) → the receiver's `HostStack` → outbox → an
  event on the receiving computer, which then reads the data. Bytes stay in Java; events only say that there is something.
- **A cable is placed.** `NetworkBlock` → `NetworkService` → `NetEngine.put` → `Topology` updates the changed part. The graph is
  saved with the world and does not depend on loaded chunks.
- **A device screen.** Use block → `gui/screen/Screens` checks reach and rights → a view record (`RouterView`) → `ScreenPackets` →
  `RouterGui`. A click sends a `ScreenAction` back; `Screens` checks again and `RouterScreen` carries it out.
- **A name is looked up.** `rom` library `dns` → a resolver or the address 10.255.0.53, answered by `RootRegistry` (core, package `registry`).
- **A web page.** `rom` programs `webd` and `browser`, libraries `http`, `secure`, `html`, `layout`. The phone has its own browser in
  Java: `mod/cell/web` (`WebFetch`, `HtmlParser`, `WebBrowser`).
- **A call.** Phone block or cellphone → `PhoneManager` or `CellService` → `PhoneEndpoint` (core, package `phone`, a state machine) → an exchange
  (`examples/exchange`, Lua) or directly. Sound goes over Simple Voice Chat, allowed by `mod/voice/VoiceService`.
- **Saving.** `mod/persist/WorldStore` writes whole snapshots; codecs are in core's `persist` and beside each part.

## Parts

| Part | Core | Server | Client | Tests besides unit tests |
|---|---|---|---|---|
| Network, routing | `engine`, `graph`, `addr`, `router`, `nat`, `firewall` | `mod/net`, `mod/block` | `client/screen` | `networkgametests`, core `HomeNatTest`, Lua `NetworkTest` |
| Providers, lines, plans | `service`, `border`, `capacity` | `peripheral/Router*`, `gui/screen` | `client/screen` | `providergametests`, `plangametests` |
| Names, https | `registry`, `secure` | `RegistryPeripheral` | | Lua `SecureTest`, `SecureWebTest`, `DelegationTest` |
| Phones, SIMs | `phone` | `mod/phone`, `mod/cell`, `gui/phone` | `client/phone` | `phonegametests`, `cellgametests`, Lua `PbxTest` |
| Phone web apps | | `mod/cell/web` | `client/phone` | `webappgametests`, Lua `WebAppNotifyTest` |
| Fax, locker | `fax`, `locker` | `mod/fax`, `mod/locker` | `client/fax`, `client/locker` | `faxgametests`, `lockergametests` |
| Relay, tap, lamp | `relay`, `tap` | the packages of the same names | | `relayrightsgametests`, `blocktablegametests` |
| Racks (computers which stay on) | | `mod/rack` | | `rackgametests` |
| Moving a device with its state | `device` | `mod/device` | | `devicegametests`, `devicestategametests` |
| Voice (optional mod) | | `mod/voice` | | `VoiceIsolationTest` |

## Large files

`PhoneEndpoint`, `CellService`, `CellScreen` (each over 2000 lines), `NetEngine`, `RouterGui`, `PhoneScreens`. Search in them; do not read
them whole.

## Outside the jar

- `examples/`: Lua programs, uploaded to Pastebin by `scripts/pastebin.py`; players install them with one command.
- `docs/api/*.lua`: the API reference by hand. `scripts/api_reference.py` makes `docs/api/generated/`, which the wiki, the
  documentation server and the editor library use.
- `wiki/` → `scripts/wiki.py` → `build/wiki/`. `site/` → `scripts/site.py` → `build/site/`. `deploy/mcp` takes its text from the wiki.
  `scripts/deploy_sites.sh` publishes all three on Cloudflare.
- `gradle.properties` holds versions, addresses and download ids for all of these.

## Depends on

CC: Tweaked (needed), owo-lib (screens, needed on clients), Fabric API (Fabric), Simple Voice Chat (optional, only its API is
compiled against), Mod Menu (Fabric, optional). Versions: `gradle.properties`.
