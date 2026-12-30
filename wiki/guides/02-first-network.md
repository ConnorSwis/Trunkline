---
title: Your first network
purpose: Two computers which reach each other, with Wi-Fi and a cellphone.
keywords: start, begin, cable, router, ip, ping, wifi, access point, password, phone, pocket computer
group: Start
---

You need one [[router]], two [[computercraft:computer_advanced]], two [[network_interface]], some [[copper_cable]] and a [[registry_node]], which is what makes names like `acme.craft` work later.

![Seen from above: a computer, an interface, a cable, the router, a cable, an interface and a second computer, with a registry node on a third cable](scene:first-network-layout "The whole build")

1. Place the router. Run one piece of cable (or up to 64) from its west side, one from its east side and one from its north side.
2. At the far end of the west and east cables place a network interface.
3. **Sneak** and place a computer against each interface. Without sneaking you open the block instead.
4. At the end of the north cable place the registry node. The lights turn green.
5. Open a computer and type `ip`.

![The computer screen after typing ip](screen:computer-ip)

`addr 192.168.1.10/24` means the router gave it an address. If it says `addr none`, the interface is not touching the computer or a cable is a block off; fix it and type `ip renew eth0`.

6. From one computer, ping the other one's address:

```
ping 192.168.1.11
reply 192.168.1.11 100ms
```

A computer only runs while somebody is near. A [[server_rack]] in the same chunk keeps it going.

## Wi-Fi

7. Run cable from the router's south side to where you want signal and put an [[access_point]] against the end, on a floor, wall or ceiling. It reaches 24 blocks, through walls.
8. Right-click it, open **Network**, type a **Network name** (`Home`), choose **Password** under **Security** and save. Until you set one, anyone can join.

![The access point Network page](screen:access-point-network)

9. Hold a [[cellphone]], right-click, open **Settings**, **Networks**, tap `Home`, type the password and press **Connect**. The bars at the top show signal, and the phone rejoins by itself from now on.

A pocket computer joins too: craft it with a [[wireless_nic]], hold it, run `netsetup` and pick your network.

Next, [put up a website](guide:websites), [get phone numbers](guide:phone-company), or read [how networks work](guide:networks).
