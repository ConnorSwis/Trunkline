# The checkout protocol (how a website takes money)

A site sends the buyer to the bank, the buyer approves on their own phone, and the site asks the bank for a
signed receipt. The site never sees a password and never believes anything but the signature. Any bank which
follows this page works with `biz.pay`, and any shop which follows it works with such a bank. The mod has neither:
`biz.pay`, the example bank and `biz.checkout` (the same bank side as a library for a bank of your own) are in the
project's `examples/business/` folder. Copy it to `/pkg/business`.

A bank is a web server on **https**, under a registered domain with a certificate. Amounts are whole numbers of
the bank's own unit (coins).

## 1. The site sends the buyer to the bank
```
https://<bank>/pay?to=<account>&amount=<coins>&order=<ref>&back=<address>&v=2&exp=<seconds>
```
| field | rule |
|---|---|
| `to` | the seller's account at this bank, small letters |
| `amount` | a whole number, 1 or more (`biz.pay` asks for at most 1,000,000) |
| `order` | 1 to 32 hex digits, chosen by the seller. Use a long random one: it names the payment |
| `back` | optional: `https://host/name`: https, no port, at most one path part, only letters, digits and `-` |
| `v`, `exp` | `v=2` and the last moment the payment may be made, in seconds since 1970, at most 30 days ahead. A bank refuses it afterwards. A link without them is an old one and is accepted as before |
| `what` | optional: a few words (40) the bank shows beside the price. It proves nothing |
| `deliver` | optional, `1`: the buyer was told the bank delivers. A bank which cannot must refuse |

The bank answers `400` to anything else. It has the buyer sign in at the bank, shows who is paid and how much,
and pays only after the buyer's own confirmation (the example asks the linked phone). Afterwards it offers the
link `<back>?order=<ref>`. Arriving there proves nothing: anyone can type that address.

`to` and `order` together name one payment. A bank never takes money twice for the same pair. A line paid with
an `exp` may be forgotten 7 days after it: a late retry is then refused because of its date. So a seller should
fetch receipts and make refunds in good time (`biz.ledger` keeps the newest 300 such lines longer).

## 2. The site asks for the receipt
```
GET https://<bank>/receipt?to=<account>&order=<ref>
```
- `404`: that order has not been paid.
- `200`, `text/plain`: a statement signed with the bank's certificate, purpose `receipt`, good for 600 seconds,
  with the payload `{iss = <bank>, order = <ref>, to = <account>, amount = <coins>, at = <time>}`.

A bank signs it with `trunkline.secure.sign(certificate, "receipt", payload, 600)`; a seller checks it with
`trunkline.secure.verifySigned(token, "receipt")`, which looks up the bank's key in the registry.

## 3. What the seller must check
The signature is good, the issuer is **your** bank, `order` is your reference, `to` is your account and
`amount` is the price you asked. Then mark the order as handed over **before** handing anything over, so that
nothing is given twice. Keep unpaid orders for a while: a buyer may pay and not come back at once.

## Goods which the bank delivers
A seller may keep its stock as items in its account at the bank. Then what is bought moves into the buyer's
account **in the same journal entry as the money**: both happen or neither. It takes three things.

**1. The account's owner names the site** which may deliver from it (the example bank: **More**, **Shop
delivery**, approved on the phone; or `shops = { account = "shop.craft" }` in its settings). Nothing the buyer's
browser carries can make a bank give items away.

**2. The bank asks that site what an order is**, over https, before showing the price and again before asking
the phone:
```
GET https://<site>/order?order=<ref>
```
- `200`, JSON `{"amount": 5, "what": "Diamond", "item": "minecraft:diamond", "count": 1}`. `amount` must equal the
  amount in the pay link. `item` is the item's name, followed by `@` and the inventory's `nbt` hash when it has
  one; `count` is 1 to 1728. Leave both out for a plain payment (pickup).
- `404`: the site knows no such order: a plain payment.
- Anything else, or an answer over 2 kB: the bank pays nothing.

The bank refuses when the account does not hold the items ("Sold out"), and shows the exact item and count on
the page and on the phone.

**3. The receipt is of another kind.** For a delivered order:
- `GET /receipt?to=&order=` answers `409`. There is no payment receipt, so a seller which knows nothing about
  delivery can never hand the goods over a second time.
- `GET /receipt?to=&order=&kind=delivery` answers a statement signed for the purpose `delivery`:
  `{iss, order, to, amount, at, item, count}`, or `404`.

Receipts for plain payments are as before. A refund of a delivered order returns the money only.

## Asking for one's stock
The named site may ask what its account holds:
`POST https://<bank>/stock` with a signed statement as the body, purpose `stock`, payload
`{iss = <site>, aud = <bank>, to = <account>}`. `200`, JSON `{"items": [{"key", "name", "count"}]}`; `403` when the
issuer is not the site the account names. No entry may be assumed present: an empty stock may come back as `{}`.

## With the kit
```lua
package.path = "/pkg/business/?.lua;" .. package.path
local pay = require("biz.pay").new({ bank = "bank.craft", account = "shop" })

local order, code, message = pay:request(5, { back = "https://shop.craft/paid",
  buyer = request.remoteAddress, info = { item = "cake" }, what = "A cake" })
-- send the buyer to order.url

local paid = pay:claim(request.query.order)   -- once, only when the receipt checks out
if paid then --[[ hand over paid.info.item; if that fails: pay:release(paid.ref) ]] end
```
If the bank delivered the goods, `claim` gives `nil, "delivered"`, and if the money was given back,
`nil, "refunded"`: hand over nothing. `pay:check(ref)` looks
without claiming, `pay:orders({ state = "paid" })` lists. One buyer may have 5 unpaid
orders, everybody together 200; an unpaid one is dropped after an hour (and after its `exp`), once the bank says
it was not paid.

### Handing over once, also when the buyer closes the browser
`claim` marks the order done **before** you hand over, so a stop in between loses the delivery. `fulfil` does not:
```lua
pay:fulfil(ref, { apply = function(order) return give(order) end,      -- true, or false and why (nothing given)
                  verify = function(order) return "done" end })         -- "done", "not_done" or "unknown"
while true do pay:resume(handler) sleep(30) end                         -- buyers who never came back
```
Without `verify`, an order stopped in the middle goes to `review` (`pay:review()`, `pay:resolve`).

## Refunds
The seller sends whoever does refunds to the bank:
```
https://<bank>/refund?to=<account>&order=<ref>&back=<address>
```
The rules for the fields are those of `/pay`. The bank only lets someone who may spend from `to` confirm it, and
pays the whole amount back to the account which paid. `GET /receipt?to=&order=&kind=refund` then answers like a
receipt, signed with the purpose `refund` (so it can never pass for a payment), or `404`. Check it before handing
anything over.

## Between two banks
Bank A keeps an ordinary account for bank B. To pay a customer of A from it, B sends
`POST https://<A>/settle` with one signed statement as the body, purpose `settle`, payload
`{iss = <B>, aud = <A>, id, to = <account at A>, amount}`. A accepts it only from a bank named in its own settings.
- `200`: a statement signed by A, purpose `settled`, `{iss = <A>, aud = <B>, id}`. The same id never pays twice.
- `409`: refused (no such account, not enough money in B's account); B gives its customer the money back.
- Anything else: B tries again later.

## Agreed charges (mandates)
The customer agrees once, at the bank and on their phone, that a seller may take up to `cap` in each period.
```
https://<bank>/mandate?to=<account>&ref=<1-32 hex>&cap=<coins>&every=<seconds, 3600 or more>&back=<address>&what=<40>
```
`back` is required: its host is the only one whose signed requests count for this agreement. All signed requests are
statements (`trunkline.secure.sign`) sent as a `text/plain` POST body, with `iss` = that host and `aud` = the bank.

| request | purpose, payload | answer |
|---|---|---|
| `POST /charge` | `charge`: `mandate, to, ref, amount, exp` | `200` a `receipt` as above; `409` one word: `cap cancelled funds frozen expired rate_limited conflict`; anything else: ask again with the same `ref` |
| `POST /mandate/status` | `mandate-status`: `to, ref` or `mandate` | `200` signed `mandate`: `{iss, aud, mandate, ref, payer, cap, every, used, state = "live"\|"cancelled"}`; `404` |
| `POST /mandate/cancel` | `mandate-cancel`: `mandate` | `200`; `404` |

A charge is the order `to`/`ref`: `/receipt` and `/refund` work on it, and the same `ref` is never taken twice
(asking again gets the receipt). `exp` is at most 30 days ahead. At most one charge a minute; the used amount counts
per period from the day of agreeing. A refund does not give the period back. The customer sees and cancels
agreements at `https://<bank>/mandate/cancel`.

A bank keeps the used amount in the same journal line as the money, so a stop cannot charge twice. A seller notes
a charge before sending it and repeats it with the same `ref` until it is answered (`billing:charge`).

## Events
A bank or seller which opens `trunkline.events` tells its own programs and subscribers: `payment.settled`,
`payment.refunded`, `payment.failed`, `mandate.created`, `mandate.cancelled`, `invoice.*`, `order.review`. These names are the
example's own: a program loads `biz.events` before it emits one or subscribes to one by its full name.
A bank built on `biz.checkout` passes `events` to it, and `accounts.uid(self, name)` so that an account and its
agreements stay with whoever holds the name.
Events carry references and amounts, never names of items or words anybody wrote. They are hints: check the order,
the invoice or the receipt before handing anything over.
