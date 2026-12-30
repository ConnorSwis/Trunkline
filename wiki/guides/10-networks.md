---
title: How networks work
purpose: What happens between two computers: cables, addresses, routers, forwarding, long links and speed.
keywords: cable, address, dhcp, switch, router, nat, port forward, firewall, rules, route, fibre, tower, backbone, nether, speed, move, wrench, reset
group: Networks
---

Computers send each other data through blocks. A computer plugs in with a [[network_interface]] touching it, or by radio with a [[wireless_nic]]. Cables carry the data, a **switch** joins several cables into one network, and a **router** joins different networks and passes traffic between them. Nothing reaches the real internet.

## Cables

| Cable | Longest run between two devices |
|---|---|
| [[copper_cable]] | 64 blocks |
| [[fiber_cable]] | 1024 blocks |
| [[patch_cable]] | copper, but lies flat on a floor, wall or ceiling |

Cables join face to face, never diagonally. Two different dye colours do not join, so you can run two networks side by side; an undyed cable joins any colour. Copper and fibre do not join each other: plug both into one switch or router to change over. A switch in the middle of a long line starts a new run. Devices which touch are linked with no cable.

Only routers, switches, access points, towers and backbone terminals pass traffic on. Everything else, computers included, is an end point, so you cannot daisy-chain through one.

## Addresses

Every connected computer has an address such as `192.168.1.10`. In `192.168.1.10/24`, the first three numbers name the network and the last one the device. A computer gets its address from the router by itself (**DHCP**), along with the router's own address (the **gateway**, where traffic for other networks goes) and where to look up names. Type `ip` to see them:

```
eth0 up wired dhcp
 addr 192.168.1.10/24
 gw   192.168.1.1
 dns  10.255.0.53
```

`addr none` means nothing has answered: the interface is not against the computer, the cable does not reach a router, or the router is waiting for you to approve the device. Computers joined by cable and a switch with no router need addresses typed by hand: `ip set eth0 static 10.0.1.20/24`.

Whatever others point at, such as a web server, should keep one address. On the router open **Devices**, press **Edit** beside it, switch **Reserve an address** on and type it, then run `ip renew eth0` on the computer.

## Router roles

A new router is a **home router**: every side but one is the same private network, `192.168.1.x`, and the remaining side leads outward. Change the role on the **Internet** page when you need something else.

| Role | Use it for |
|---|---|
| Home router | one house |
| Plain router | every side its own network, `10.x.y.x` |
| Provider access router | [serving other people's houses](guide:providers) |
| Border router | [joining two providers](guide:providers#linking-two-providers) |

Use a [[network_switch]] when you only need more sockets: it gives no addresses and filters nothing. Two routers cabled together are still two networks.

On every role except home, the **Ports** page lets you set each side's range, name it, or switch its DHCP off.

![The router Ports page](screen:router-ports "A plain router with two named sides")

## Letting somebody in

A home router hides the house behind one outside address and rewrites packets so that replies find their way back (**NAT**). It also means nobody outside can start a connection to a computer inside. To host something from home, open **Internet**, **Open a port**, choose **Stream** (web and most services), give the port (`443` for https) and the computer's address. Other houses then use your router's outside address.

## Blocking traffic

The **Rules** page takes **Block a device**, **Block a service**, **Allow only web** or a custom rule. Rules are read from the top and the first which fits wins; if none fits, the traffic passes. So an "allow the web server" rule must sit above the "block the office" rule. Rules only see traffic which crosses the router: two computers on one switch, or on two sides of a home router, are not filtered. [Who can do what](guide:security) has passwords and approval.

Routers on a shared cable learn each other's networks by themselves; you only add something on the **Routes** page for an unusual detour. That also means a stranger's router cabled to yours can reach you until a rule stops it. Home routers do not take part.

## Far places

Cables, routers and radios keep working in unloaded chunks. Computers do not, so a server needs a [[server_rack]]: it keeps its own chunk (F3+G shows the borders) and the eight around it running with nobody online. Each player can have 2.

For up to 1024 blocks run fibre, from a switch at each end. A [[cable_spool]] lays it for you, point to point. If the far end gets its own router and should be its own network, switch **Automatic addresses (DHCP)** off on one router's fibre side, or both hand out addresses there.

Radio needs no digging. An [[access_point]] covers 24 blocks and a [[radio_tower]] 128, plus 64 for each [[tower_mast]] on top, up to 1152. Range is a straight line; walls and weather do not matter. Two towers with the same channel name and password which are within each other's range become one network with no cable.

![Two radio towers far apart](scene:two-towers "Two towers with one channel and password link by themselves")

Cables and radio stop at the edge of a dimension. To reach the Nether or the End, cable a [[backbone_terminal]] in each dimension, then hold a [[network_analyzer]] and sneak-use it on one and later on the other. The pair acts as one long cable.

## Speed

Everyone using a link shares it. In KiB a second:

| Router upgrade | copper | fibre | what the router forwards |
|---|---|---|---|
| none | 16 | 256 | 64 |
| [[router_upgrade_advanced]] | 64 | 256 | 256 |
| [[router_upgrade_enterprise]] | 64 | 1024 | 1024 |
| [[router_upgrade_carrier]] | 64 | 4096 | 4096 |

A link runs at its slower end. All devices on one access point or tower share 32 KiB a second.

## Following a connection

A computer in a house opens `https://` on the provider's computer at `10.0.1.10`:

1. The target is not on the house's network, so the packet goes to the gateway, the home router.
2. The home router swaps in its own outside address and sends it up the street.
3. The provider's router checks that the sender is approved and not blocked, applies its rules, finds the side which leads to `10.0.1.10`, checks that the house has service, and passes it on.
4. The reply comes back the same way.

`traceroute` shows these hops, one line per router:

```
trace to 10.0.1.10
1 192.168.1.1 100ms
2 10.0.0.1 100ms
3 10.0.1.10 100ms
```

When it fails you get a word such as `no_route`, which [fixing problems](guide:problems) explains.

## Moving a device

Break a set-up device and it drops as one item which remembers everything: name, password, addresses, rules, customers, numbers, stored faxes and whatever is locked inside. Place it somewhere else and cable it up. A wrench from another mod turns a device, or picks it up with sneak-use. To make a device blank again, craft it alone in the grid, or press **Reset** on its screen.
