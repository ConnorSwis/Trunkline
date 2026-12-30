# Install

Trunkline has one jar for each loader. Install exactly one of them, the one for your loader:

| Your game | File |
|---|---|
| Fabric | `trunkline-fabric-1.21.1-0.4.0-alpha.1.jar` |
| NeoForge (newer build) | `trunkline-neoforge-1.21.1-0.4.0-alpha.1.jar` |

There is nothing else of ours to install. Server software for shared accounts, mail, chat, printing, phone
exchanges, hosting, search and businesses is **not** in the jar: it is in the project's `examples/` folder, to copy
onto an in-game computer ([examples](../examples/README.md)).

The server and every client must use the same loader. A client on one loader and a server on the other is not
supported, and neither is moving a world from one loader to the other. Never put both jars in one `mods` folder.

This is an alpha: back up your world. Get the jar of your loader from the project's releases page, or build it
yourself (see [Building](BUILDING.md)).

## What to install

All for Minecraft 1.21.1 with Java 21.

### Fabric

| Mod | Version | Client | Dedicated server |
|---|---|---|---|
| Fabric Loader | 0.18.4 or newer | yes | yes |
| Fabric API | 0.116.18 or newer | yes | yes |
| CC: Tweaked (Fabric) | 1.122.0 or newer | yes | yes |
| Trunkline (Fabric) | 0.4.0-alpha.1 | yes | yes |
| [owo-lib](https://modrinth.com/mod/owo-lib) (Fabric) | `0.12.15.4+1.21` | yes | no |
| Simple Voice Chat (Fabric) | 2.6.0 or newer, optional | for call audio | for call audio |

If you use Sodium, use 0.6 or newer. An older Sodium also needs Indium, or patch cables and cable plugs are not drawn.

### NeoForge (newer build)

| Mod | Version | Client | Dedicated server |
|---|---|---|---|
| NeoForge | 21.1.265 or newer (21.1 line) | yes | yes |
| CC: Tweaked (NeoForge, file name says `forge`) | 1.122.0 or newer | yes | yes |
| Trunkline (NeoForge) | 0.4.0-alpha.1 | yes | yes |
| [owo-lib](https://modrinth.com/mod/owo-lib) (NeoForge) | `0.12.15.6-beta.1+1.21` | yes | **yes** |
| Simple Voice Chat (NeoForge) | 2.6.0 or newer, optional | for call audio | for call audio |

On NeoForge the server needs owo-lib too: a server without it refuses clients which have it. This owo-lib build is a beta,
the only one for NeoForge 1.21.1.

## Client

1. Install Java 21 and your loader for Minecraft 1.21.1.
2. Put the mods of your loader's table (the Client column) in the instance's `mods` folder. owo-lib is required:
   without it the game does not start with Trunkline.

## Dedicated server

1. Set up a 1.21.1 server of your loader with Java 21. You must accept Mojang's EULA yourself.
2. Put the mods of your loader's table (the Dedicated server column) in the server's `mods` folder. On NeoForge
   that includes owo-lib.
3. Start once. `config/trunkline.json` is written with the defaults (see [Admin](ADMIN.md)).
4. For voice, see below.

## Voice

Call audio needs Simple Voice Chat, installed on the server and on every client who wants to hear or be heard.
Use the build for your loader; the build tested for NeoForge (`neoforge-1.21.1-2.6.28`) is a beta.

1. Install it as above and start the server once; it writes its own configuration,
   `config/voicechat/voicechat-server.properties`.
2. Open its UDP port (24454 unless changed there) in addition to the Minecraft port. Calls are silent if it is
   blocked.
3. Each player sets up their microphone in Simple Voice Chat. Trunkline only decides who hears whom; no program
   can open a microphone.

Without Simple Voice Chat everything else works.

## Next

[Quick start](QUICKSTART.md): from blocks to your first website.

## Updating and removing

The server and every player need the same version of Trunkline: update all of them together. A player with another
version is told so while joining, with both version numbers.
Back up the world first ([how](ADMIN.md#backup-and-restore)).
Trunkline's data is in the world's `data/` folder. A world saved by a newer data
version is not overwritten by an older mod. Removing the mod removes its blocks and items from the world: they do
not come back if the jar is put back. Its stored data in `data/` is kept and used again.
