# Parts of a business

Banks, shops, pawn shops, storage rooms and clubs of this example are made of these. They are not part of the mod:
a program which uses them carries the folder `biz` with it. Each works on its own. Functions which can
fail return `nil, code, message`; the message is meant for the person.

### biz.counter
Real things over a real counter: a vault chest, a counter chest, and a number on this computer's screen which
proves that somebody stands there. Every move is written down first and looked at again after a stop.

`counter.new{dir, booked(id), vault?, counter?, money?, unit?, names?, place?, heading?, warning?(), problem?(text),
screen?, wrap?}`. `booked(id)` says whether your own books have the move `id`; with a ledger that is
`books:entry(id) ~= nil`. The ids are yours: a new one for each move, such as `"in-" .. os.epoch("utc")`.
- What is there: `c:counts()` -> key -> count in the vault; `c:lying()` -> money value in the counter, key -> count of
  the other things, the stacks, a signature; `c:cash(held)` -> value of the vault's coins (`held`: items which belong
  to people, not money); `c:value(plan)`; `c:coins(amount, held)` -> `plan`, a table key -> count of the largest coins
  which make `amount` (such as `{["minecraft:emerald_block"] = 2, ["minecraft:emerald"] = 1}`), for `handOut`.
- `c:takeIn(id, who, {book(value, items), seen?, ready?(), accept?(key, count)})` -> `{value, items, left, refused}`.
  The things move first; then `book` writes down what really arrived (`items`: key -> count) and returns true. Money
  is always taken. Every other kind is taken unless `accept` refuses it, **also when there is no money at all**: then
  `book(0, items)` is called.
- `c:handOut(id, who, {[key] = count}, {book(), settle?(took)})` -> `took`. `book` takes them off the account first.
  `settle` is then given what really left the vault, key -> count (perhaps less, perhaps `{}`): give back the
  difference there. Returns `took`; `{}` when `booked(id)` already; `nil, "full", message` when nothing came out
  (after `settle`); `nil, "denied", why` when `book` refused.
- Who stands there: `c:check(who, code, address?)` -> true when `code` is the number on the screen. It is enough where
  the action follows at once, at the computer. A web page, where the action comes with a later request, takes
  `c:claim(who)` -> token, keeps the token in the session, asks `c:claimed(token, who)` and calls `c:release()` after
  the action. A claim lasts 90 s. Wrong tries are slowed.
- `c:show()` clears `screen` (left out: the terminal the program started on) and writes the heading lines and
  `Counter number: 1234`: 4 digits, 6 after several wrong tries. `c:run(scheduler)` shows it and keeps it fresh.
- After a stop `counter.new` looks at the unfinished move. Without `problem` what a person should check is kept in
  `dir/warning` and stays on the screen until `c:dismiss()` or Enter at the computer (with `run`).

```lua
local counter, ledger = require("biz.counter"), require("biz.ledger")
local books = ledger.open("/srv/arcade") -- kept on disk
local c = assert(counter.new({ dir = "/srv/arcade", money = { { item = "minecraft:emerald", value = 1 } },
  booked = function(id) return books:entry(id) ~= nil end }))
c:show() -- the number to type
local name, number = read():match("^(%a+) (%d+)$") -- your name, then the number
assert(name and name ~= "cash" and c:check(name, number))
local id = "in-" .. os.epoch("utc")
local got, _, why = c:takeIn(id, name, { ready = (books:intake(name)),
  accept = function() return false, "Only coins." end,
  book = function(value) return books:post(id, "cash", name, value, "put in", { restore = true }) end })
print(got and (name .. " has " .. books:balance(name)) or why)
```

### biz.agree
Ask a person on their phone and do something once if they say yes.

`agree.new{approve, run(p), check?(p), done?(id), path?, max?, keep?, fromOthers?, expires?, unlinked?, broke?}`.
`approve` is a `biz.approve` object: it asks with `trunkline.confirm`. With `path` the requests and their results survive a restart.
- `a:ask({id, payer, ...}, {title, amount, to, lines?})` -> `p`, whose `state` becomes `"asked"`, then `"paid"`,
  `"declined"` or `"failed"` (`p.why`). The same `id` is not asked or done twice.
- `check(p)` is asked again just before `run(p)`. `a:run(scheduler)` acts on answers (or `a:approved(approval)`);
  `a:get(id)`, `a:settle(p)`, `a:say(p)` -> a sentence for a page, `a:forget(id)`.
- Text longer than the phone shows is cut, not refused (title and `to` 60, `amount` 30, 6 lines of 60). Where cut text
  would mislead, check the lengths first.

A complete program. The domain `club.craft` must be registered to this computer and point here. The phone first
installs the site and links with it (the page `/link`), and then it is asked:

```lua
local net, http, secure = require("trunkline.net"), require("trunkline.http"), require("trunkline.secure")
local phones = assert(require("biz.approve").new("/srv/club/phones", { host = "club.craft", name = "Club" }))
local door = assert(require("biz.agree").new({ approve = phones, path = "/srv/club/asked",
  run = function() redstone.setOutput("back", true) sleep(3) redstone.setOutput("back", false) return true end }))
assert(secure.loadCert("club.craft") or secure.newCert("club.craft"))
local handlers = phones:mount({})
handlers["/link"] = function(_, response)
  response:write('<a href="trunkline:install">Install</a> <a href="', assert(phones:link("ann")), '">Link</a>')
end
local server = assert(http.server({ default = { host = "club.craft", secure = true, handlers = handlers } }))
local scheduler = net.scheduler()
assert(server:start(scheduler))
door:run(scheduler)
scheduler:spawn(function()
  while #phones:links("ann") == 0 do sleep(1) end
  local p, _, why = door:ask({ id = "door-" .. os.epoch("utc"), payer = "ann" }, { title = "Open the door", to = "club" })
  print(p and door:say(p) or why)
end)
scheduler:run()
```

### biz.trade
A price list, quotes, buying and selling out of a till, and swaps, on the books of a `biz.ledger`. No money
is made up: what is paid was put into the till, what is sold is held in it.

`trade.new{ledger, names?, unit?, money?(key), place?, till?}`. `place` ("The shop") is who messages speak of.
- `t:setPrice(key, pays, charges, limit, by?)`, `t:dropPrice(key, by?)`, `t:price(key)`, `t:list()`, `t:text(key)`.
- `t:quote(account, key, count, selling)` fixes price and number; `t:carry(quote, by?)` does it, once, as one
  journal line. Ask the person between the two (`biz.agree`).
- `t:fund(account, amount, into, by?)` and `t:stock(account, key, count, into, by?)` move money and stock to and
  from the till.
- `t:offer(from, to, give, want)` checks a swap (`{amount = n}` or `{key = k, count = n}`); publish it with
  `ledger:addOffer`, accept with `ledger:acceptOffer`. `t:half(side)` says a side in words.

```lua
local ledger = require("biz.ledger")
local trade = require("biz.trade")
local books = ledger.open("/srv/pawn")
local t = assert(trade.new({ ledger = books }))
books:post("open", "cash", "owner", 100, "deposit")
t:fund("owner", 50, true)
t:setPrice("minecraft:diamond", 4, 6, 64)
books:post("in-1", "cash", "ann", 0, "deposit",
  { items = { { from = "cash", to = "ann", key = "minecraft:diamond", count = 3 } } })
local quote, code, why = t:quote("ann", "minecraft:diamond", 3, true)
if quote then t:carry(quote) end
print(books:balance("ann")) -- 12
```

### biz.site
One signed-in web site for people: local accounts, the domain's members, "Sign in with" another domain, sessions,
form tokens and stable ids.

`site.new{host, dir, config?, name?, users?, sessions?, cookie?, owner?, open?, closed?, books?, place?,
taken?(name), forget?(name), home?(response, session, note), page?}`.
- `site:mount(handlers)` adds `/`, `/out`, `/open` and, with `signInWith`, `/signin/go` and `/signin/return`.
- `site:guard(work, anonymous?)` wraps a page: `work(request, response, session)`, the name in `session.data.name`.
- `site:known(name)`, `site:who(request, response)`, `site:holder(name)` -> uid, `site:identify(name)` ->
  `uid@host` (give it to `biz.approve.new`), `site:refuse(response, title, why)`, `site:home(...)`, `site:enter(...)`.
- `site.checkout` is the `accounts` of `biz.checkout`. With `books` (a ledger), money left under a name which
  now is somebody else's is frozen.
- `require("accounts.portal").accounts(config, host)` (examples/members): only the check of members and visitors, for a program with pages of its own, with `portal.owns(person)` and `portal.newer(since, at)`.

```lua
local http = require("trunkline.http")
local net = require("trunkline.net")
local site = assert(require("biz.site").new({ host = "club.craft", dir = "/srv/club" }))
local handlers = site:mount({})
handlers["/door"] = site:guard(function(_, response, session)
  response:write("<p>Welcome, ", session.data.name, ".</p>")
end)
local server = assert(http.server({ default = { root = "/srv/club/www", host = "club.craft",
  secure = true, redirect = true, handlers = handlers } }))
local scheduler = net.scheduler()
assert(server:start(scheduler))
scheduler:run()
```

### Words for money and things (biz.holdings)
`holdings.amount(1, "emeralds")` -> `"1 emerald"`. `holdings.money(list)` checks which items count as money.
`holdings.names(path?, keep?)` (the same as `require("trunkline.items").names`) remembers what items are called: `n:remember(inventory, slot, key)`, `n:name(key)`,
`n:note(key)`, `n:things(count, key)`, `n:trueName(key)`, `n:exactly(count, key)`, `n:find(keys, text)`,
`n:meant(text)`, `n:sort(keys)`.
