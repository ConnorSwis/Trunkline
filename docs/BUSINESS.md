# Running a business

Banks, shops, phone companies, authorities and providers. The mod gives the parts, so that you can build your own.
The **bank, shop and provider are examples** in the project's `examples/business/` folder (peering between providers
in `examples/provider/`), not in the jar. On a computer type `pastebin run 9J8g5YaS <name>`, or copy a folder to `/pkg/<folder>` by hand ([examples](../examples/README.md)); the copy is yours to
read, change and publish. Nothing here is real money, and server operators, and anyone with the computer's files, can
read keys and data.

Built from the parts: [a bank of your own](#a-bank-of-your-own) and [a toll bridge](#a-toll-bridge).

**Install first.** On each computer which runs one of the programs, type `pastebin run 9J8g5YaS business` (it gets members
and desk too). Or copy `examples/business/` to `/pkg/business`, `examples/members/` to `/pkg/members` and
`examples/desk/` to `/pkg/desk` by hand (a disk will do). The programs are
started by their path, for example `/pkg/business/bank/bank.lua`; a bare name below such as `bank` means that file.

## Before any of them: a name with a padlock

Each business needs its own computer on a network, with a fixed address, a name and a certificate:

```
domain register bank.craft
domain set bank.craft @ A <this computer's address>
cert bank.craft
```

Do not run `webd` on the same computer: the bank, shop and provider programs serve their own pages. If
`netsetup` already set up a website there, `service disable webd`. Put the settings in the file named below and
start the program from `/startup.lua`, so it comes back after a restart:

```lua
shell.run("/pkg/business/bank/bank.lua")
```

To change one, edit your copy (`edit /pkg/business/shop/shop.lua`). The bank is several files in
`/pkg/business/bank/`: `bank.lua` reads the settings and starts, `money.lua` and
`cashier.lua` hold the rules of money and the counter, `asking.lua` sign-in and the phone, `desk.lua` its section of
the desk, and the others its pages.

Two small ones show the [parts](LUA_API.md#parts-of-a-business) with little around them. `tokens` is an arcade: coins
put into the counter become tokens, and tokens open a door on redstone. `swapshop` is a pawn shop: the owner writes a
price list into `/etc/swapshop.cfg` and fills the till, and people bring things, sell them and take coins home.

`netsetup` does not set these up; follow each folder's README.

**One owner, one sign-in.** Join the business to your [members](MEMBERS.md) (`bank members join <domain> <code>`)
and your [desk](DESK.md) (`desk join <host> <code>`, `service enable desk desk agent`). Staff and owner work is
then done at the desk; the pages below called Staff desk, Owner's desk and `/desk` are the fallback for a
business without one.

## Opening a bank in ten minutes

This uses the bank example.

1. Set up the computer as above (network, name, certificate).
2. Put two chests against it: the **vault** (top) and the **counter** (back).
3. Run `/pkg/business/bank/bank.lua`. With no `/etc/bank.cfg` it asks for the domain, the bank's name, your account name (you are the
   **owner**) and the two sides. Then **lay one of each item which counts as money into the counter** and press
   Enter: it asks what each is worth (emerald 1, emerald block 9, or the coins of any currency mod), the name of
   the unit and a short sign. Last comes your password. No item is money until you say so.
4. On your phone, open `https://bank.craft`, install it as an app, sign in, choose **More**, **Link your phone**
   and confirm on the sheet.
5. Add `shell.run("/pkg/business/bank/bank.lua")` to `/startup.lua`.

The settings file, if you would rather write it:

```
{ domain = "bank.craft", name = "The Bank", owner = "sam", vault = "top", counter = "back",
  money = { { item = "minecraft:emerald", value = 1 }, { item = "minecraft:emerald_block", value = 9 } },
  unit = "coins", sign = "c" }
```

Settings which say nothing about money mean emeralds; that is saved at the first start (say `money = {}` for a
bank without money). `vault` may be a list, such as `{ "minecraft:chest_1", "minecraft:chest_2" }`: then the vault chests and
the counter are all on the same wired network and the chests count as one vault: a chest beside the computer
cannot pass things to one on a cable. A double chest is one chest.

Also: `accounts = { shop = "a long password" }` opens accounts at start, `members = true` lets the members of
your domain sign in with their one account ([Members](MEMBERS.md)), `max` is the number of accounts (100),
`shops = { shop = "shop.craft" }` lets a shop deliver from an account, and `opening = { shop = {
["minecraft:diamond"] = 8 } }` books things which already lie unclaimed in the vault to an account, once.

A computer which has joined members lets them sign in unless `members = false`; `signInWith` adds another
domain ([Members](MEMBERS.md#bank-shop-provider-and-web-host)). The bank's owner is one account for one
person; other people who look after it are staff.

## A day as a customer

The first page has your balance, four buttons (**Send**, **Deposit and withdraw**, **My items**, **More**) and
your last three movements.

- **Open an account** on the bank's page, then link your phone once (**More**, **Link your phone**).
- **Confirming:** where the bank says **Ask my phone**, the request waits under **Waiting for your yes** in the bank's
  app; open it, read the sheet and hold the confirm button ([how](CELLPHONE.md#confirm-on-your-phone)).
- **Deposit:** put anything in the counter, press **Deposit and withdraw**, type the number on the bank's screen,
  check the list and press **Put it in my account**. Money counts towards your balance. Everything else is kept
  for you as itself: an enchanted or named thing stays that thing.
- **Withdraw:** same page, **Take money out** or **Take items out**. Coins come in the largest pieces the vault
  has. If it cannot make the exact amount, nothing is taken and the page says what it can give.
- **My items:** a list with search. Choose one to **Take out**, **Give to somebody** or **Offer a swap**.
- **Send:** who, then how much (or **Send an item instead** and how many), then **Ask my phone** and confirm it
  on the phone. What travels is who owns it; the thing stays in the vault until its owner takes it out. Money
  arrives at once. An item sent to somebody else waits under their **Offers** until they **Take** it; until then
  it stays yours, and it lapses after a day. Goods you paid for arrive at once.
- **Swaps:** money for an item or an item for an item. You say what you give and what you want and approve. The
  other person sees it under **Offers**, and approves. Both sides move at once, or nothing does. An offer
  lasts a day, and nothing is set aside for it.
- **Prices** (under **More** and **My items**): what the bank pays and charges for some items. **Sell** what is
  in your items or **Buy**, choose how many and approve. The price on your phone is the price you get, even if
  the owner changes it meanwhile.
- **More** has the statement, asking somebody for money, standing orders (money, until you press **Stop**),
  business accounts, **Shop delivery** and sign out.
- **Business accounts:** open one under a free name. Managers add people and give each a limit of money per day
  (empty: no limit, 0: look only). Only managers move its items.

One sits at the counter at a time: the number on the screen gives you the counter for a minute and a half, for
one action, and the screen says who has it. Whoever reads the number can take in what lies in the counter. The number
has 4 digits and may begin with zeros; type all of them. Five wrong tries from one account or one place lock that
one out for a minute. Against guessing from afar, six wrong tries within an hour, whoever makes them, give a
longer number of 6 digits, and each account then has two wrong tries an hour. It has 4 digits again when fewer
than six wrong tries lie in the last hour. Somebody who types the right number is not held up by others. What is credited is what really arrived in the vault, item by item.

## A day as the staff or the owner

The owner adds **staff** (they need an account) on the **Owner's desk**.

- **Staff desk:** find a customer, then **Statement**, **Items**, **Freeze** (with a reason; they can still be
  paid, nothing leaves), **Deposit for them** or **Pay out to them** (money or an item: the number on the screen
  and the **customer's own** approval on their phone). Staff can open accounts when sign-up is closed.
- **Owner's desk:** what is owed, what is in the vault and today's figures, then a page each for:
  - **Money:** add an item by laying it in the counter, remove one, name the unit. A change which would alter
    what the coins already in the vault are worth is refused.
  - **Items in the vault:** what customers own against what is there; short and unclaimed things are marked and
    can be corrected, with a reason which both sides see.
  - **Prices** and **Till:** see below.
  - **Rules**, **Fees**, **Staff**, **Correct a mistake**, **Done lately** and **Warnings**.
- **Correct a mistake:** nobody can edit a balance. A correction is an entry from one account to another with
  your name and a reason, visible to both. One against `cash` is refused if it would make the books match the
  vault less, or leave more owed than the vault holds. A freeze by the owner is lifted only by the owner; staff
cannot lift a freeze on staff.

## Buying and selling

The bank never turns an item into new money. It trades out of its **till**, an account of its own in the same
books: what it pays is money you put there (from your account or from the fees it earned), what it sells are
things it holds there. So the vault is always worth what the bank owes, you included.

1. **Owner's desk**, **Prices**, **Add from the counter**: lay the item in the counter, then say what the bank
   **pays**, what it **charges** (either may be empty; charging less than paying is refused) and how many it
   **holds at most**. It buys only until it holds that many.
2. **Till**, **Put money in**. Without money the bank buys nothing.
3. To sell from stock, deposit the things into your own account and move them into the till (**Till**, the item).
   What customers sold to the bank is there already; move it to your account to take it out.

The item sold and the money paid are one line of the journal.

## Paying another bank

Each bank holds an ordinary account at the other. Both owners write it in their settings, at the computer:

```
peers = { ["other.craft"] = { ours = "ourbank", theirs = "otherbank" } }
```

`theirs` is the account the other bank has here, `ours` the one we have there. Put coins in your account at the
other bank first. A customer then chooses that bank under **Send**; our bank signs an instruction and the other
one pays its customer out of our account. What customers send away stays in your vault and is shown on the
owner's desk; take it with a correction from `bank other.craft` (`#peer:other.craft`) to your account. If the
other bank is off, the instruction is repeated; if it says no, the money and the fee come back. Only money goes between
banks. Items as a promise between two banks (shown as held at one, collected there) are **not built**: items stay
where they lie.

## What can go wrong with a bank

- **Somebody opens the vault chest.** The program cannot stop that: wall the vault in and claim the ground with
  your server's protection. The bank says when the coins differ from the books, and when it is short of an item
  somebody owns it hands out no items until the owner has corrected the books or put it back.
- **The server stops in the middle of a move.** The bank writes down each move before anything leaves a chest,
  so at the next start it says which items or coins to look for (**Warnings**).
- **The bank restarts while a payment waits.** Nothing is paid; the customer starts again.
- **Two people at the counter.** The one who reads the number can take what is lying in the counter.
- **Full.** An account holds 64 kinds of item and 100,000 of one kind; the bank holds 1,000 kinds in all, over
  at most 200 accounts, and every account can have 4 kinds however full the bank is. The vault's own room is the other limit: what does not fit stays in the counter.
- **The journal** (`/srv/bank/journal`) is the ledger: one line per movement, written before anyone is told.
  Back it up; do not edit it. A damaged line stops the bank until you have looked. When it grows large its old
  lines are folded into a first line holding every balance and holding; the new file is read back and compared
  before it replaces the old one, and statements then show only the newer movements. Daily limits and the
  day's figures stay right. When the computer's disk is nearly full the bank refuses new business and says so.
- **A lost phone** can still approve payments until the link is removed, unless it has a phone PIN
  ([Cellphone](CELLPHONE.md)).

## A shop

This uses the shop example (`/pkg/business/shop/shop.lua`).

One chest of **stock** and one for **pickup**. Run `shop` and answer the questions, or write `/etc/shop.cfg`:

```
{ domain = "shop.craft", name = "My Shop", bank = "bank.craft", account = "shop", owner = "sam",
  stock = "top", pickup = "back", unit = "coins",
  goods = { { item = "minecraft:apple", name = "Apples", count = 4, price = 1 },
    { item = "minecraft:diamond", name = "Diamond", count = 1, price = 5, deliver = "account" } } }
```

The buyer presses **Buy**, sees the shop, the item and the price at the bank, presses **Ask my phone**, approves
and follows **Continue**. The shop believes only a receipt signed by the bank named in its settings.

Goods are handed over in one of two ways:

- **Pickup chest:** from the stock chest to the pickup chest when the buyer comes back to the shop.
- **Into the buyer's account:** the stock is the shop's own items at the bank. Sign in at the bank as the shop's
  account, deposit the goods, then **More**, **Shop delivery**, type `shop.craft` and approve. Add the goods at
  the desk by choosing the item marked *(in our account)*. The bank moves the goods in the same journal line as
  the money, so the buyer has both or neither. Sold out means nobody is charged.

**The desk** (`https://shop.craft/desk`, needs `owner`): add, price and remove goods, see the stock, see orders
(not paid, paid and to collect, handed over, refunded) and add staff. **Refund** opens the bank, where someone
who may spend from the shop's account approves it; the money goes back to whoever paid. A refunded order can no
longer be collected; goods already delivered stay with the buyer.

What can go wrong:
- **Sold out after paying** (pickup). The order stays "paid". Restock, and the buyer opens the finish page again.
- **The server stops while handing over.** The order already counts as done. Refund it from the desk.
- **The pickup chest is shared.** Anyone nearby can take what appears there first.

## A phone company

`pbxd` is the exchange (see [Services](SERVICES.md#phones)): `pbxd init acme.craft`, then `service enable pbxd /pkg/exchange/pbxd.lua`,
and name it as **Phone carrier** on your access points and towers. Say yes to the certificate so your callers
show as verified. To charge for service, read `pbxd counts` and use `pbxd suspend <number>` and `pbxd resume
<number>`; [the Lua API](LUA_API.md) shows how a billing program reads the counts.

A support desk is a queue and a menu in front of your staff's numbers; see
[Services](SERVICES.md#queues-menus-pickup-and-forwarding). A print shop is a computer running
[printd](PRINTING.md), which can charge per page.

What can go wrong:
- **No certificate, or it ran out:** every caller shows as Unverified. `pbxd cert` makes it again.
- **Sign-up left open** lets strangers take numbers. Set `pbxd signup limit`, or turn it off.
- **Texts are not encrypted,** and whoever runs the exchange can read them.

## An authority

An authority vouches that a name belongs to the business it says. Run `certd init ca.craft`, then
`service enable certd`, and answer requests with `certd list`, `certd approve <id>` and `certd revoke <id>`.
See [Padlocks and authorities](TRUST.md).

What can go wrong:
- **Vouching without checking.** The test only proves the applicant controls the name; who they are is your job.
- **Nobody trusts you yet.** Each person adds your authority from the padlock page. Earn it.
- **Your computer is off:** business names stop showing. Whoever controls it can vouch for anyone to everybody
  who trusts you, so keep it locked away.

## An internet provider

This uses the provider example, `/pkg/business/isp/isp.lua`; [Selling network access](#selling-network-access)
lists the parts if you write your own. The same job without any example, step by step:
[Internet providers](../wiki/guides/11-providers.md).

Place the computer beside your router, on a network the router serves. `/etc/isp.cfg`:

```
{ domain = "net.craft", name = "My Net", bank = "bank.craft", account = "net", password = "router password",
  owner = "sam", plans = { { name = "Small", price = 2, rate = 20000, allowance = 500000, minutes = 60 } } }
```

Then close the router to people without service, leaving free what they need in order to pay (your name server
and the bank). While it is open, only those you gave service are limited:

```lua
router.setRules({ open = false, portal = "https://net.craft/", free = { "10.0.1.2", "10.0.1.6" } })
```

Run `isp` with no settings file and it asks. Customers see what is left of what they bought and can **Renew** it,
which adds to what is left. The desk (`/desk`, needs `owner`) lists customers by device, lets you give one for free
or cut someone off, and changes what is on offer.

Phones on the network then offer **Sign up**, and a computer's `browser` shows the portal's address. See
[Service and metering](LUA_API.md#service-and-metering).

What can go wrong:
- **The bank or name server is not free:** nobody can buy. Check the `free` list when an address changes.
- **The router password is in `/etc/isp.cfg`.** Anyone who can open that computer can change your router.
- **Traffic inside one network is not metered;** only what the router forwards is.
- **A customer's own router gets nothing** from a closed router unless it has service: give it to the router, not to
  the computers behind it.
- **Buying something else replaces the old one;** what was left of it is gone.

## A bank of your own

The books, the phone confirmation and the payment pages are modules of the business examples, not of the mod:
`biz.ledger`, `biz.approve` and `biz.checkout`. A program finds them with the first line below. Set the computer up
as above for `bank.craft`, have `/pkg/business` there, then save this as `/bank.lua` and add `shell.run("/bank.lua")`
to `/startup.lua`.

```lua
package.path = "/pkg/business/?.lua;" .. package.path
local approve = require("biz.approve")
local checkout = require("biz.checkout")
local http = require("trunkline.http")
local ledger = require("biz.ledger")
local net = require("trunkline.net")
local secure = require("trunkline.secure")
local web = require("trunkline.web")

local books = assert(ledger.open("/srv/bank"))
local users = web.users("/srv/bank/users")
local phones = assert(approve.new("/srv/bank/phones", { host = "bank.craft", name = "Town Bank" }))

local handlers, desk = assert(checkout.handlers({
  ledger = books, approve = phones, accounts = users, domain = "bank.craft", name = "Town Bank",
  cert = assert(secure.loadCert("bank.craft")),
  -- sign with the newest certificate, so that a renewed one is used without a restart
  sign = function(_, purpose, payload, seconds)
    return secure.sign(assert(secure.loadCert("bank.craft")), purpose, payload, seconds)
  end,
}))

local server = assert(http.server({ default = { root = "/srv/bank/www", host = "bank.craft",
  secure = true, redirect = true, handlers = handlers } }))
local scheduler = net.scheduler()
assert(server:start(scheduler))
desk:run(scheduler)

-- The owner's console: open <name> | in <name> <coins> | out <name> <coins> | see <name>
scheduler:spawn(function()
  while true do
    write("bank> ")
    local command, name, amount = read():match("^(%a+)%s+([%w_%-]+)%s*(%d*)$")
    name = name and name:lower()
    if command == "open" then
      write("Password: ")
      local ok, _, why = users:register(name, read("*"))
      print(ok and "Opened." or why)
    elseif (command == "in" or command == "out") and users:exists(name) and tonumber(amount) then
      local from, to = "cash", name
      if command == "out" then from, to = name, "cash" end
      local entry, why = books:post("desk-" .. os.epoch("utc"), from, to, tonumber(amount), "At the desk")
      print(entry and ("Balance " .. books:balance(name)) or why)
    elseif command == "see" and users:exists(name) then
      print(books:balance(name))
    else
      print("open|in|out|see <name> [coins]")
    end
  end
end)
scheduler:run()
```

Open an account for each customer and seller (`open ada`, `open bridge`), and book coins they hand you with
`in ada 20`. This bank takes your word for the coins; the example bank counts them in a vault chest. A customer
opens `https://bank.craft/link` once, installs the bank as an app, signs in and links their phone.

## A toll bridge

Travellers pay 3 coins on a web page, get a code which is good for a week and type it at the gate.

You need: a bank (above, or any bank which speaks [the payment protocol](PAYMENTS.md)); a computer for
`toll.craft` with a fixed address, the name and `cert toll.craft`, placed at the bridge with the gate on its redstone
output; an account `bridge` at the bank; `/pkg/business` on the computer for `biz.pay`.

Save this as `/toll.lua`, and add `shell.run("/toll.lua")` to `/startup.lua`.

```lua
package.path = "/pkg/business/?.lua;" .. package.path
local access = assert(require("trunkline.access").open("/srv/toll/passes"))
local http = require("trunkline.http")
local net = require("trunkline.net")
local pay = require("biz.pay")
local store = require("trunkline.store")

local shop = pay.new({ bank = "bank.craft", account = "bridge", data = "/srv/toll/pay" })
local CODES = "/srv/toll/codes"
local codes = assert(store.readTable(CODES, {}))

local handover = {
  apply = function(order)
    local code = codes[order.ref]
    if not code then
      code = trunkline.crypto.toHex(trunkline.crypto.randomBytes(4))
      codes[order.ref] = code
      assert(store.writeTable(CODES, codes))
    end
    local pass, _, why = access:grant({ subject = code, what = "toll",
      seconds = 7 * 86400, op = "order:" .. order.ref })
    if not pass then return false, why end
    return true
  end,
  -- after a crash: was the week already given for this order?
  verify = function(order)
    local code = codes[order.ref]
    return code and access:check(code, "toll") and "done" or "not_done"
  end,
}

local function page(response, ...)
  response:write("<title>Toll bridge</title><h1>Toll bridge</h1>", ...)
end

local handlers = {}
handlers["/"] = function(request, response)
  if request.method == "POST" then
    local order, _, why = shop:request(3, { back = "https://toll.craft/paid",
      what = "Bridge week pass", buyer = request.remoteAddress })
    if not order then return page(response, "<p>", http.escapeHtml(why), "</p>") end
    return response:redirect(order.url)
  end
  page(response, "<p>One week, 3 coins.</p>",
    '<form method="post" action="/"><input type="submit" value="Buy"></form>')
end

handlers["/paid"] = function(request, response)
  local ref = request.query.order or ""
  local _, state = shop:fulfil(ref, handover)
  local code = codes[ref]
  if code then return page(response, "<p>Your code: <b>", code, "</b></p>") end
  if state == "unpaid" then return page(response, "<p>Not paid yet. Reload in a moment.</p>") end
  page(response, "<p>That did not work (", http.escapeHtml(tostring(state)), "). Ask the owner.</p>")
end

local server = assert(http.server({ default = { root = "/srv/toll/www", host = "toll.craft",
  secure = true, redirect = true, handlers = handlers } }))
local scheduler = net.scheduler()
assert(server:start(scheduler))
-- buyers who paid and never came back to the page
scheduler:spawn(function()
  while true do
    sleep(30)
    shop:resume(handover)
  end
end)
-- the gate
scheduler:spawn(function()
  while true do
    write("Code: ")
    local code = read()
    if access:check(code, "toll") then
      redstone.setOutput("back", true)
      sleep(3)
      redstone.setOutput("back", false)
    else
      print("No pass with that code.")
    end
  end
end)
scheduler:run()
```

A traveller opens `https://toll.craft` on a phone, presses **Buy**, signs in at the bank, approves and follows
**Continue**, reads the code and types it at the gate.

What to know:
- A week pass opens as often as they like. Sell single crossings with `uses = 1` and `access:use`.
- A card reader of another mod can take the place of typing: [Other mods](OTHER_MODS.md).

## Bills, subscriptions and parcels

- **Invoices and subscriptions:** `biz.billing` keeps what is owed, the approval, the payment and the
  delivery apart, and repeats an invoice when you give it `every`. See [the Lua API](LUA_API.md#billing).
- **Standing charges:** a mandate lets you charge up to a cap each period after the customer agreed once.
- **Time and visits:** `trunkline.access` keeps who may use what and until when.
- **A locker** hands goods to whoever types the right 4 digits.

## Selling network access

A router sells service by time and data (`setDevice`), carries neighbours' routers under agreements
(`setNeighbour`), and an access point or tower can admit the SIMs of named carriers (`setCarrier`). Calls are counted
by `pbx.cdr` (in `examples/exchange/`), without words or sound. Sending invoices and suspending a late customer is your program's job:
the pieces are in [the Lua API](LUA_API.md#carriers).

## When money seems missing
The statement, the journal, the shop's desk and `/srv/shop/orders` say what happened. A transfer is either in the
journal or did not happen.
