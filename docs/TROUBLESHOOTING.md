# Troubleshooting

Start with: the **Network Analyzer** on the block, `diagnose <name> [port]` on a computer, or
`/trunkline diagnose <pos>`.

## Reading the lights

The same colour means the same on every device, and each has its own rhythm, so the colour is not needed to tell
them apart. The lights follow what is really connected, within about two seconds; a missing address or a silent
exchange is given five seconds before it turns red. For blue and red, open the device: the line at the top of its
screen says what is wrong and what to do. The Network Analyzer says the same.

| Light | Looks | Means |
|---|---|---|
| Off | dark | Not linked, switched off or unused. |
| Blue | one slow blink | It works, but still needs setting up. |
| Green | steady | Linked and well. |
| Amber | quick flicker | Traffic in the last second. |
| Red | slow double blink | A problem you have to fix. |

| Device | Blue | Red |
|---|---|---|
| Network interface | never | no address, address used twice, the rack here is full |
| Switch | never | never |
| Router | a cabled port has no address, or every cabled port is off | address used twice, or a port without DHCP where a device waits for an address |
| Server rack | never | rack limit reached, another rack runs the chunk, not allowed in this dimension |
| Access point, radio tower | no router behind it | never |
| Backbone terminal | cabled but not paired | the other terminal is gone |
| Registry node | no router, or no names yet | never |
| Desk phone | no number | no address, or the exchange refuses or does not answer |
| Fax machine | no number | as the desk phone; out of paper or ink or a full output while a fax waits |

A radio tower with masts also has a red lamp on its highest mast, which blinks slowly whenever the tower is not
off. It warns flyers and is not a fault; the status lamp is on the front of the block at the tower's foot.

## Problems

| Problem | Try |
|---|---|
| `No such program` for `bank`, `shop` or `isp` | They are not in the jar: copy `examples/business/` to `/pkg/business` ([examples](../examples/README.md)) |
| `no_transit` | A router on the way carries no traffic for others: ask its owner for an agreement. |
| `suspended` | A router or agreement on the way blocks you: ask the provider. |
| `loop` | Routes point in a circle: check the routers' static routes. |
| `carrier_denied` | The Wi-Fi admits only SIMs of some carriers. |
| `storage_full` | The server is short of disk ([what to do](LIMITS.md#when-the-disk-fills)). |
| `denied` from a locker | An attached computer: switch on **Computers next to it** on the locker's **Network** page. Over the network: check the key. |
| The game stops at startup with a message naming owo-lib | Install owo-lib for your loader in the `mods` folder: Fabric `0.12.15.4+1.21`, NeoForge `0.12.15.6-beta.1+1.21`. |
| A NeoForge server refuses a player who has owo-lib | Install the same owo-lib on the server. |
| The loader rejects the Trunkline jar or does not list it | Use the jar of your loader (`-fabric` or `-neoforge`), and only one. |
| A screen says **Needs attention** | Read the card below it and press **Fix** or **Show me**. |
| A screen only lets you look | You are not the owner or an operator. |
| One device cannot reach others | On the router's **Devices** and **Rules** pages, or the access point's **Devices** page, check it is not blocked. |
| A reserved address is not used | It must be inside one of the router's ranges; run `ip renew` on the computer or reboot it. |
| Cellphone problems | See the [cellphone guide](CELLPHONE.md#troubleshooting). |
| `ip` shows no interface | The interface must touch the computer (or be joined by CC wired modems). |
| No address | Cable reaches a router? Port enabled with DHCP on? Copper run over 64 blocks? Copper joined directly to fibre? Then `ip renew eth0`. |
| Name does not resolve | A registry node must be connected. `domain records <name>`, `nslookup <name>`. |
| Name registered, page does not load | `service status` on the server; its chunk must be loaded; record must hold its current address (`ip`; rerun `netsetup`). Check router firewall. |
| Server stops when you leave | Add a server rack in its chunk. `/trunkline rack list` shows why a rack is not working. |
| Cannot change a device | Only its owner or an operator. Programs also need the device password. |
| `domain` says denied | The key file is on another computer. |
| Wireless card finds nothing | Move within range; use the analyzer in the air. Check the password. |
| Backbone does not link | Pair with sneak + analyzer, or **Connect** on its screen; `backboneEnabled` must be on. |
| Phone not registered | Domain, account, password; `pbxd` running; SRV record published. |
| Call connects, no sound | Install Simple Voice Chat on server and clients; check voice chat is connected; open UDP 24454. |
| Microphone closed during a call | You walked more than 8 blocks away. Use the phone within 30 seconds. |
| Settings in `trunkline.json` ignored | Look for warnings in the server log; restart after edits. |

Error codes such as `no_route`, `timeout`, `refused` and `queue_full` are printed by the programs, usually with
a `Next:` hint.
