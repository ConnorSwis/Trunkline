# Domain names

## The registry

A **registry node** must be connected to the network. It keeps who owns which name. By default the endings are
`.craft`, `.net` and `.mc`.

Right-click the node to use its screen: **Find a name** shows which endings are free, **My names** lists names
registered by your computers with the time left, and **Register** walks you through the commands below, with
copy buttons. Registering is done on a computer, which keeps the ownership key. Operators also see other
players' names there and can delete one (with a few seconds to undo).

## Register and publish

```
domain check acme.craft
domain register acme.craft
domain set acme.craft @ A 10.0.2.10
domain set acme.craft www CNAME @
domain records acme.craft
```

`netsetup` does the registration and the address record for you; behind a home router it asks first.

| Command | Does |
|---|---|
| `domain check <name>` / `info <name>` | availability / owner and lease |
| `domain register <name>` | claim it |
| `domain set <name> <host> <type> <value...>` | replace records of that host and type (`@` = the domain) |
| `domain add ...` | add another record |
| `domain unset <name> <host> [type]` | remove |
| `domain records <name>` | list |
| `domain ns <name> <host> <ip> ...` | delegate to your own name servers (none = remove) |
| `domain renew <name>` / `release <name>` | extend / give up |
| `domain key <name>` / `transfer <name> <key>` | show a public key / hand over |

Options: `--server <address>` (another registry), `--ttl <seconds>`.

Record types: A, CNAME, MX (`[priority] target`), SRV (`priority weight port target`), TXT, and NS through
`domain ns`. There is no AAAA: addresses are 32-bit.

A host or target **without a dot at the end** is inside your own domain: `domain set acme.craft @ MX mail` means
`mail.acme.craft`. Write a full name with the dot (`mail.acme.craft.`): without it, `mail.acme.craft` becomes
`mail.acme.craft.acme.craft`.

## Ownership key

The file in `/.trunkline/keys/` on the registering computer proves ownership. Copy it somewhere safe. Without
it you cannot change the name; anyone who copies it can. To move a name: run `domain key <name>` on the new
computer, then `domain transfer <name> <that key>` on the old one.

## Leases and limits

A name lasts 90 days of server running time by default. The owning computer renews it when it boots and while
its services run, once less than a third is left. Limits by default: 8 names per key, 16 per computer,
32 per player. The server can change all of this.

## Whose a computer is

Names and providers belong to a player. A computer on a cable belongs to who placed its network interface. A
computer on a wireless card belongs to the player who placed the turtle, or who holds the pocket computer; never
to the owner of the access point. A pocket computer handed to somebody else is the new holder's at once; laid down
or put in a chest, it stays with who held it last.

A wireless computer of nobody (a turtle no player placed, a pocket computer nobody has held since it started)
can register neither a domain nor a provider. An interface placed by a command or a dispenser is nobody's too: such a
computer may register a domain, which counts against no player, but not a provider.

## Your own name server

```
dnsd init home.mc 10.0.1.2
dnsd add home.mc nas A 10.0.1.3
dnsd add home.mc * A 10.0.1.9
dnsd delegate home.mc lab 10.0.1.4
dnsd remove home.mc nas
dnsd list
service enable dnsd
domain ns home.mc ns.home.mc 10.0.1.2
```

The last line, run on the computer that owns the name, sends lookups for it to your server. `dnsd` also
resolves other names for computers that use it. Settings are in `/etc/dnsd.cfg`.

The registry only names your server for a delegated domain; whoever is looking (a computer, a phone or another
`dnsd`) then asks your server itself. On a closed network, a name server beside your customers needs
service of its own, or your server's address on the router's free list, to ask name servers on other networks (on an
access router the owner's own wired computers need none).

Test with `nslookup <name> [type] [server]`.

## Helpers and automatic renewal

The owner of a domain may let another computer keep it. On the helper, `registry.delegateKey()` shows its key; the
owner calls `registry.delegate(domain, key, {renew = true, records = true})`, and the helper then calls
`registry.maintain(domain)`. At most 4 helpers; transfer and release stay the owner's and remove them all.
`autoRenew = {domains = true, certificates = true}` in `/etc/trunkline.cfg` controls what `service` renews.
See [the Lua API](LUA_API.md#registry).
