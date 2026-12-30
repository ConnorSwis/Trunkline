# Provider

Two compact programs, one way among many to run an internet provider. Neither is part of the mod's jar.

| File | What it does |
|---|---|
| isp.lua | Accounts, free and prepaid plans, the access protocol (docs/protocols/access.md), service on the access router, registration at the registry |
| signup.lua | A sign-up web page: customers make an account and their line gets their name. Copy to /www/app/index.lua |
| peer.lua | Peering (docs/protocols/peering.md): exports, preference, transit rules, withdrawal on loss |
| isp.cfg, peer.cfg | Their settings: copy to /etc/ |

## Run

    cp isp.cfg /etc/isp.cfg        (edit it)
    service enable isp /pkg/provider/isp.lua /etc/isp.cfg
    service enable peer /pkg/provider/peer.lua /etc/peer.cfg

The computer stands beside its router. On the router's screen, page Computers, allow it (`lines` and `settings` for
isp.lua, `routes` and `settings` for peer.lua). Both set the router's provider number themselves. A link between two
border routers also needs an address on each port (for example a /30), set on the router's screen. Both programs retry by themselves and can start in any order. Logs:
`service logs isp`, /srv/provider/*/*.log.

## A customer's house

Run cable from a customer side of your access router to the house. The customer's home router on that cable finds its
internet side by itself and is one customer: the device id of its home router. Several houses may share the cable. To manage the router
yourself, place it, set a device password and switch "Managed by provider" on (its Access page) with a home password
for the customer.

## isp.cfg

| Field | Meaning |
|---|---|
| name | what customers see |
| domain | sign-in name; the computer holds (or may register) its domain key; becomes the router's portal |
| provider, prefixLength | registry name and block size (24..27); leave out not to register |
| router, routerPassword | which router peripheral; password if used instead of rights |
| mobilePlan | a plan with price 0 which every phone on this router's towers gets as soon as it joins, with no sign-in (again after a restart or a lost grant; home lines and lines of accounts are left alone) |
| signup, guests | customers may make accounts; free plans need none |
| terms | one line shown at sign-in |
| plans | list of {plan, name, price, downRate, upRate, bytes, seconds, data, voice, text}; rates are bytes a second, 0 none |
| setPortal, publish | false to leave the router's default plan or the DNS record to you |
| free | free address ranges put in the default plan, for example {"20.0.0.32/27"} |
| data, port | /srv/provider/isp, 7443 |

Credit is added by hand: `isp.lua credit sam 20`. A public block is used by giving a router port an address from it,
on the router's screen.

## peer.cfg

| Field | Meaning |
|---|---|
| asn or provider | own number, or the registry name to find it |
| export | own blocks to announce; default: all of the provider's |
| name, port, data, router, routerPassword | label, 7179, /srv/provider/peer, router peripheral |
| peers | {asn, address, port (router side), nextHop, secret, preference, backup? = {port, nextHop, preference}, export?, bootstrap?, peerPort?} |
| transit | {from, to, bothWays, prefixes?, rate?, ["until"]?}; `from` and `to` are neighbour numbers |
