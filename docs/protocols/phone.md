# Telephone company (PhoneWire v1)

Phones, desk phones and computers speak this to an exchange, which is a player's program<!-- extras -->; examples/exchange is a
complete one<!-- /extras -->. The exchange never carries audio: it tells the caller where to ring.

## Transport

Datagrams on 5060, one JSON object each, at most 8192 bytes. Fields of every message: `v` = 1, `m` (method), `call`
(8..36 of `[0-9a-f-]`), `seq` (integer >= 0). A reply repeats `call` and `seq` and names the request in `re`. A request
is resent after 500 ms, doubling to 4 s, and given up after 16 s; answer a repeat with the same reply.

A phone finds the exchange with the SRV record `_phone._datagram.<domain>`. The exchange stores the address and port a
registration came from and rings that; a new registration replaces it.

## Register

    -> {v, m:"REGISTER", call, seq, from:"205@acme.craft", account:"205", use?:"messages", features?, sim?}
    <- {m:"CHALLENGE", salt:hex, iterations:integer, nonce:hex, server:string}
    -> REGISTER with seq+1 and nonce, proof:hex
    <- {m:"OK", expires:seconds(10..3600), features?, pass?, records?}

proof = HMAC-SHA256(PBKDF2-HMAC-SHA256(password, salt, iterations),
"trunkline-auth-v1\nphone\n<server>\n<account>\n<nonce>"). A nonce is good once, for 30 s. Register again before
`expires`. `features.forward` = {to, when: "always"|"fallback"}.

Sign-up (optional): `{m:"SIGNUP", account?:number, salt, iterations, verifier}` -> `{m:"OK", number, account, domain}`
or ERROR closed, rate_limited, limit.

## Calls

    -> {m:"INVITE", call, seq, from, to:"206" or "206@other.net"}
    <- {m:"REDIRECT", targets:["ip:10.0.0.7:40000", ...] (at most 8), ringSeconds:5..45, id?:signed token}

The caller then sends INVITE to the targets itself; RINGING, OK, ACK, BYE, CANCEL, BUSY, DECLINE and KEEPALIVE (every
5 s, dropped after 15 s) are between the two phones. Ring at most 45 s; follow at most 4 redirects. Before answering
an INVITE the exchange may send QUEUED {position, text} or MENU {text, options:[{d, label}]} (the caller answers
DIGIT {d}).

## Introduce (required of every exchange)

A home router, and a closed network, let in nothing from an address the telephone has not written to. The exchange
therefore **must** tell each machine who is about to reach it, for every call and every fax it redirects.

    {"v":1,"m":"INTRODUCE","call":"7d3a9c10-22","seq":1,"caller":"ip:20.0.0.14:5060"}

| field | value |
|---|---|
| `v` | 1 |
| `m` | `"INTRODUCE"` |
| `call` | the call id; for a fax, its `id` |
| `seq` | the seq of the INVITE or FAX being answered |
| `caller` | `ip:` + address and port the caller's INVITE or FAX came from, as the exchange saw them |

- At most 256 bytes. `v`, `m` and `caller` must be exactly so, or the router ignores it.
- One datagram to each `ip:` target of the redirect, at the address and port that machine registered from, **before**
  the REDIRECT goes to the caller. Send it from the address the machine registers with. There is no answer and no
  resend; a new INVITE or FAX brings a new one. Telephones ignore the message themselves.
- A redirect to another exchange needs none: that exchange introduces the caller when it redirects.
- Home router: the caller's address may send to that telephone for 2 hours, from any port. Closed network without a
  home router (a phone with no service, exchange at a free address the phone wrote to in the last 20 minutes): only the
  named address and port, until 2 minutes without a datagram and at most 2 hours.
- A fax machine opens its receiving stream port to the sender itself once it has answered; introduce the sender for
  the datagram that asks.
- A customer still needs service with `voice` (or a free destination): an introduction is not service.

**When it is missing**, the machine never sees the INVITE or FAX. Nothing is refused back: the caller rings in
silence, gives up on that target after 16 s, and after the last one the call (or fax) fails with `timeout`. Machines
on the same network, or in the open, are reached without it, so this fault shows only across home routers.

## Texts

    -> {m:"MESSAGE", call, seq, id:8..36 [0-9a-f-], from, to, text:1..500 bytes, sentAt:ms}
    <- {m:"OK" or "ERROR", re:"MESSAGE", id, state:"delivered"|"stored", code?, message?}

To a recipient the exchange sends MESSAGE {id, from, to, text, sentAt, signed?} and repeats it until OK. Keep `id`
across resends, deduplicate by it, keep waiting texts for a limited time (the example: 7 days, 50 per number) and say
`full` when there is no room.

## Directory and fax

Stream 5060: one line `{"op":"directory"}` -> names of listed numbers and groups. FAX {id, from, to, pages, hash,
title, sentAt} is routed like a text but never stored: the exchange answers REDIRECT to the registered machine
(see [the fax guide](../FAX.md)).

## ERROR codes

invalid, denied, not_found, expired, rate_limited, closed, limit, no_call, too_large, full, unreachable, busy.

## Examples

Good: `{"v":1,"m":"INVITE","call":"7d3a9c10-22","seq":1,"from":"205@acme.craft","to":"206"}`
Bad: `"call":"A"` (too short, dropped). Bad: no `to` (ERROR invalid).

Good: `{"v":1,"m":"MESSAGE","call":"11aa22bb","seq":1,"id":"c0ffee0012","from":"205@acme.craft","to":"206","text":"hi","sentAt":1798329600000}`
Bad: `"text":""` (ERROR invalid). Bad: 600 bytes of text (ERROR too_large).
