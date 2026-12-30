# Peering protocol v1

Two providers tell each other which public blocks they reach. Stream 7179, framing as in README.md. Every message has
`op` and `id`; there are no replies except as listed. Lua chooses what to announce and prefer; the router checks the
link, the origin, loops, expiry and transit.

## Before the connection

Both sides agree: the neighbour's number, the link (own router side and the neighbour router's address on it), the
address of its peering computer and a shared secret. Each border router has its provider number (`set({ provider = asn })`) and
an address on the link port (for example a /30). Nothing crosses a link between two owners by itself, so each side
first installs one route to the other's peering computer (a /32 inside that provider's own block, path {its number}).
The lower number connects; the other listens.

## Order

| step | from | message |
|---|---|---|
| 1 | caller | hello {asn: integer, name: string, nonce: 32 hex} |
| 2 | listener | hello {asn, name, nonce, proof: 64 hex} |
| 3 | caller | open {proof: 64 hex, session: 1..64} |
| 4 | listener | accept {session} |
| then both | | announce, withdraw, keepalive, each with session and seq (1, 2, 3, ... per side) |
| any time | either | error {code, message}, close {reason} |

proof = hex HMAC-SHA256(secret, "trunkline-peer-v1\n<role>\n<own asn>\n<the other's nonce>"), role `listen` in step 2
and `dial` in step 3.

`announce` {routes: list of {prefix: "a.b.c.d/n", originAsn: integer, path: 1..16 integers beginning with the sender,
ttl: seconds 60..86400}, snapshot?: true on the first, more: boolean}. The first table may take several messages;
nothing of it is used until one says `more` false. Later ones add or replace. `withdraw` {prefixes: list}.
`keepalive` every 10 s when there is nothing else. After 30 s of silence the connection and everything learned on it
is dropped. A route whose path holds the receiver's number is ignored. At most 256 routes.

A new connection replaces the old one and starts with a whole table. A provider re-announces everything before half
the ttl passes.

## A backup link

Two neighbours may have a second link. It is not part of the protocol on the wire: each side installs what it learned
twice, under two peer ids, because one batch cannot hold a prefix twice. In <!-- extras -->examples/provider/peer.lua<!-- /extras --><!-- no-extras -->a peering program<!-- /no-extras --> a peer's
optional `backup = { port = "up", nextHop = "10.250.0.6", preference = 50 }` installs the same prefixes, the route to
the peering computer among them, as `as<asn>-b` over that port with the lower preference, and every transit rule names
the `-b` id as well. The router passes over routes whose link is down, so traffic and the control connection move to
the backup. If the connection drops anyway it is made again over the backup; meanwhile the last whole table stays
installed on the backup for 60 s. Both sides must configure the link.

## Transit

Announcing a learned route is an offer to carry traffic there: do it only towards a neighbour that a transit rule
allows, and install the rule with `setRules({ transit = { revision =, rules = } })`. The router refuses traffic between two neighbours without one.

## Error codes

denied (unknown number or wrong proof), bad_request, unsupported_version, unknown_op, sequence (a gap or another
session), limit (too many routes).

## Examples

`announce`, good:

    {"v":1,"op":"announce","id":"71","session":"5e0f9a1b2c3d4e5f","seq":1,"snapshot":true,"more":false,"routes":[{"prefix":"20.0.0.32/27","originAsn":64513,"path":[64513],"ttl":3600}]}

Bad: seq 3 after 1 (error sequence). Bad: `"path":[]` (error bad_request).

`hello`, good: `{"v":1,"op":"hello","id":"1","asn":64512,"name":"Acme Net","nonce":"0f1e2d3c4b5a69788796a5b4c3d2e1f0"}`.
Bad: no `nonce`; an `asn` with no agreement (both: error denied).
