# Members: one account for a whole domain

> **These programs are not in the mod's jar.** Copy `examples/members/` from the project to `/pkg/<folder>` on a
> computer and run the program from there ([examples](../examples/README.md)). Commands below written as `name`
> mean `/pkg/<folder>/name.lua`, unless you put it on the path. `netsetup` does not install them.

`membersd` keeps the people of a domain. Mail, the phone exchange, chat, printing and web sites of that domain ask
it who someone is, so each person has one name and one password. It is an ordinary program on a computer in the
world: you can stop it, copy its data or replace it.

## Set it up

    /pkg/members/membersd.lua init acme.craft
    service enable membersd /pkg/members/membersd.lua

The computer which runs `init` needs the key of the domain. The first member you add is the owner.
Settings are in `/etc/membersd.cfg`; the data is under `/srv/members`.

## People

| Command | Does |
| --- | --- |
| `membersd add [name]` | add someone now |
| `membersd invite [name]` | a code and a link: single use, 7 days, 5 tries |
| `membersd people` | full-screen list: add, invite, suspend, remove, roles |
| `membersd list` | the same, as text |
| `membersd suspend\|resume <name>` | suspended people are signed out within a minute |
| `membersd remove <name>` | asks whether to keep their mail 7 days or delete it |
| `membersd passwd <name>` | set a new password |
| `membersd roles <name> ...` | `owner`, `staff`, `member` or your own words |
| `membersd open on\|off` | let anyone sign up (off by default, limited per computer) |
| `membersd journal` | who changed what, and when |

Names are 1 to 16 small letters, digits, `_` or `-`, starting with a letter. At most 500 people.
The last owner cannot be suspended, removed or lose the role. Invitations reserved for a name stop working when
its password is set or the member is removed.

## Services

On the members computer make a code (single use, 10 minutes), then type it on the service's computer:

    membersd code mail
    maild members join acme.craft <code>

The same works for `pbxd`, `ircd`, `printd` and `webd` (codes `phone`, `chat`, `print`, `web`). If the service runs
on the members computer itself, use `membersd local mail` instead. Restart the service afterwards.
`<program> members leave` goes back to local accounts only; `membersd keys` and `membersd drop <id>` take a
service's key away from this side.

- A member gets the mailbox `name@domain`, a phone number if wanted, and sign-in for chat, print and web sites.
- Local accounts keep working and win over a member of the same name.
- If `membersd` is away, members cannot sign in. Nobody is let in instead.

## Bank, shop, provider and web host
The same account works there. On each of those computers, with a code from `membersd code web`:

    bank members join acme.craft <code>      (also shop, isp, hostd)

Restart the program. Settings (`/etc/bank.cfg`, `/etc/shop.cfg`, `/etc/isp.cfg`, `/etc/hostd.cfg`):
`members = false` switches members off; `signInWith = "members.other.craft"` also offers "Sign in with" that
domain (off unless set; those people are customers only, as `name@their.craft`).

- A local account of the same name always wins, and nobody can open a local account under a member's name.
- The owner's name of a bank, shop or provider can be used only by a member who has the role `owner`.
- Web host: a member's site is theirs by name, without a second password; it is chosen at first sign-in.

A name which is removed and later given to someone else brings nothing with it at the bank, shop, provider and web
host: roles, phones, standing orders, orders, hosting offer and web space stay behind (`since`, the second the member was
added, tells them apart). Money left under the name is frozen; the bank's owner moves it away with a correction, and
the new member can then sign in. The old web space stays until the host's owner removes it. Roles given inside your
own `trunkline.app` sites are kept by name: take them away when you remove a member.

## Web pages

Members see `https://members.acme.craft/account` (password, phones which were set up) and `/join` (invitations). Alone on a
computer, `membersd` serves these itself. Beside `webd`, give the site a padlock for the domain and run
`membersd init` again, or `membersd mount <site dir>`.

A site made with `site new` (trunkline.app) signs members in at its own `/signin`, so nothing is mounted into it. The
pages at `/account` and `/join`, and "Sign in with" from other sites, need a site of their own: a secure webd site
`members.acme.craft` in `/etc/webd.cfg`, then `membersd init` again. Until then add people with `membersd add`.

In your own site:

```lua
package.path = "/pkg/members/?.lua;" .. package.path
local members = require("accounts.members")
local site = members.site({ host = "shop.craft" })     -- host is needed for "Sign in with"

local person = site:check(name, password, address)     -- your own members
if person then site:signIn(request, response, person) end
local who = site:user(request, response)               -- nil after suspension
```

`members.users(dir)` behaves like `web.users(dir)` but also accepts members.

**Sign in with another domain:** `site:signInUrl(request, response, {host = "members.acme.craft", back = "/in"})`
gives the address to send the visitor to. On the page `/in`, `site:accept(request, response)` checks the answer and
returns `{name = "ada@acme.craft", domain, foreign = true}`.

## Codes by mail or text
Both are off unless the owner switches them on, at the members computer:

    membersd secondstep mail      (or phone, or off)
    membersd confirm on           (or off)

They are `secondStep` and `confirm` in `/etc/membersd.cfg`. The members computer sends the codes itself
([`verify`](LUA_API.md#verify)), so run `mail login` there once, or set up a number with `phone`.

- **Second step:** after the right password on the `/signin` page, a code is asked for too. It goes by the way you
  chose; a member who has no mail box or no number gets it the other way. If no code can be sent, nobody gets in that
  way: switch it off at the members computer.
- **Confirm:** the account page offers **Confirm my mail** and **Confirm my number**. A member's record then notes which
  address or number they answered a code from; a changed number is unconfirmed again.

One address can ask for 10 sign-in codes an hour, and after 10 minutes without the code the password is asked again.
Confirming has tighter limits: 4 an hour for an account, 6 for an address and 20 for everybody together.

The desk's web sign-in does **not** ask for a code, not even of owners and staff: there a password alone is enough.

It is only the web sign-in of `membersd`: mail, phone, chat, print, a site's own `site:check` and joining by invitation
work as before. It is also a weak second step against somebody who already has the password, because the same password
opens the member's mail and registers their number.

## Set up a phone

On the account page (or right after joining), **Set up my phone** shows a link for the cellphone which shows the
page: good once, for 10 minutes. The phone offers the member's number (if `pbxd` has joined) and the person
confirms. It then holds a password of its own for the phone exchange. It works only for that service and not for
web sign-in, survives a change of the member's password, stops while the account is suspended, and is removed on
the account page (**Remove phone**, or **Remove phones**). At most 5 phones per member. The phone looks for the
exchange under the members' domain. Mail is not set up on a phone: a phone reads mail only through a website made
for it.

The page exchange is `POST /account` over https with a JSON body: `{op = "look", code}` answers
`{ok, domain, name, number?, full}`; `{op = "take", code, number}` answers
`{ok, domain, name, number? = {number, account, password}}`. Refusals are `{ok = false, code}`. Only the code counts, no cookie; at most 10 requests a minute
from one address, and wrong codes are limited.

## Protocol

Secure stream, port 4433: one JSON line each way. A request is `{id, op, time, body, sig}`; `body` is JSON text and
`sig` is the Ed25519 signature, with the service's key, of
`"trunkline-members-v1\n" .. host .. "\n" .. op .. "\n" .. time .. "\n" .. body`.

| op | body | reply |
| --- | --- | --- |
| `join` | `service, code, key` | `id, domain` |
| `challenge` | `account, service` | `salt, iterations` |
| `verify` | `account, service, server, nonce, proof` | `name, display, roles, number, tag, since` (web only) |
| `list` | `service, since` | `seq, full, people, removed` |

`proof` is the usual challenge login. A key works only for its own kind of service. Times more than 60 s off are
refused, and requests are rate limited.

## What the server owner can see

Names, display names, roles, numbers, password verifiers, those of set-up phones (PBKDF2, never passwords) and the journal. A web form
sends the password over https to the site, which can see it: sign in only on sites you trust, or use
"Sign in with", where only the members server sees it.
