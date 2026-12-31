# core: the network engine

Plain Java 21 on the JDK alone (`CoreBoundaryTest` fails on anything else). `NetEngine` is the front; its parts are beside it in
`engine/`. Design: `docs/ARCHITECTURE.md` sections 2 to 6. Protocols: `docs/protocols/`.

- One lock guards all state. Lua threads make short calls under it; the server thread calls `tick()`. Under the lock: no
  callback, no file, no waiting. Events go to the outbox and are sent after it is released.
- Time comes in as ticks, chance from the seed. No `System.currentTimeMillis`, `Math.random` or `Thread.sleep`, in tests
  neither: they would stop being repeatable.
- Every queue, table and buffer has a limit in `NetLimits` (configurable: `docs/CONFIGURATION.md`). What is full drops and counts it.
- Every lost packet has a `DropReason`; players see it in diagnosis. Never drop silently.
- `Topology` works out only the changed part of a network. A change there needs the randomised tests of
  `core/src/test/java/dev/trunkline/core/graph`, which compare it with a full rebuild.
- Errors for programs are `NetException` codes, listed in `docs/api/error-list.lua`.

Check: `scripts/verify.py core --tests '*NameTest'`, then `scripts/verify.py core luabridge`. A changed behaviour also needs the `lua` classes
which use it (`NetworkTest`, `SecureTest`, `PbxTest` and so on).
