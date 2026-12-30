# Lua API (version 1)

The full reference of names, objects and events is made from `docs/api/`: see the API pages of the site, or
[api/generated/llms-full.txt](api/generated/llms-full.txt). Modules which only the mod's own programs use are left out,
each with a reason in `docs/api/pending.txt`.

<!-- extras -->
For completion, hover text and types in an editor, unpack
[api/generated/trunkline-lua-types.zip](api/generated/trunkline-lua-types.zip) and open the folder in VS Code with the
Lua extension (LuaLS): see [Writing programs in VS Code](../wiki/guides/40-programs.md#writing-in-vs-code). It covers these modules, the
peripherals and events, CC: Tweaked's own APIs and the example libraries.

Server parts are **not in the mod's jar**: accounts, the mail, chat, print, hosting and search servers, the desk and
the telephone exchange are folders in `examples/`, and so are the business modules. Where this page names one of
them, a program loads it with its folder on the search path, for example
`package.path = "/pkg/print/?.lua;" .. package.path` then `require("printing.server")`.
<!-- /extras -->

## Conventions
Failures return `nil, code, message`. Only wrong argument types raise errors. Payloads are byte strings.
Codes: `timeout refused reset closed unreachable no_route no_address ttl_expired host_down too_large
rate_limited limit in_use invalid denied not_found firewall queue_full link_down exists expired`.

Network failures can also be `loop` (routes point in a circle), `no_transit` (a router carries no traffic for others
without an agreement), `suspended` (a router or agreement on the way blocks the other side) and `carrier_denied`
(a wireless network admits only carriers' SIMs; no key helps). Stores and services also use `storage_full quota
conflict busy full review revoked used_up`.

Contents: [ports](#ports-and-addresses), [the `trunkline` global](#the-trunkline-global), [modules](#modules), [identity](#identity-and-call-records),
[events](#events-and-operations), <!-- extras -->[billing](#billing), <!-- /extras -->[carriers](#carriers), [hosting](#hosting),
[apps and notices](#web-apps-and-notices), [fax and printing](#fax-and-printing), [locker](#locker),
[peripherals](#peripherals).

Times are UTC epoch milliseconds (`os.epoch("utc")`), durations seconds, amounts whole coins.

## Ports and addresses

All inside the game. Any program which speaks them can replace ours.

| Port | For |
|---|---|
| 25 | mail (stream) |
| 43 | registry, one JSON line each way, also provider numbers |
| 53 | names (datagram) |
| 80, 443 | web, https |
| 631 | printing |
| 4433 | members (secure stream) |
| 5060 | phone exchange (datagram) |
| 5063 | wakes a phone for app notices |
| 6667 | chat |
| 7179 | peering between providers |
| 7443 | a line signing up (secure stream) |

Paths on a site: `/.trunkline/confirm/` phone confirmations, `/.trunkline/pkg/` shared packages, `/desk` the owner's
desk, `/.well-known/trunkline-app.json` and `/.trunkline/notify/` apps and notices, `/.trunkline/content` and
`/.trunkline/preview` site editing, `/signin`, `/join`, `/account` members.

## The `trunkline` global
Nothing here blocks. Most programs should use the modules below. Arguments, results and objects: API page `trunkline`.

`trunkline.apiVersion()`, `trunkline.interfaces()`, `trunkline.configure()`, `trunkline.renew()`, `trunkline.release()`,
`trunkline.routes()`, `trunkline.addRoute()`, `trunkline.removeRoute()`, `trunkline.datagramOpen()`,
`trunkline.datagramSend()`, `trunkline.datagramReceive()`, `trunkline.connect()`, `trunkline.listen()`,
`trunkline.accept()`, `trunkline.send()`, `trunkline.receive()`, `trunkline.shutdown()`, `trunkline.close()`,
`trunkline.socket()`, `trunkline.sockets()`, `trunkline.ping()`, `trunkline.trace()`, `trunkline.networks()`,
`trunkline.join()`, `trunkline.leave()`, `trunkline.phoneConfigure()`, `trunkline.phoneState()`,
`trunkline.phoneDial()`, `trunkline.phoneCalls()`, `trunkline.phoneHold()`, `trunkline.phoneHangup()`,
`trunkline.phoneMute()`, `trunkline.provision()`, `trunkline.limits()`. `trunkline.cryptoApi()` and
`trunkline.secureApi()` are internal; use `trunkline.crypto` and `trunkline.secure`.

A computer which changes settings over and over (`configure`, `join`, `leave`; asking for what is already set does
not count) gets `rate_limited` after 256 changes, then may make two a second.

There is no Lua call that answers a phone, resumes or joins a call, or opens a microphone.

### Crypto
API page `trunkline.crypto`. From the JDK; password hashing is rate-limited per computer.

`trunkline.crypto.randomBytes()`, `trunkline.crypto.sha256()`, `trunkline.crypto.hmacSha256()`,
`trunkline.crypto.equals()`, `trunkline.crypto.passwordHash()`, `trunkline.crypto.toHex()`,
`trunkline.crypto.fromHex()`, `trunkline.crypto.ed25519KeyPair()`, `trunkline.crypto.ed25519Sign()`,
`trunkline.crypto.ed25519Verify()`.

### Secure streams
TLS 1.3 over a stream socket, inside the game. Most programs want the `secure` module below. Nothing blocks:
`trunkline.secure.client()` and `trunkline.secure.server()` start the handshake and events say how it ended.
Certificates and signed statements: `trunkline.secure.issue()`, `trunkline.secure.verify()`,
`trunkline.secure.info()`, `trunkline.secure.sign()`, `trunkline.secure.tokenIssuer()`,
`trunkline.secure.verifySigned()`. Details: API page `trunkline`.

The padlock proves the domain. Server operators and anyone with file access to a computer can read keys and
data; plain connections are not encrypted; it does not protect real secrets.

### Events
Every event and its arguments is on the API page `Events` (and `trunkline_print_job id state printed pages`,
of the print server). Socket events are coalesced: drain the socket after each one, and poll state before
waiting.

## Modules
Load with `require("trunkline.<name>")`.

```lua
local net = require("trunkline.net")
local conn, code = net.connect("www.acme.craft", 80, 10)
if not conn then
  print("failed: " .. code)
  return
end
conn:send("GET / HTTP/1.1\r\nHost: www.acme.craft\r\n\r\n")
print(conn:readLine(10))
conn:close()
```

### net
Connections, datagrams and servers. API page `trunkline.net`.

`net.connect()`, `net.udp()`, `net.serve()`, `net.scheduler()`, `net.wait()`, `net.resolve()`,
`net.localAddress()`, `net.isAddress()`, `net.ping()`, `net.trace()`, `net.wrap()`, `net.raw()`.

### dns
API page `trunkline.dns`. There is no AAAA: addresses are 32-bit.

`dns.resolve()`, `dns.resolveHost()`, `dns.mx()`, `dns.srv()`, `dns.query()`, `dns.servers()`,
`dns.parseName()`, `dns.record()`, `dns.clampTtl()`, `dns.cacheInfo()`, `dns.flush()`.

### registry
Domain registration. Keys are stored in `/.trunkline/keys/`; whoever has the key owns the name. A helper computer
may be allowed to renew or set records (`delegate`); transfer and release stay the owner's. API page
`trunkline.registry`.

`registry.open()`, `registry.check()`, `registry.info()`, `registry.register()`, `registry.setRecords()`,
`registry.setNs()`, `registry.transfer()`, `registry.renew()`, `registry.release()`, `registry.owned()`,
`registry.autoRenew()`, `registry.keyPath()`, `registry.loadKey()`, `registry.createKey()`,
`registry.deleteKey()`, `registry.signingText()`, `registry.delegateKey()`, `registry.delegate()`,
`registry.delegates()`, `registry.maintain()`, `registry.unmaintain()`, `registry.maintained()`,
`registry.setAutoRenew()`, `registry.autoRenewSettings()`.

### http
Web requests to sites of the network, and a web server. API page `trunkline.http`. The CC `http` global is not
changed. Only `http://` and `https://` URLs of the game's network, no chunked transfer. `http.server(options)` is also
described in [WEB_DEVELOPMENT.md](WEB_DEVELOPMENT.md).

`http.request()`, `http.get()`, `http.post()`, `http.server()`, `http.cookieJar()`, `http.urlencode()`,
`http.urldecode()`, `http.parseQuery()`, `http.buildQuery()`, `http.parseUrl()`, `http.formatUrl()`,
`http.resolveUrl()`, `http.escapeHtml()`, `http.safeSegments()`.

### html
The small HTML subset the browser knows. API page `trunkline.html`; tags: API page `pages`.

`html.parse()`, `html.layout()`, `html.layoutText()`, `html.render()`, `html.formData()`, `html.imageSources()`,
`html.decodeEntities()`, `html.colour()`, `html.widgetText()`, `html.refresh()`.

### web
Sessions, accounts and forms. API page `trunkline.web`.

`web.sessions()`, `web.users()`, `web.form()`, `web.validate()`, `web.checkToken()`.

<!-- extras -->
### irc
A chat client. The protocol is IRC-style, not RFC compliant. When the server is busy it answers with numeric 263;
wait and try again. Not part of the mod: `chatd.irc` in `examples/chat/`, with the client program `irc`.

`irc.new()`, `irc.discover()`, `irc.parse()`, `irc.format()`, `irc.split()`, `irc.clip()`, `irc.lower()`,
`irc.validNick()`, `irc.validChannel()`.
<!-- /extras -->

### mail
The mail client. API page `trunkline.mail`.

`mail.open()`, `mail.receive()`, `mail.servers()`, `mail.loadAccount()`, `mail.saveAccount()`, `mail.forgetAccount()`,
`mail.parseAddress()`, `mail.parseRecipients()`, `mail.checkMessage()`, `mail.attachment()`, `mail.reply()`,
`mail.forward()`, `mail.encode()`, `mail.base64Encode()`, `mail.base64Decode()`, `mail.validText()`,
`mail.validName()`, `mail.safeName()`, `mail.truncate()`.

### phone
Telephone and text messages. API page `trunkline.phone`. Targets: `number`, `number@domain`, `ip:a.b.c.d[:port]`.
Signing of callers: SERVICES.md, "Verified callers".

`phone.configure()`, `phone.state()`, `phone.dial()`, `phone.hangup()`, `phone.mute()`, `phone.calls()`,
`phone.hold()`, `phone.directory()`, `phone.signup()`, `phone.sendText()`, `phone.receiveTexts()`,
`phone.exchangeHost()`, `phone.parseTarget()`, `phone.isNumber()`, `phone.isDomain()`, `phone.load()`,
`phone.save()`, `phone.findContact()`, `phone.addContact()`, `phone.removeContact()`, `phone.nameFor()`,
`phone.callerText()`, `phone.reasonText()`, `phone.describe()`, `phone.registrationText()`, `phone.tracker()`,
`phone.historyLine()`, `phone.newId()`, `phone.addText()`, `phone.findText()`, `phone.removeText()`,
`phone.unread()`, `phone.textLine()`, `phone.joinSurrogates()`.

### auth
Challenge login: `auth.register(password, iterations)`, `auth.verifier(password, salt, iterations)`,
`auth.proof(verifier, service, serverName, account, nonce)`,
`auth.respond(password, saltHex, iterations, service, serverName, account, nonce)`, `auth.nonce()`,
`auth.check(verifierHex, service, serverName, account, nonce, proofHex)`.

### store
Files written whole or not at all. API page `trunkline.store`.

`store.writeAtomic()`, `store.read()`, `store.readTable()`, `store.writeTable()`, `store.update()`, `store.open()`.

### items
Items and chests. A key is `"mod:name"` or `"mod:name@hash"`. API page `trunkline.items`.

`items.key()`, `items.split()`, `items.valid()`, `items.pretty()`, `items.stacks()`, `items.describe()`,
`items.names()`, `items.chests()`.

### log
API page `trunkline.log`. `log.open()`, `log.clean()`.

### ui
`ui.print(text, colour)`, `ui.ask(question, default)`, `ui.confirm(question, default)`,
`ui.choose(question, options, default)`, `ui.fail(message, code, hint)`, `ui.hint(code)`, `ui.why()`,
`ui.args(argv, valued)`, `ui.requireNetwork()`, `ui.size()`, `ui.colour(colour, background)`,
`ui.row(y, text, fg, bg)`, `ui.clear()`, `ui.reset()`, `ui.clip(text, width)`, `ui.toDisplay(text)`,
`ui.fromDisplay(text)`.

### secure
Secure connections, site certificates and signed statements. API page `trunkline.secure`.

`secure.connect()`, `secure.wrapServer()`, `secure.addCert()`, `secure.list()`, `secure.autoRenew()`,
`secure.newCert()`, `secure.loadCert()`, `secure.saveCert()`, `secure.certPath()`, `secure.ownerKey()`,
`secure.domainOf()`, `secure.flush()`, `secure.sign()`, `secure.verifySigned()`.

For a host elsewhere (a customer's domain) the site keeps its key and the domain's owner signs:
`secure.request()`, `secure.signFor()`, `secure.installCert()`, `secure.removeCert()`; `secure.delegate()`,
`secure.undelegate()`, `secure.delegations()` and `secure.sendCert()` keep such certificates renewed.

### trust
Who vouches for a secure site ([TRUST.md](TRUST.md)). API page `trunkline.trust`.

`trust.authorities()`, `trust.isTrusted()`, `trust.add()`, `trust.remove()`, `trust.saveEndorsement()`,
`trust.stored()`, `trust.identity()`, `trust.inspect()`, `trust.check()`, `trust.fetch()`, `trust.revoked()`,
`trust.cleanName()`, `trust.flush()`.

### authority
The requests of an authority, as `certd` uses them: `authority.new()`. API page `trunkline.authority`.

### confirm
A person confirms an exact text on their phone; nothing a program does can answer. Under `trunkline.app`,
`app:confirm()` is ready to use. API page `trunkline.confirm`.

`confirm.new()`, `confirm.verify()`, `confirm.message()`, `confirm.checkText()`.

Right-to-left letters are allowed. Minecraft may draw a number beside them in another order than it is written, so
keep amounts and names on lines of their own.

A phone whose PIN was reset, or a new phone, has a new key. Only a visitor who has signed in another way (password,
code) may put it in place of the stored one, and the site decides whether to.

<!-- extras -->
### Exchange hook
`<pbxd data>/hook.lua` lets your code allow or refuse calls, texts and faxes, and be told what was used. API page
`trunkline.hook.File`; the setting `hookFail` is in `trunkline.cfg.Pbxd`.

A hook decides only about what passes the exchange. It cannot stop phones which call each other directly by address,
calls to another domain made by a phone whose exchange does not answer at all, or a changed client which ignores
`maxSeconds`. A phone which its exchange answers `denied` does not try another way.
<!-- /extras -->

### verify
Check an email address or phone number by sending it a 6-digit code.

- `verify.start(target, options)` sends a code to `target` (`name@domain`, a number, or `number@domain`) and returns a
  request id. `options`: `name` (what the code is for, at most 40 characters, shown in the message), `by` (`"mail"` or
  `"phone"`, when the target does not say: digits count as a number), `mail` (an account as `mail.loadAccount()`
  gives), `phone` (settings as `phone.load().settings`), `password` (when the account's or number's is not saved),
  `signIn` (`true` only for a code you ask for after the person has given a right password).
- `verify.check(id, code)` returns `true, target, by` when the code is right. Spaces and dashes are ignored. Else
  `nil, code, message`: `invalid` (not 6 digits; not counted), `denied` (wrong), `expired`, `used_up` (used already or
  5 wrong tries), `not_found`.

The computer sends by itself, so set it up first: run `mail login` once, or set up a number with `phone`.
A code is good for 10 minutes and works once; a newer code to the same target with the same `name` ends the older one.
One target gets a code at most once a minute and 5 times an hour; one computer sends at most 60 an hour, over all its
programs (`rate_limited`). Codes asked with `signIn` are counted apart, with the same three limits, so that a public
program which has used up its share does not stop sign-ins. The limits and waiting codes survive a restart; codes are
kept only as salted hashes.

All programs of a computer share these limits, and `start` cannot tell who is asking. Where strangers can make your
program send, limit each visitor with `trunkline.limit` before calling it, or one of them can use up the codes of
everybody:

```lua
local asks = require("trunkline.limit").new(3, 3600)    -- keep this outside the request handler
if asks:take(request.remoteAddress) then
  id = verify.start(address, { name = "the club door" })
end
```

`start` answers the same whether or not anybody has that address or number. So it also returns an id, and nothing
arrives, when your account or number is sending too fast or your mail server holds too much of yours. It does report
other things wrong with your own computer (no account, server not answering); such a try still counts against the
limits. It takes longer when something is really sent.

**What a code proves:** that the person could read messages to that address or number at that moment. Nothing about who
they are, and nothing later. It never approves a payment: for that, and wherever it matters who is asking, use
[`confirm`](#confirm) (their own phone answers) or members sign-in (their password). Whoever runs the mail server or
phone exchange can read the code, and whoever knows a person's password for either can receive it.

```lua
local verify = require("trunkline.verify")

local id, why, message = verify.start("ada@acme.craft", { name = "the club door" })
if not id then error(message, 0) end
write("Code: ")
local ok, address = verify.check(id, read())
if ok then print(address .. " is in.") end
```

In a web page, keep the id in the visitor's session (`web.sessions`), never in a hidden field or the address: whoever
holds the id and can read the code passes for that request.

### print
Printing on another computer which runs <!-- extras -->`printd` ([Printing](PRINTING.md))<!-- /extras --><!-- no-extras -->a print server<!-- /no-extras -->. API page `trunkline.print`. Require it
under another name, so that the usual `print` stays.

`print.status()`, `print.submit()`, `print.job()`, `print.cancel()`, `print.quote()`, `print.release()`.

<!-- extras -->
### printing.server (examples/print)

The queue inside `printd`, for programs which run their own print server. With
`price` above 0 a job is held until the owner releases it: how it is paid is for your code.

With `local printserver = require("printing.server")`: `printserver.new()`, `printserver.serve()`,
`printserver.paginate()`, `printserver.normalise()`, `printserver.within()`, `printserver.command()`.
<!-- /extras -->

### limit, json, image, diagnose, service
API pages `trunkline.limit`, `trunkline.json`, `trunkline.image`, `trunkline.diagnose`, `trunkline.service`.

`limit.new()`; `json.encode()`, `json.decode()`, `json.array()`; `image.parse()`, `image.parseNfp()`,
`image.parseBimg()`, `image.kind()`, `image.blitRow()`; `diagnose.run()`, `diagnose.explain()`;
`service.enable()`, `service.disable()`, `service.start()`, `service.stop()`, `service.restart()`,
`service.status()`, `service.load()`, `service.names()`, `service.anyEnabled()`, `service.logPath()`,
`service.tail()`, `service.installStartup()`, `service.removeStartup()`, `service.supervise()`,
`service.bootId()`.

Modules ending in `server`, plus `demo` and `browserdata`, are internal to the shipped programs and may
change.

## Identity and call records

### Uids
Every member and every local web account has a `uid` which is never given out again. A name may be. Store the uid
for anything you keep about a person (roles, orders, grants) and show the name. API page `trunkline.id`.

Where the uid comes from:

- `members`: `person.uid`; `db:get(name).uid`, `site:uid(name)`, `db:wasRemoved(name)`, `site:wasRemoved(name)`.
- `web.users`: `users:uid(name)`, `users:wasRemoved(name)`. Removed names are kept in a file beside the accounts'
  folder, `<folder>.removed`.
<!-- extras -->
- `accounts.portal`'s `accounts` (examples/members): `accounts:person(name, tag, uid)` is nil when the name has another uid by
  now; `accounts:uid(name)`; `accounts:accept(session, token)` returns `name@domain, since, uid`.
<!-- /extras -->
- `app`: `c.user.uid`, `app:uidOf(name)`.
- Sign-in tokens carry `uid`.

### Roles of an app

`app:setRole` saves the uid with the roles (`"busy"` when a role has a holder who cannot be told just now). A successor to a name gets none of them. A role given to a name
nobody has yet goes to the first account which takes it.

### Older records

Roles without a uid go to whoever holds the name, unless that name was removed or given out again. Then they
grant nothing and the desk lists them under **Review**: **Give** or **Drop**. The list holds 100.

Your own programs may use the same list:

- `idreview.add({key = "order:12", name = "ada", what = "an order"})` (`"limit"` when 100 wait).
- `idreview.decision(key)` is `"grant"`, `"drop"` or nil. Act on it, then `idreview.clear(key)`.
- `idreview.list()`, `idreview.decide(key, decision, by)`.

### Call records

A phone tells its own exchange how long a call was connected (state of the call itself, hold counted apart):
when it is answered, every 60 s, and when it ends. Only when the exchange asked for records, and only for calls
which the exchange redirected: direct `ip:` calls have none. No words, sound or contacts are sent. One record
per leg; a transfer ends the leg as `transferred` and the new one names it in `prev`; conference legs say so.
When both sides report, the shorter talk time counts. A silent side is closed as `lost` after 150 s. A modified
client can report less than it used.

`cdr.open(dir, {events = e, clock = f, maxOpen = 64, maxClosed = 500, maxBytes = 65536})`

- `r:introduced(call, from, to)`: the exchange redirected this call.
- `r:report(message, number, {sid = , verified = })`: one `CDR` datagram from the registered contact of `number`.
- `r:tick()`: closes and writes what is due; returns the next time it has something to do, or nil.
- `r:flush()`, `r:get(call)`, `r:stats()`.
- `r:list({since = 0, max = 50, number = "600"})` returns `records, next, gap`. `gap`: older ones are gone.
- `r:attempted(call, from, to, result)`.
- `r:sid(number, holder)`: the subscriber id (16 hex) of this assignment; a new holder gets a new one.
  `r:release(number)`.

A finished record: `{seq, call, from, to, sid, at, ended, talkSec, heldSec, reason, conference, prev}` (`at` and
`ended` in milliseconds).

Events: `call.answered {call, from, to, sid?, at, verified}`, `call.ended {call, from, to, sid?, at, talkSec,
heldSec, reason, conference, prev?}`, `call.attempted {call, from, to, result}`. Events are hints; the record
is what counts.

Limits: 64 running records (more calls connect, unrecorded and counted), 500 finished or 64 KiB, 1024 numbers
with a subscriber id.


## Events and operations

Every failure below is `nil, code, message`. An event is only a hint: check the record it names (order, invoice,
journal, receipt).

### trunkline.events
Things which happened, told to your own programs and to other computers: API page `trunkline.events`. The
program which emits must also deliver (`e:deliver()` in a scheduler loop); <!-- extras -->`pbxd`, `printd` and `webd` do it for
what they journal<!-- /extras --><!-- no-extras -->`webd` does it for
what it journals<!-- /no-extras -->, and `eventd` for whoever runs none of those. Only one program of a computer delivers a journal
at a time. Data carries no `text body page title password token secret` (your own `custom.` events may).
`critical` events are journaled, arrive at least once and in order per source; `status` events are memory only,
the latest per key, sent once and numbered separately.

Events of this area (`data`):
| type | data |
|---|---|
| payment.settled | ref, amount, payee, payer?, mandate?, invoice?, manual? |
| payment.refunded | ref, amount, payee, payer?, invoice? |
| payment.failed | ref, amount, code |
| invoice.created, invoice.approved, invoice.cancelled, invoice.fulfilled | invoice, subject, amount, period, due?, op? |
| mandate.created, mandate.cancelled | mandate, payee, subject, cap, every, by |
| order.review | op, kind, ref?, reason |
| service.activated, service.expired, service.revoked | grant, subject, what, until?, uses?, op?, reason? |
| text.accepted, text.delivered | id, from, to, bytes |
| customer.service, customer.used_up, customer.ended | router, device, name?, bytes?, ends?, state? |
| transit.changed, lease.changed | router, peer, state; base, carrier, state |
| link.down, link.up, link.congested, device.changed | device, port, reason; device, what, client? |
| fax.received, fax.sent | id, from, to, pages, hash, verified; id, state, ref?, to?, pages?, hash? |

`device.changed` has `what` = `config`, `client_joined`, `client_left`, or for a router's cable warnings
`provider_conflict` (another owner's provider holds the cable) and `two_dhcp` (a second router gives out addresses),
each followed by the same with `_ended`. The same words come in `trunkline_link_alert`, with the other router's id.
`router.info().warnings` reads what is wrong now.

### trunkline.hooks
API page `trunkline.hooks`. Kept as `custom.<name>` events: retries go hourly, and after 7 days the subscriber is
paused.

### trunkline.ops
Operations which must happen once, also across a stop: items moved, money paid. API page `trunkline.ops`.

`ops.open()`, then `run()`, `get()`, `review()`, `resolve()`, `room()`, `move()`, `settle()` and `forget()` of the
journal.

<!-- extras -->
## Billing

The modules in this section are in `examples/business/biz/` (`require("biz.pay")` with `/pkg/business` on the search
path), except `trunkline.access`, which is in the mod.

### biz.pay
- `pay.new{bank, account, data|db, events?, expires=3600}`
- `pay:request(amount, {back, buyer, what, info, subject, expires})`: link has `v=2&exp=`
- `pay:fulfil(ref, fn(order) -> ok, why | {apply, verify(order)})` -> `order, "done"`; codes `unpaid done delivered
  refunded review busy invalid`
- `pay:resume(handler?)` -> `handedOver, asked` (call at start and every 30 s)
- `pay:review()`, `pay:resolve(ref, "done"|"retry"|"refunded", by, note)`
- States: `new paid fulfilling review done delivered refunded`. `claim`/`release` work as before (and keep their old
  crash window).

### biz.billing
- `billing.open(dir, {pay?, events?, domain?, cert?})`
- `b:create{subject, amount, what?, due?, every?, info?}`, `b:get(id)`, `b:list(filter)`
- Invoice: `id subject amount what due every info approval(none|approved) settlement(open|paid|manual|refunded)
  fulfillment(none|fulfilling|review|done) cancelled period next ref paidTwice`
- `b:approve(id, subject)`, `b:link(id, back)` -> url, `b:settle(id)`, `b:settleManual(id, by, note)`,
  `b:fulfil(id, handler)`, `b:resolve(id, outcome, by, note)`, `b:cancel(id, by)`, `b:refundLink(id, back)`
- `b:mandateUrl{ref, cap, every, back, what}`, `b:mandate(ref)`, `b:charge(mandateId, ref, amount)` -> `"paid"` or
  `limit` (cap), `revoked`, `denied` (funds or frozen), `rate_limited`, `expired`, `conflict`, `busy` (same ref
  again); `b:stopMandate(mandateId)`
  Use a new ref for every charge; a finished one is kept at least 30 days.
- `b:tick()` -> next due time or nil. A repeated invoice starts its next period only when the last one is paid and
  fulfilled; none are made up.
<!-- /extras -->

### trunkline.access
Who may use what, for how long or how often: API page `trunkline.access`. A repeated `op` changes nothing and
succeeds: `grant` returns the grant which took that op, as it is now, **even if it has since run out or been
revoked**, so ask `check` whether it is good. A grant which is over is kept until its room is needed (500
grants); after that the same op grants anew, so keep your own record for anything older than your grants live.

<!-- extras -->
### biz.checkout (a bank of your own)
`checkout.handlers{ledger, approve, cert, domain, accounts, events?, name?, unit?, peers?, shop?, itemName?}`
-> `handlers, desk`. `accounts`: `web.users(dir)` (built-in sign-in) or `{exists(self,name), who(request,response),
uid?(self,name)}`. Put `handlers` on an https server, call `desk:run(scheduler)`. Paths: docs/PAYMENTS.md, plus
`/wait` and `/link`. `desk:sendToBank(id, from, peer, to, amount)`, `desk:tick()`, `desk:approved(id)`.
Money enters and leaves through your own code with `ledger:post`.

### biz.ledger
The books: one line in a journal for every movement, written before the call returns. Money is in whole coins.
`"cash"` stands for the world outside: a deposit goes from `"cash"` to an account, a payment out goes to `"cash"`, so
`balance("cash")` is minus what is owed and `"cash"` alone may go below zero. Other names are accounts, made by their
first movement; `ledger.TILL` (`"#till"`) and `ledger.FEES` (`"#fees"`) are two of them.

- `ledger.open(dir)` -> the books of a folder. Open a folder in one program only.
- `books:post(id, from, to, amount, memo, opts?)` -> the line, or **`nil, message`**: two results, no code, unlike the
  rest of this file. `opts`: `by` (who did it), `reason`, `fee`, `force` (also from a frozen account), `items`
  (`{ {from, to, key, count} }`, moved in the same line; then `amount` may be 0), `restore` (record what is physically
  so already, whatever the limits say), `expires` (seconds; refused after it), `exp`, `mandate`.
- **A repeated id moves nothing and returns the first line as success, whatever the new call says**: posting `x1`
  with 5 and then with 6 returns the line with 5. Use one id for one thing, and compare `amount`, `from` and `to`
  if it matters.
- A line: `{id, from, to, amount, memo, at}` (`at` in ms), and `items`, `by`, `reason`, `exp`, `mandate` where given.
- `books:entry(id)` -> the line with this id, or nil: whether something has happened. A journal is folded now and then:
  the newest 200 lines at least are whole, and an older line is remembered only when its id starts with `order-`,
  `refund-`, `settle-`, `open-`, `swap-`, `standing-`, `peer-` or `so-`, and without its memo (`old = true`). Start ids
  which you may post again much later with one of these.
- `books:balance(name, before?)` -> coins now, or just before a time (ms). `books:owed()` -> what is owed to all.
- `books:history(name?, count?, since?)` -> lines, **newest first**; `count` left out: all which are kept; `name` nil:
  of everybody. Only the lines since the last folding are there.
- `books.items:count(name, key)`, `books.items:of(name)` -> key -> count, `books.items:held()`: things held for people.
- `books:room()` -> whether the disk has room for new business. `books:intake(name)` -> `ready, accept` for
  `counter:takeIn` into that account.
- `books:addOffer(offer)`, `books:offersOf(name)`, `books:acceptOffer(id, who)`, `books:dropOffer(id)`: swaps.
- `books:freeze(name, by, reason)` (`reason` nil lifts it), `books:correct(id, from, to, amount, by, reason, held)`.
- `addStanding`, `standingOf`, `cancelStanding`, `runStanding`; `createBusiness`, `setPerson`, `businessesOf`;
  `addMandate`, `mandate(id)`, `findMandate(to, ref, from?)`, `mandatesOf(name)`, `charge(id, ref, amount, exp)`,
  `cancelMandate(id, by)`; `bind(name, uid)`, `rebind(name, uid, by)`, `stats()`.

## Parts of a business
Money, counters, trading and member sites are not part of the mod. One way to build them, as modules a program
brings along, is in `examples/business` of the source; `examples/business/PARTS.md` describes them.
<!-- /extras -->

## Carriers

Sizes are bytes, rates bytes a second; a missing limit is unlimited. Methods marked * and all writes need
`unlock(password)`.

### Router peripheral (`trunkline_router`)
Service, transit between routers, neighbours, blocked devices and link counts: API page `trunkline_router`. A router
keeps one record for each device id (a house is the id of its home router): name, reserved address, block, approval
and service (speed down and up, data left, end, `data`, `voice`, `text`). `setDevice` changes it; with a
`requestId` the change is on disk before the answer and the same request counts once. A record holds up to 1024
devices, 256 reserved addresses. In transit both directions share one meter and speed; the policy `default` follows
`rules().open`, so a closed router carries other routers only under an agreement. Free addresses always pass and are
never charged. Changes with a `requestId`: 64 at once, then 5 a second (`rate_limited`); nothing was changed, so
send the same request again. A request which was applied before is always answered.

### Programs control what screens control
What the screens of a router, switch, access point and tower show and change, a program can too: API pages of each.
`unlock` is what typing the password is; on a managed router the home password reaches the house only. Giving
computers rights stays with the player at the screen. Setters: 40 at once, then 10 a second per block
(`rate_limited`); changes with a `requestId` are limited by their own rule above, not by this one. No polling: the
event `trunkline_device` says what changed.

```lua
router.unlock("admin password")
local _, _, change = os.pullEvent("trunkline_device")
if change.action == "joined" then                          -- somebody plugged in
  router.setDevice(change.deviceId, { name = "New", address = "10.0.1.20" })
end
router.setDevice(change.deviceId, { down = 8000 })         -- what they get
router.setDevice(change.deviceId, { blocked = true })      -- did not pay
router.setDevice(change.deviceId, { blocked = false })
```

| Block | Read | Change |
|---|---|---|
| every block | `info()` | `set({ownerOnly=true})` |
| router, switch, access point, tower | `devices()`, `device(id)` | `setDevice(id, {name="Till"})`, `setDevice(id, false)` |
| router | `ports()`, `neighbours()` | `setPort("north", {name="Shop"})`, `setPort("north", false)` |
| router, fax machine | `access()` | `removeAccess(12)` |
| router, switch | `devices({only="waiting"})` | `setDevice(id, {approved=true})` |
| switch | `ports()` | `set({approval=true})` |
| access point, tower | `devices({only="blocked"})`, `carriers()` | `setDevice(id, {blocked=true})`, `setCarrier(name, changes)` |

`set({managed=true})` needs the right `settings`.

### Access point and tower peripherals
API pages `trunkline_access_point`, `trunkline_tower` and `radio`. A password and carriers exclude each other
(`conflict`).

### Events

Only computers which unlocked the device get them: API page `Events`.

<!-- extras -->
### Exchange: SIM cards

- `pbxd code <number>`: a one-time code (7 days) which puts the number on a blank SIM; a free number is allowed.
- `pbxd replace <number>`: ends the present login at once and gives a new code. A mast may still admit the old SIM
  until its pass runs out (72 hours at most).
- A sign-up with account `#CODE` uses a code, also when sign-up is closed. Registration with a `sim` field is
  answered with a signed `pass` (purpose `sim`), which needs the domain's certificate.
<!-- /extras -->

### trunkline.sim
Writes SIM cards in a disk drive beside the computer<!-- extras --> which runs `pbxd`<!-- /extras --> (a drive on a cable does not do): API
pages `trunkline.sim` and `trunkline_sim`. `sim.write()`, `sim.read()`, `sim.erase()`. A card never gives out a
password or the account.

Example, a shop selling ready cards:

```lua
local sim = require("trunkline.sim")
local number, code, message = sim.write("left", {
  name = "Alice",
  wifi = { { name = "Town", password = "secret" } },
  contacts = { { name = "Shop", number = "100" } },
})
print(number or message)
```

### SIM in the phone

The card item holds only which SIM it is, and its number and name for the tooltip. Number, account, secret, pass
and what it sets up are world data; never approval keys, a person's mail, texts, call history, cookies or contacts
the person made. Without a SIM the phone keeps its own number as before.

## Hosting

Content is pages and data of a site (never code); customers, domains and search are for whoever rents out space.

### trunkline.content
Pages and data of a site (`.html .txt .json .nfp .bimg`, one folder at most, never code): 64 KiB a file,
64 draft files, 256 KiB for draft and kept releases together (`quota`), 5 releases, 16 grants.

- `content.open(dir, {releases=, quota=, host=})`
- `content.validPath(path)`
- `:put(path, data)`, `:delete(path)`, `:files([release])`, `:read(path[, release])` work on the draft (files and
  read also on a release)
- `:publish([note[, by]])` returns the release number; `:rollback(number)`; `:releases()`
- `:grant(role[, label])` returns a one-time code (10 minutes) and the grant id. Roles: viewer, editor, publisher,
  owner
- `:redeem(code)` returns a token (kept only as a hash), the grant id and the role; `:role(token)`; `:grants()`;
  `:revoke(id)`
- `:handoff(id[, keepOthers])` makes that grant the owner and ends all others
- `:preview([grant])` returns a key (and a link when the host is known): the draft, once, then for 30 minutes
- `:serve(path, slash, cookieHeader[, requestPath])` the answer to a GET, or nil
- `:handle(request, response)` the web side: `/.trunkline/preview`, `/.trunkline/content` (editor and API)
- `content.call(host, fields)` asks that API. `action`: redeem (`code`), or with `token`: list, get, releases,
  preview (viewer); put, rm (editor); publish, rollback (publisher); grant, grants, revoke, handoff (owner)

Event: `content.published {host, release, by, at}`.

A site in `webd.cfg` with `content = "<dir>"` serves the live release before its folder. Pages with code
(`.lhtml`, `app/`) come from the folder only, and only from the console or a confirmed install.

`site` commands: `content`, `push`, `pull`, `drop`, `release`, `releases`, `rollback`, `preview`, `grant`,
`grants`, `revoke`, `handoff`, `join <host> <code>`; `--at <host>` works on a site elsewhere.

### http.server
- Each secure site may have its own certificate, chosen by the name the client asks for; at most 32. Certificates
  stored later are used without a restart. `server.certNames` lists those of the configured sites.
- 421 for a secure request whose Host no certificate of the server covers.
- `request.serverName`: the name asked for, when the network tells it.
- `app/notify.lua` answers `/.trunkline/notify/<operation>`.
- `/.well-known/trunkline-app.json` (https) comes from the content or the site folder.
- The access log leaves out query strings.

<!-- extras -->
### hosting.tenants (examples/hosting)
- `tenants.open(config, dir)`; `tenants.validName`, `validPath`, `domainName`, `theirs(info, identity, since, uid)`
- Host: `folder, info, saveInfo, customers, files, read, put, delete, remove, claimName, signup, live, extend,
  owned, site, flush, maintain`
- Domains: `:domainRequest(name, domain)` returns the key to be signed; `:domainRequests(domain)`;
  `:domainInstall(name, domain, certHex)`; `:domainRemove(name, domain)`; `:domains(name)`; `:tenantFor(domain)`;
  `:certificates()`
- Limits: 4 domains a customer, 8 waiting (24 hours), 31 served.
- Visit counters are written at most once a minute per customer (`flush(true)` writes the rest); a crash can lose
  that minute.

A customer's domain: `hostd domain <host> <name>` (or the panel), then the domain's owner runs
`cert sign <name> <host>` and points the name at the host. The domain key never leaves its owner. `hostd domains`
and `hostd undomain` list and remove. The host serves `GET /domain-requests` and `POST /domain-cert` on `www`.
<!-- /extras -->

<!-- extras -->
### searching.index (examples/search)
- `index.host(name)`, `index.robots(text)`, `index.allowed(rules, path)`, `index.page(url, body[, kind])`
- `index.crawlPages(host, options)`, `index.searchSites(sites, query)`, `index.fit(sites, host, pages, max, bytes)`
- `index.load(dir)`, `index.writeSite(dir, host, pages)`, `index.removeSite(dir, host)`
- `index.open(dir, {perSite=30, maxPages=200, maxSites=40, maxBytes=320000, delay=1})`: `:crawl(url[, options])`,
  `:put(page)`, `:putSite(host, pages)`, `:remove(host)`, `:sites()`, `:search(query[, {limit=}])`

One file per site, written only when its pages change. `searching.searchd` keeps its functions; its old single
file `/srv/searchd/index` is moved into `/srv/searchd/sites/` when first read.
<!-- /extras -->

### Packages and templates
`pkg.codeFiles(files)`; `pkg install` and `site theme` say when code is included. Base templates: blank, home, form,
event; installed packages add theirs.

`trunkline.packages` reads what data packs and installed packages add. A data pack's manifest is
`/rom/trunkline/packages/<id>.lua`, returning `{id, version, api = 1, roles, templates, deskSections, programs}`; it
is read with an empty environment, at most 16 of 8 kB, and a broken one is skipped with one line. A package recorded
by `pkg install` may name one command, netsetup choice and desk section for its own program
([SHARING.md](SHARING.md)). `packages.list()`, `packages.installed(id)`, `packages.roles()` (netsetup choices by
`order`, at most 32), `packages.role(id)` (that of one installed package), `packages.templates()` (`{name, text}`,
32), `packages.deskSections()` (16), `packages.desks()` (`{id, title, settings}` of installed packages) and
`packages.programs()` (32) include both.

## Web apps and notices

A secure site can be installed on a cellphone and send it notices. API pages `trunkline.app`, `trunkline.notify`.

### Manifest

`https://<host>/.well-known/trunkline-app.json`; its fields and limits are `trunkline.notify.Manifest`. A page offers
the app with `<a href="trunkline:install">`, on secure pages only (the other links are on the API page
`trunkline.phone`).

### `trunkline.notify`

`notify.new()`, then `handle()`, `code()`, `send()`, `broadcast()`, `subscribers()` and `revoke()` of the object.
Call `revoke(uid)` when an account is removed.

## Fax and printing

Printing is described under [print](#print)<!-- extras --> and [printserver](#printingserver-examplesprint)<!-- /extras -->.

### Fax machine (peripheral `trunkline_fax`)

The owner gives a computer rights on the machine's screen (Setup, Computers): **send**, **receive**, **read**,
**admin**; `unlock(password)` counts as admin only. Calls, rights and events: API pages `trunkline_fax` and
`Events`.

Once a computer may receive, a fax makes room for a newer one only after it was acknowledged (and printed,
unless automatic printing is off). Otherwise a full machine refuses the sender with `full`.


## Locker

`locker.wrap()` is a locker attached to this computer (next to it or on a wired modem); `locker.connect()` is one
over the network, by its address or name and the key from the owner's screen (**Network** page, **Show key**). Both give the
same functions: API pages `trunkline.locker` and `trunkline_locker`. `locker.contents(row)` says what a listed slot
holds, as words.<!-- extras --> A website for your locker: [examples/locker](../examples/locker/README.md).<!-- /extras -->

Attached control is off until the owner switches it on on the **Network** page. While it is on, anybody who can put
a computer against the block or cable to it can read and change the codes, so wall the locker's back and sides
in. Over the network the key is never sent: each call proves it with a keyed hash over a fresh number. Things
cannot be moved from afar.

A shop which loads an order and texts the code (a chest on the right, the locker on the left with attached control
on, a phone set up):

```lua
local lockers = require("trunkline.locker")
local phone = require("trunkline.phone")
local l = assert(lockers.wrap("left"))

local function deliver(number, chestSlot, count)
  for _, slot in ipairs(assert(l.slots())) do
    if not slot.used then
      -- 0 when there is nothing to load: send no code for an empty slot.
      if assert(l.load(slot.slot, "right", chestSlot, count)) == 0 then
        return nil, "empty", "nothing in that chest slot"
      end
      local code = assert(l.setCode(slot.slot))
      return phone.sendText(phone.load().settings, number, "Your locker code: " .. code)
    end
  end
  return nil, "full", "no free slot"
end

print(deliver("5550100", 1, 8))
```

## Peripherals
Every block has its own API page (`trunkline_router`, `trunkline_phone` and so on); what all share is on
`peripheral-device`. A locked device needs `unlock(password)` before changes. `factoryReset()` makes a device
blank; its owner and the things in its slots stay ([Moving and resetting devices](DEVICES.md)).

### What the screens of the machines show and change
A program reads and changes what a device's screen does. **The password** below means `unlock(password)` first: it is
what a player types at the screen. Without it a refusal says so, and also when the device has no password yet. A
computer beside a device which has an owner reads only what a stranger sees on its screen (`info`, `diagnose`,
`ports`, its own entry); lists of devices and customers, rules, routes, neighbours, history and receipts need a right
the owner gave on a router (`requestAccess`), or the password. A device without an owner is open. The new
setters allow 40 changes at once, then 10 a second for each device (`rate_limited`). Lists which can be long come in
pages of 50 as `{ <name> = rows, page, pages, total }`.

Cable tap. `info()` also says `running`, `seen`, `copied`, `dropped`, `queued`, `enabled` and `filter`.

```lua
local s = assert(peripheral.find("trunkline_tap").info())
print(s.queued, s.filter.port)
```

Network relay. `info()` has address, port and `attached`, with the password also `keySet` and `key`; `newKey()`
(password).

```lua
local relay = peripheral.find("trunkline_relay")
assert(relay.unlock("password"))
print(relay.info().address, relay.newKey())
```

Backbone terminal. `terminals(page?)` (the owner's other terminals), `pair(position, password)`, `unpair()`; all
need the password, and `pair` the other terminal's too. A terminal without one only a player can pair.

```lua
local t = peripheral.find("trunkline_backbone")
assert(t.unlock("password"))
local far = assert(t.terminals()).terminals[1]
assert(t.pair(far.position, "far password"))
```

Locker. Attached control (the owner's switch) and the password: `info()` also says the slots with their codes,
the address, Wi-Fi and key; `set({password=})`, `newKey()`, `survey()`, `join(network)`, `leave()`,
`unload(slot, side, count?)`. This one moves things into an inventory touching the locker;
sides are seen from its front.

```lua
local box = peripheral.find("trunkline_locker")
assert(box.unlock("password"))
print(box.unload(2, "left") .. " things taken out")
```

Fax machine. `sendDocument(number)` (send right), `signUp(exchange)` and `blocked()` (admin), `access()` and
`removeAccess(computer)` (password). `info()` also says `document` and `signup`.

```lua
local fax = peripheral.find("trunkline_fax")
assert(fax.sendDocument("300"))
```

Phone block. `info()` (number and `registration`), `set({registration={number="205"}})`, `signUp(exchange)`,
`recents()`, `deleteRecent(id)`, `clearRecents()`; the last four need the password.

```lua
local desk = peripheral.find("trunkline_phone")
assert(desk.unlock("password"))
for _, call in ipairs(desk.recents()) do print(call.peer) end
```

Server rack. `info()`: counts and limits; what is in its chunk is listed only on the screen.

```lua
local rack = peripheral.find("trunkline_rack")
print(rack.info().interfaces)
```

Registry node. `info()` (the endings), `providers(page?)`, and with the password `names(page?)`, the names of the
block's owner. The list of all names stays with operators on the screen.

```lua
local node = peripheral.find("trunkline_registry")
assert(node.unlock("password"))
print(node.names().total)
```

Still only for a player: giving computers rights, attached control of a locker or relay, the first password of a
locker, answering and talking, a phone block's loudspeaker, and what only operators may do.

### Service and metering
On `trunkline_router`. Sizes are bytes, rates bytes per second, times UTC epoch milliseconds (`os.epoch("utc")`).
A router counts what it forwards for each device; changing anything needs `unlock` or a right from the owner.

A device which may not pass gets the error `restricted` (on `connect`, `ping` and `trace`; datagrams are dropped).
`trunkline.interfaces()` gives `portal` (the sign-up page, told by DHCP) and `restricted = true` while the router
lets this device reach only the free addresses.

A portal behind the router which sells an hour:

```lua
local router = peripheral.find("trunkline_router")
router.unlock("secret")
router.setRules({ open = false, portal = "https://isp.craft/buy", free = { "10.0.1.10" } })
-- address: where the buyer's request came from; order: your number for this sale
local function sell(address, order)
  local device = router.device(address)
  if not device then return false end
  return router.setDevice(device.deviceId, { name = "Hour", addBytes = 10000000, addSeconds = 3600 },
    { requestId = order })
end
```

<!-- extras -->
The exchange program adds `pbxd suspend <number>`, `pbxd resume <number>` and `pbxd counts [number]`.
`require("pbx.server").loadCounts("/srv/pbxd")` (examples/exchange) gives `{[number] = {calls, texts}}` to a billing program.
<!-- /extras -->

Device names, address reservations and blocks are also fields of `setDevice`. A blocked device gets `denied` from
`trunkline.join` on that access point or tower; a router drops its traffic to other networks like a firewall rule. A carrier is what cellphones use to **Get a number**.

```lua
local router = peripheral.find("trunkline_router")
router.unlock("secret")
router.setRules({ firewall = { { action = "deny", proto = "icmp" } } })
```
