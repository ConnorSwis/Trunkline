# Shared accounts

`membersd` keeps one account for a whole domain. Mail, chat, print, the exchange and web sites ask it through
`trunkline.accounts`, the hook the mod has for this. Another program of yours may provide accounts the same way.

| File | What it is |
|---|---|
| membersd.lua | The server and its commands (help.txt) |
| accounts/ | members, memberpages (sign-in pages), portal ("Sign in with"), signin, setup (phone codes), desk (section) |

## Install

Copy this folder to /pkg/members, then on the computer which keeps the accounts:

    /pkg/members/membersd.lua init acme.craft
    service enable membersd /pkg/members/membersd.lua

On every other computer which should use them, copy the folder too, then:

    /pkg/members/membersd.lua use
    <program> members join acme.craft <code>      (maild, ircd, printd, pbxd or webd; code: membersd code <kind>)

## The web pages beside webd

`/signin`, `/join` (invitations) and `/account` are put into the webd site whose host is the members host. A site made
with `site new` (trunkline.app) signs members in at its own `/signin`, so nothing is put into it, and it has no `/join`.
Then either add people with `membersd add`, or give the pages a site of their own, in `/etc/webd.cfg`:

    sites = { ["members.acme.craft"] = { root = "/srv/members-web", secure = true } }

keeping the sites already there. Then run `membersd init` again and `service restart webd`. `membersd invite` says so
while no join page is served.

`use` writes /etc/accounts.cfg: `{ module = "accounts.members", path = "/pkg/members/?.lua" }`.
