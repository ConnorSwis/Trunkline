---
title: Domains and DNS
purpose: Get a name such as acme.craft, point it at your computer and, if you want, answer for it yourself.
keywords: dns, domain, name, registry, record, subdomain, dnsd, ttl, cache, nslookup, mx, craft
group: Websites
---

Computers have addresses such as `10.0.1.10`; DNS turns a name into one. The list of who owns which name is kept by
the [[registry_node]]. Cable one to a router's network and it answers at `10.255.0.53`. More nodes add nothing: all of
them serve the same list for the whole world.

```
you -> Registry Node:
  where is acme.craft?
Registry Node -> you:
  10.0.1.10, or
  "ask the server at
  10.0.1.10" (and you do)
```

![The registry screen: an empty search field and the endings .craft, .net and .mc](screen:registry-find "Type a name under Find a name to see whether it is free")

## Get a name

1. On the computer which should own the name, type `domain register acme.craft`. It is free. The endings are
   `.craft`, `.net` and `.mc` unless the server changed them.
2. Point it at your server (`ip` shows the address): `domain set acme.craft @ A 10.0.1.10`. `@` means the domain
   itself. `netsetup` does both steps for you.
3. Check with `nslookup acme.craft`, which prints `acme.craft A 10.0.1.10 (300s)`.

**The key file is the ownership.** Registering writes `/.trunkline/keys/acme.craft.key` and the registry keeps only
the public half. Whoever holds the file can change the name, and if you lose it nobody can. Copy it to a floppy disk.
The server which answers for the name does not need it.

To give the name away, the new owner runs `domain key acme.craft` on their computer, then you run
`domain transfer acme.craft <the 64 characters it printed>`. To let another computer renew the name or edit its
records without being able to give it away, run `delegate` from `trunkline.registry` ([Lua API](doc:LUA_API.md)).

A name lasts 90 days of server running time, then 7 days of grace in which it stops answering but nobody else can take
it. The computer with the key renews it by itself while it starts or runs `service`, once less than a third is left.
By default one player can hold 32 names and one computer can register 16.

## Records and subdomains

You do not register `www.acme.craft` or `shop.acme.craft`. Owning `acme.craft` gives you all of them; add a record for
each one you want.

| Type | Meaning | Example |
|---|---|---|
| `A` | the address | `domain set acme.craft shop A 10.0.1.12` |
| `CNAME` | same as another name | `domain set acme.craft www CNAME @` |
| `MX` | which computer takes mail | `domain set acme.craft @ MX 10 @` |
| `TXT` | free text | `domain set acme.craft @ TXT open all day` |
| `SRV` | where a service runs (priority, weight, port, target) | `domain add acme.craft _chat._stream SRV 0 0 6667 @` |

`set` replaces every record of that name and type, `add` adds another, `unset` removes, and `domain records acme.craft`
lists them. A record for `*.pages` answers every name under `pages` which has none of its own.

> **A target without a dot at the end gets your domain added.** `MX 10 mail` means `mail.acme.craft`. But
> `MX 10 mail.acme.craft` becomes `mail.acme.craft.acme.craft`. Write the short form, or end a full name with a dot:
> `mail.acme.craft.`. This holds for CNAME, MX and SRV, in `domain` and `dnsd`.

## Caching

Each answer may be kept for its **TTL**, 300 seconds unless you set `--ttl` (5 to 86400). So a program may keep using
an old address for a few minutes after a change, and "no such name" is kept for 30 seconds. Restart the program to
forget. `nslookup` always asks afresh.

## Your own name server

For many names, or names which change often, run `dnsd` on a computer of yours and tell the registry to send questions
there:

```
dnsd init acme.craft 10.0.1.10
dnsd add acme.craft nas A 10.0.1.3
dnsd delegate acme.craft lab 10.0.1.4
service enable dnsd
domain ns acme.craft ns.acme.craft 10.0.1.10
```

`10.0.1.10` is the computer running `dnsd`. `delegate` hands `lab.acme.craft` to a further server. The last line must
run on the computer with the key, and takes the server's name in full. From then on the records stored at the registry
are ignored, so put every record into `dnsd` (`dnsd list` shows them). `domain ns acme.craft` with nothing after it
undoes this.

`dnsd` also looks up other names for computers which use it as their DNS server. Its settings are in `/etc/dnsd.cfg`.

## Good to know

- If the Registry Node is unreachable, new lookups and `domain` commands fail; numeric addresses still work.
- There are no reverse lookups, and the names you give devices on their screens are labels, not DNS names.
- A name proves nothing about who you are: anybody can register a free one. See [https](guide:https).
