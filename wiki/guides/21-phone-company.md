---
title: Run a phone company
purpose: What an exchange does, a tower, SIM cards, and calls to other companies.
keywords: phone company, exchange, numbers, sim, disk drive, tower, mast, carrier, verified, billing
group: Phones
---

<!-- extras -->
A phone company is one program, `pbxd`, on a computer of yours: the exchange of [phones](guide:phones). It hands out numbers, introduces callers, keeps texts for phones which are off and forwards calls. The mod has no prices; what you charge is between you and your customers.
<!-- /extras -->
<!-- no-extras -->
A phone company is a program on a computer of yours, the exchange of [phones](guide:phones). **The mod brings none, so you write it**, from the [telephone protocol](doc:protocols/phone.md). Phones which are close enough [call each other without it](guide:phones#without-an-exchange); numbers which work anywhere, sign-up and texts which wait need your program.
<!-- /no-extras -->

<!-- extras -->
## Start the exchange
<!-- /extras -->
<!-- no-extras -->
## The exchange
<!-- /no-extras -->

You need an [[computercraft:computer_advanced]] with a [[network_interface]] on your network, a [fixed address](guide:networks#addresses) for it (say `10.0.1.20`), a [domain](guide:domains) and a [[registry_node]].

On the computer which holds your domain, point a name at the exchange:

<!-- command: phone-name -->
```
domain set town.craft phone A 10.0.1.20
```

<!-- extras -->
Then, on the exchange computer:

1. Run `pastebin run 9J8g5YaS exchange`.
2. Start it up, and press Enter at its questions for numbers 1000 to 1999, two per phone:

<!-- command: pbx-init -->
```
/pkg/exchange/pbxd.lua init phone.town.craft
```

3. Make it start by itself:

<!-- command: pbx-service -->
```
service enable pbxd /pkg/exchange/pbxd.lua
```

4. If another computer registered your domain, copy its `/.trunkline/keys/town.craft.key` to the same place here; whoever has that file owns your domain. Then run this, so that your calls and texts carry a check mark:

<!-- command: pbx-cert -->
```
/pkg/exchange/pbxd.lua cert
```

Keep the computer loaded with a [[server_rack]]. While it is down there are no calls by number, no new numbers and no texts to phones which are away. A call already connected carries on.
<!-- /extras -->
<!-- no-extras -->
Your program listens for datagrams on port 5060 (`require("trunkline.net").udp(5060)`) and answers these messages; their fields are in the [protocol](doc:protocols/phone.md):

| Message | Your program |
|---|---|
| `SIGNUP` | gives the phone a number and keeps its password scramble (optional) |
| `REGISTER` | checks the password and remembers the phone's address |
| `INVITE` | tells the callee's home router who is coming (`INTRODUCE`), then answers the caller with the callee's address |
| `MESSAGE` | passes a text on, or keeps it until the phone is back |

The introduction is the part people forget: without it calls between houses ring in silence. Keep the program running as a [service](guide:programs#keep-it-running), on a computer with a [[server_rack]].
<!-- /no-extras -->

## Coverage

Wi-Fi does for one building. For a town:

1. Place a [[radio_tower]] and stack [[tower_mast]] blocks on it: 128 blocks of range, 64 more each, 16 at most.
2. Run a cable to the foot of the tower itself.
3. Open the tower, **Channel**: give it a name such as `TownNet`, a password, and under **Phone carrier** your exchange, `phone.town.craft`. Phones which join can now press **Get a number**.

![A radio tower with masts](scene:radio-tower-masts)

On a [provider's](guide:providers) network a phone is a customer like a house. If you serve paying customers only, switch each phone on with the [accounts program](guide:providers#letting-a-program-keep-the-books), by the address which the tower's **Devices** page shows:

<!-- command: accounts-phone -->
```
accounts new alice 10.0.2.10
accounts renew alice 30
```

<!-- extras -->
## Who gets numbers

By default anyone who can reach the exchange takes one. To decide yourself, run `pbxd signup off`, then `pbxd add 1100` for each customer, or hand them a SIM card. Type `/pkg/exchange/` before these commands.

| Command | Does |
|---|---|
| `pbxd signups`, `pbxd counts` | who signed up; calls and texts per number |
| `pbxd suspend 1001`, `resume 1001` | cut off and restore, for the customer who has not paid |
| `pbxd replace 1001` | lost phone or card: the old sign-in stops working |
| `pbxd queue 800 Desk 1000 1001` | callers to 800 wait for whoever is free |
| `pbxd menu 500 1 1000 Shop` | "press 1 for the shop" |

`pbxd --help` lists the rest: ring groups, pickup, forwarding rules and short prefixes.
<!-- /extras -->

## SIM cards

<!-- extras -->
A SIM card gives a new customer everything at once. Put a CC: Tweaked disk drive directly against the exchange computer, a blank [[sim_card]] in the drive, and run:
<!-- /extras -->
<!-- no-extras -->
A SIM card gives a new customer everything at once. Put a CC: Tweaked disk drive directly against your computer and a blank [[sim_card]] in the drive.
<!-- /no-extras -->

<!-- extras -->
<!-- command: sim -->
```
/pkg/exchange/sim.lua
```

It asks for the number (Enter takes the next free one), a name, Wi-Fi names and passwords, a home page, contacts and up to 4 apps to offer. Enter skips a question. The customer [puts it in their phone](guide:phones#get-a-number). `sim read` and `sim erase` look at a card or blank it.

![The sim program asking its questions](screen:sim-wizard)
<!-- /extras -->
<!-- no-extras -->
Write one from a program with the card in the drive, or with the built-in command `sim write 205 --account 205 --password secret --exchange phone.town.craft`. The account and password must be ones your exchange accepts. A program can add the rest:

```lua
local sim = require("trunkline.sim")
sim.write(sim.findDrive(), { number = "205", account = "205", password = "secret",
  exchange = "phone.town.craft", name = "Cora",
  wifi = { { name = "TownNet", password = "mobile123" } },
  contacts = { { name = "Help desk", number = "1000" } } })
```

The customer [puts it in their phone](guide:phones#get-a-number).
<!-- /no-extras -->

## Other companies

<!-- extras -->
A second player sets up their own exchange under their own domain, for example `phone.north.craft`, and runs `cert`. If both networks can reach each other (one network, or [two linked providers](guide:providers#linking-two-providers)), your customers dial `1000@phone.north.craft` and it rings, with a check mark. Texts go the same way. `pbxd trunk 9 phone.north.craft` makes a short prefix for it.
<!-- /extras -->
<!-- no-extras -->
Another player's exchange has its own domain, for example `phone.north.craft`. Your customers dial `1000@phone.north.craft` and your program answers with a redirect to that exchange, which the [protocol](doc:protocols/phone.md) describes. The two networks must reach each other ([two linked providers](guide:providers#linking-two-providers) do).
<!-- /no-extras -->

Your tower can also serve their customers without sharing its password: set it to **Customers of your carriers**, add `phone.north.craft` and, if you sold them only so much, a speed and data limit. A phone is then let in by its SIM, which must have registered once with its exchange over Wi-Fi or an open tower first. <!-- no-extras -->Their exchange has to issue the pass at registration.<!-- /no-extras --> This replaces the password, so add your own exchange to the list as well.

<!-- extras -->
## Your own rules

The exchange asks `/srv/pbxd/hook.lua` before a call or text, and tells it afterwards what was used. Use it to bar numbers, limit calls or write a bill:

```lua
-- hook.lua: bar one number, limit calls to 10 minutes, write down what was used
local barred = { ["1002"] = true }
return {
  ask = function(q)
    if q.from and barred[q.from] then return false, "barred" end
    if q.kind == "call" then return { allow = true, maxSeconds = 600 } end
  end,
  used = function(u)
    local h = fs.open("/srv/pbxd/used.txt", "a")
    h.writeLine(("%s %s %s"):format(u.kind, tostring(u.from or u.number), tostring(u.to or u.state)))
    h.close()
  end,
}
```

Calls made straight to an `ip:` address never reach your exchange, so it cannot bill them. To move the company to another computer, copy `/etc/pbxd.cfg`, `/srv/pbxd` and the domain key, and point the name at it.
<!-- /extras -->
<!-- no-extras -->
Whatever rules and prices you have live in your own program. Calls made straight to an `ip:` address never reach it.
<!-- /no-extras -->

<!-- extras -->
## Writing your own

An exchange of your own is a program which listens for datagrams on port 5060 and answers `REGISTER`, `INVITE` and `MESSAGE` (and `SIGNUP`, if phones may take numbers), as the [telephone protocol](doc:protocols/phone.md) describes. Before it answers a call it must tell the other phone's home router who is coming (`INTRODUCE`), or calls between houses ring in silence.
<!-- /extras -->
