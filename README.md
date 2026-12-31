# <picture><source media="(prefers-color-scheme: dark)" srcset="art/logo/wordmark-dark.svg"><img src="art/logo/wordmark-light.svg" alt="Trunkline" width="420"></picture>

**Trunkline is a [CC: Tweaked](https://tweaked.cc/) add-on which adds the internet to Minecraft.** Domains, websites,
https, internet providers and phones, all made and run by players on their computers, on Minecraft 1.21.1 for Fabric and
NeoForge. It is an internet inside the game world: it does not connect to the real one.

The mod supplies the tools: cables, routers, Wi-Fi, names, telephones. A website, a mail server, a phone company or a
provider exists only when a player builds and runs it.

![A first network: two computers, a router and a registry node](wiki/images/scene/first-network-layout.png)

**Alpha** (0.4.0-alpha.1): tested by very few people, and worlds and programs may need changes between versions.
Back up your world. Download from CurseForge:
[Fabric](https://www.curseforge.com/minecraft/mc-mods/trunkline/files/10730081) or
[NeoForge](https://www.curseforge.com/minecraft/mc-mods/trunkline/files/10730113).
The jars are also on the [GitHub releases page](https://github.com/ConnorSwis/Trunkline/releases).

## What you can build

- Your own domain (`acme.craft`) with a website, also over https.
- An internet provider with paying customers.
- A telephone company, with cellphone apps, calls, texts, SIM cards and fax.
- Chat, mail, printing, payments, a bank or a shop.
- The networks under it all: routers, firewall rules, Wi-Fi and radio towers.
- Lockers with codes, redstone over the network, lamps and cable taps.

## Requirements

Minecraft 1.21.1 (Java Edition) and Java 21. Install one Trunkline jar, for your loader, on the server and on every
client.

| | Fabric | NeoForge |
|---|---|---|
| Loader | Fabric Loader 0.18.4+ and Fabric API 0.116.18+ | NeoForge 21.1.265+ (21.1 line) |
| CC: Tweaked | 1.122.0+, Fabric build | 1.122.0+, NeoForge build (its file says `forge`) |
| owo-lib | 0.12.15.4+1.21: every client, not the dedicated server | 0.12.15.6-beta.1+1.21: every client **and** the server |
| Simple Voice Chat (optional, for call audio) | 2.6.0+ | 2.6.0+ |

The only owo-lib for NeoForge 1.21.1 is a beta. Client and server must use the same loader.

## Install

1. Install your loader for Minecraft 1.21.1.
2. Put the mods of your column above, and the Trunkline jar (`trunkline-fabric-1.21.1-0.4.0-alpha.1.jar` or
   `trunkline-neoforge-1.21.1-0.4.0-alpha.1.jar`), into `mods`.
3. Start the game. Details, also for dedicated servers and voice: [Install](docs/INSTALL.md).

## First steps

1. Place a router, a registry node, two network interfaces, cable and two computers as in the
   [quick start](docs/QUICKSTART.md).
2. On a computer, run `help trunkline-start`.

The [wiki](wiki/README.md) has guides and a page for every block and item. The [documentation](docs/README.md) covers
programming and running a server.

## Examples

Server programs and site templates are not in the jar. On an in-game computer (CC: Tweaked's http API must be on):

```
pastebin run 9J8g5YaS              lists the examples
pastebin run 9J8g5YaS exchange     installs one
```

The same files are in [examples](examples/README.md).

## Good to know

- Only https and `secure.connect` are encrypted, and whoever runs the server can read everything in the world. Do not
  use real passwords.
- Trunkline opens no network ports. Simple Voice Chat, if installed, carries the audio over its own UDP port.
- No voice call between two real people has been tested. See [known limitations](docs/KNOWN_LIMITATIONS.md).

## Bugs and ideas

Open an issue in this repository with your loader, the versions, the log and the steps. Security holes: see
[SECURITY.md](SECURITY.md).

## Building

`scripts/build.sh` builds both jars (needs JDK 21 and JDK 25). See [Building](docs/BUILDING.md) and
[CONTRIBUTING.md](CONTRIBUTING.md).

Trunkline was designed and directed by ConnorSwis, with AI used heavily to write the code, docs and website.

## Licence

[MIT](LICENSE). Third-party notices: [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Trunkline is not affiliated with
Mojang or Microsoft.
