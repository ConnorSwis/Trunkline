# Contributing

## Build and test

You need JDK 21 and JDK 25 installed. See [Building](docs/BUILDING.md) and [Testing](docs/TESTING.md).

```sh
scripts/doctor.py                                 # what your machine lacks
scripts/verify.py --changed                       # checks what your changes can break (docs/VERIFYING.md)
scripts/build.sh                                  # both jars
./gradlew :core:check :luabridge:check :lua-tests:check :common:check   # tests without a game
scripts/test.sh                                   # everything, GameTests included
```

NeoForge's GameTest server accepts the [Minecraft EULA](https://aka.ms/MinecraftEULA) by itself, so those tests run
only with `TRUNKLINE_ACCEPT_EULA=true` set, if you accept it.

## Rules

- **One source for both loaders.** Write it once in `common/` (or `core/`). `fabric/` and `neoforge/` only start the
  mod and connect it to their loader. See [Where do I change what](docs/CHANGING.md).
- **Tools, not businesses.** The mod supplies what players need to build things. It does not ship ready-made banks,
  shops, providers or other services as features; those belong in `examples/`.
- **Keep it simple to use** for players. Other mods stay optional.
- Every change comes with a test where one is possible. Do not weaken or remove a test to make a build pass.
- Behaviour that players or programs see is described in `docs/` and noted in `CHANGELOG.md`.

## Style

Follow the code around your change: four spaces in Java, two in Lua, lines up to about 120 characters, comments
which say why. Text shown to players is plain English and goes through the language file.

Contributions are under the [MIT licence](LICENSE).
