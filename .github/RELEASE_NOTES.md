**Trunkline is a CC: Tweaked add-on which adds the internet to Minecraft.** Domains, websites, https, internet providers
and phones, made and run by players on their computers. It is an internet inside the game world: it does not connect to the real one.

This is the first public release, an **alpha**. Very few people have played it. Back up your world.

## What you need

Minecraft 1.21.1 (Java Edition) and Java 21. Everybody, server and players, uses the same loader and the same Trunkline
version.

| | Fabric | NeoForge |
|---|---|---|
| Trunkline | `trunkline-fabric-1.21.1-0.4.0-alpha.1.jar` | `trunkline-neoforge-1.21.1-0.4.0-alpha.1.jar` |
| Loader | Fabric Loader 0.18.4+ and Fabric API 0.116.18+ | NeoForge 21.1.265+ |
| CC: Tweaked | 1.122.0+ | 1.122.0+ |
| owo-lib | 0.12.15.4+1.21: every player, not the dedicated server | 0.12.15.6-beta.1+1.21: every player **and** the server |
| Simple Voice Chat (optional, for call sound) | 2.6.0+ | 2.6.0+ |

## Install

1. Install your loader for Minecraft 1.21.1.
2. Put CC: Tweaked, owo-lib, (on Fabric) Fabric API and the Trunkline jar of your loader into the `mods` folder.
3. Start the game. Everything is in the **Trunkline** tab in creative mode.

## Known limits

- A voice call between two real players has not been tested.
- A Fabric game without owo-lib stops at start with a message which names it.
- Only https and `secure.connect` are encrypted, and whoever runs the server can read everything in the world. Do not
  use real passwords.
- Worlds and programs may need changes between alpha versions.

More: [known limitations](https://github.com/ConnorSwis/Trunkline/blob/v0.4.0-alpha.1/docs/KNOWN_LIMITATIONS.md).

## Help

[Wiki](https://wiki.trunklinemc.us) - [Report a bug](https://github.com/ConnorSwis/Trunkline/issues)
