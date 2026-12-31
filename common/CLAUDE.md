# common: the mod itself, for both loaders

Compiled against vanilla alone, so that no loader class slips in. Which files a change touches: `docs/CHANGING.md`.

- Source sets: `main` (server and shared; names no client class), `client` (screens), `test` (units, assets), `gametest`,
  `servertest` (the console helper of `scripts/server-test`), `clientshots` (screens in a real client), `example`.
- Loaders call in through `Lifecycle`, `ClientLifecycle`, `Payloads`, `ModContent`. Shared code calls out only through
  `dev.trunkline.platform`. A new event goes in the matching `Lifecycle` method; the order there is tested.
- `NetworkService` holds the engine of the running server and maps blocks to it. Block changes go through it, never to
  the engine directly.
- Packets: record, codec with limits, `register(PayloadSink)`. The handler runs on the server thread and trusts nothing.
- Who may look or change: `gui/Access` and `gui/Permissions`. Do not write your own owner check.
- Saves: `persist/WorldStore`. A field that is saved needs a test which saves, loads and compares.
- Public Java API is `dev.trunkline.api`; its shape is compared by test, so a change there is on purpose and in `docs/JAVA_API.md`.
- Device blocks are full blocks with an own colour and one emblem. Lamps: `block/Lights.java`; the art is generated.

Check: `scripts/verify.py common`, then the GameTests of the area: `scripts/verify.py fabric --tests lockergametests`. Before you
say "done": `fabric` and `neoforge` whole, which `--changed` does.
