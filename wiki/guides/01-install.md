---
title: Installing
purpose: Trunkline running on Fabric or NeoForge, single player or a server.
keywords: fabric, neoforge, mods folder, server, owo, version, voice, sodium, wrench, claim
group: Start
---

Trunkline is in alpha: back up your world. It is for Minecraft 1.21.1 with Java 21. The server and every player need the same loader and the same Trunkline version.

| Mod | Fabric | NeoForge |
|---|---|---|
| Loader | Fabric Loader 0.18.4 or newer | NeoForge 21.1.265 or newer |
| Fabric API | 0.116.18 or newer | not needed |
| CC: Tweaked | 1.122.0 or newer | 1.122.0 or newer (its file name says `forge`) |
| owo-lib | `0.12.15.4+1.21`, players only | `0.12.15.6-beta.1+1.21`, players **and server** |
| Trunkline | the file starting `trunkline-fabric` | the file starting `trunkline-neoforge` |
| Simple Voice Chat | 2.6.0 or newer, for call sound | 2.6.0 or newer, for call sound |

1. Put the files of your column in the `mods` folder.
2. Start the game. In creative mode everything is in the **Trunkline** tab.

![The creative inventory with the Trunkline tab open](screen:creative-tab)

With Sodium, use 0.6 or newer, or patch cables are not drawn.

On a dedicated server the settings appear in `config/trunkline.json` after the first start ([admin manual](doc:ADMIN.md)), and voice needs Simple Voice Chat's UDP port (24454) open. To update, [back up the world](doc:ADMIN.md#backup-and-restore) first. Worlds from before 0.4.0-dev.1 do not open.

<!-- extras -->
Phone exchanges, mail, chat, shops and other server programs are not in the jar. On an in-game computer, `pastebin run 9J8g5YaS` lists them ([the example programs](guide:examples)).
<!-- /extras -->
<!-- no-extras -->
The mod supplies the network and the tools. Phone exchanges, mail servers, shops and the like are [programs which players write](guide:programs).
<!-- /no-extras -->

Other mods are optional: their wrenches work ([list](doc:WRENCHES.md)), a CC: Tweaked monitor can show the browser, and card readers can [open lockers](doc:OTHER_MODS.md).

Next: [your first network](guide:first-network).
