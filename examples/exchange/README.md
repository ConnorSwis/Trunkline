# Telephone exchange

A complete telephone company as player programs: numbers, sign-up, calls, groups, queues, menus, forwarding, texts,
verified callers, SIM cards and a billing hook. It is not part of the mod's jar. The wire protocol is
docs/protocols/phone.md.

| File | What it is |
|---|---|
| pbxd.lua | The exchange. `pbxd.lua --help` lists its commands |
| sim.lua | Writes a SIM card with a login of this exchange |
| pbx/ | Its modules: server, hook (`<data>/hook.lua`), cdr (call records), sim |
| desk/exchange.lua | Owner's desk section: copy to /etc/desk/ |
| tests/ | The suites it had in the mod; they still expect the old `pbxd` command on the path |

## Install

Copy this folder to /pkg/exchange on a computer (a disk will do; it is larger than `pkg publish` takes), then:

    /pkg/exchange/pbxd.lua init acme.craft
    /pkg/exchange/pbxd.lua add 100
    service enable pbxd /pkg/exchange/pbxd.lua

The computer needs a fixed address, and the domain must point at it: `domain set acme.craft @ A <address>`.
Phones and other exchanges then find it on port 5060. For another port, or to run it on another name, publish the
SRV record `_phone._datagram.acme.craft` as well (see [Services](../../docs/SERVICES.md#phones)). The folder keeps
its settings in /etc/pbxd.cfg and /srv/pbxd.

With shared accounts (examples/members, after `membersd use`): `/pkg/exchange/pbxd.lua members join <domain> <code>`, or on the same computer
`membersd local phone`. Accounts then carry numbers and "Set up this phone" hands out phone passwords.

## Settings: /etc/pbxd.cfg

A Lua table written by the commands. Every field may be left out.

| Field | Type, default |
|---|---|
| domain | name of the exchange, "" |
| port | 5060 |
| expires | registration lifetime in seconds, 120 (10..3600) |
| ringSeconds | 20 (5..45) |
| signup | {enabled, first, last, perAddress} |
| numbers | {[number] = {account, name}} |
| accounts | {[account] = {salt, verifier, iterations}}; made by `pbxd add`, never by hand |
| groups, queues, menus | {[number] = ...}; made by the commands |
| forwards | {[number] = {to, when = "always" or "fallback"}} |
| trunks | {[prefix] = {domain, strip}} |
| aliases, suspended | {[name or number] = true} |
| pickup, phoneForwards | false, true |
| hook, hookFail | file name in the data folder; "allow" or "refuse" |

## Commands in full

```
pbxd is the telephone exchange: it gives phones their numbers, connects calls and passes text messages on.

Start:
  pbxd init acme.craft    set the domain; asks about sign-up
  pbxd add 100            a number with a password you choose
  pbxd                    run it

Sign-up lets a phone or pocket computer get a number by itself. You choose which numbers and how many one computer may hold.
  pbxd signup             is it open?
  pbxd signup on|off
  pbxd signup range 1000 1999
  pbxd signup limit 2
  pbxd signups            who signed up
  pbxd remove 1000        take a number back

Texts for someone who is away wait at the exchange: at most 50 per number, for 7 days. You can see who they are from and to, not what they say.
  pbxd messages
  pbxd messages delete <code>
  pbxd messages clear <number>|all

'pbxd --help' lists groups, forwarding and links to other exchanges.

Verified callers: with the domain key on this computer
'pbxd cert' (offered by init) lets phones show a check
mark for your numbers. pbxd renews it by itself.

Queues hold callers until a member is free, longest waiting first. They see their place; nobody hears them.
  pbxd queue 800 Desk 100 101
  pbxd queue 800 wait 300
  pbxd queue 800 off

Menus ask the caller to press a number. A choice may lead to a number, group, queue or another menu.
  pbxd menu 500 text Acme. 1 shop, 2 bank
  pbxd menu 500 1 100 Shop
  pbxd menu 500 2 800 Bank

Pickup lets a group member take a colleague's ringing call by dialling *8 and the number.
  pbxd pickup on|off

Phones may set their own forwarding. Yours wins.
  pbxd forwards allow|deny
```
