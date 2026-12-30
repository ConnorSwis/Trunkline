# Java API (version 1)

Package `dev.trunkline.api`. Only this package is stable. `TrunklineApi.VERSION` changes only when a
caller could break. The API is the same on Fabric and NeoForge. Depend on `trunkline` in your `fabric.mod.json`
or `META-INF/neoforge.mods.toml`, and compile against the jar of your loader. A complete example mod is in
`common/src/example/`, with its loader metadata in `fabric/src/example/` and `neoforge/src/example/`; it is
compiled by `check` and exercised by the GameTests.

## Entry point
`TrunklineApi.get(MinecraftServer)` returns a `TrunklineNetwork` once the worlds have loaded, else throws
`TrunklineException` with code `unreachable`. Call `TrunklineNetwork` methods on the server thread.

| `TrunklineNetwork` | |
|---|---|
| `serviceHost(ServerLevel, BlockPos)` | `ServiceHost` on a `SERVICE` block; gets an address by DHCP |
| `status(ServerLevel, BlockPos)` | `Optional<DeviceStatus>` |
| `diagnose(ServerLevel, BlockPos)` | `List<Diagnosis>` |

## Blocks
Extend `NetworkNodeBlock` with `Role.SERVICE` (one address) or `Role.SWITCH`, and register it as usual.
`role()` returns it. If you override `onPlace` or `onRemove`, call `super`.

## ServiceHost
Thread safe and non-blocking. Removing the block ends the host. Sockets do not survive a server restart.

`address()`, `configureStatic(address, gatewayOrNull)`, `configureDhcp()`, `onEvent(listener)`,
`openDatagram(port)`, `sendDatagram(socket, address, port, data)`, `receiveDatagram(socket)`,
`connect(address, port)`, `listen(port)`, `accept(listener)`, `send(socket, data)`,
`receive(socket, max)`, `state(socket)`, `close(socket)`, `diagnose(address, port)`.

Events are those of the [Lua API](LUA_API.md). The listener may run on any thread and must not touch the
world. `send` returns the bytes accepted; `receive` throws `closed` or `reset` at the end of a stream.

## Types
- `Connection(socket, address, port)`, `Datagram(address, port, data)`, `Diagnosis(check, ok, detail)`.
- `DeviceStatus(kind, deviceId, linked, rxPackets, txPackets, rxBytes, txBytes, drops)`; counters are
  since server start.
- `SocketState`: `OPEN LISTENING CONNECTING ESTABLISHED CLOSING CLOSED`.
- `TrunklineException.code()` is a Lua error code.

The API gives no access to calls or audio. It also does not cover cellphones, texts, sign-up, device names,
address reservations or blocked devices.
