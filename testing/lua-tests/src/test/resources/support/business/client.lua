-- The visitor: customers with a browser and phones, and the owner.
local net = require("trunkline.net")
local dns = require("trunkline.dns")
local json = require("trunkline.json")
local http = require("trunkline.http")

---------------------------------------------------------------------------- the computers
local addresses = {}
waitUntil("an address", function() return net.localAddress() ~= nil end, 60)
for _, name in ipairs({ "bank", "other", "shop", "net", "desk" }) do
  waitUntil(name .. ".craft", function()
    dns.flush()
    local address = net.resolve(name .. ".craft", { timeout = 3 })
    local conn = address and net.connect(address, 9000, 3)
    if not conn then return false end
    conn:close()
    addresses[name] = address
    return true
  end, 240)
end

connect(addresses)

local function start(name)
  on(name, "os.queueEvent('start_program') return true")
  waitUntil("https://" .. name .. ".craft", function()
    sleep(1)
    return http.request({ url = "https://" .. name .. ".craft/", timeout = 5 }) ~= nil
  end, 90)
end

-- Stand at the counter: the number on the screen gives the counter for one action.
local function stand(bank, someone)
  someone.get("/counter")
  return someone.post("/counter", { code = counter(bank) })
end

-- Coins into the counter chest, the number on the screen, then the one button.
local function deposit(bank, someone, amount, from)
  on(bank, "chests.back.add('minecraft:emerald', %d) return true", amount)
  local shown = stand(bank, someone)
  return someone.post("/counter", { seen = shown:match('name="seen" value="([^"]*)"'), from = from })
end

local function balance(bank, name)
  local body = on(bank, [[local ledger = require('biz.ledger')
    return ledger.open('/srv/bank'):balance(%q)]], name)
  return body
end

---------------------------------------------------------------------------- the desk as the owner sees it
local function deskUrl(path) return "https://desk.craft" .. path end

---------------------------------------------------------------------------- members
local function member(code, ...)
  return on("desk", "local members = require('accounts.members') local db = members.open(members.loadConfig()) "
    .. code, ...)
end
assert(member("return db:add({ name = 'mo', password = 'mo-secret-1', number = false }) ~= nil"))
for _, name in ipairs({ "bank", "shop" }) do
  local code = member("return (db:joinCode('web'))")
  assert(on(name, "return require('accounts.members').join('web', 'desk.craft', %q)", code), "join " .. name)
end
start("bank")
start("other")
start("shop")
start("net")

local ada, bob, adaPhone, bobPhone = person("bank.craft"), person("bank.craft")

test("a 1.1 account, journal and vault are used as they are", function()
  local old = person("bank.craft")
  has(old.signIn("old", "old-secret"), "old: 10 emerald")
  hasNot(old.body, "vault holds")
end)

test("open accounts, link phones, deposit at the counter and send money with the phone's yes", function()
  ada.get("/open")
  has(ada.post("/open", { name = "ada", password = "ada-secret" }), "ada: 0 emerald")
  bob.get("/open")
  has(bob.post("/open", { name = "bob", password = "bob-secret" }), "bob: 0 emerald")
  adaPhone = linkPhone(ada, "bank.craft")
  bobPhone = linkPhone(bob, "bank.craft")
  has(deposit("bank", ada, 100), "Deposited 100 emerald.")
  ada.get("/")
  has(ada.post("/send", { to = "bob", amount = "7" }), "Now approve it on the phone.")
  eq(balance("bank", "bob"), 0, "before the yes")
  adaPhone.answer()
  eq(balance("bank", "bob"), 7)
  has(bob.get("/history"), "+7 ada - Transfer")
  -- A wrong counter number and too much money are refused.
  ada.get("/counter")
  has(ada.post("/counter", { code = "1" }), "not the number")
  stand("bank", ada)
  -- A refusal keeps the counter: no second number. One payment uses it up.
  ada.get("/take")
  has(ada.post("/take", { amount = "500" }), "Not enough money.")
  ada.get("/take")
  has(ada.post("/take", { amount = "3" }), "Paid out 3 emerald.")
  has(ada.post("/take", { amount = "3" }), "Stand at the bank")
  eq(on("bank", "return chests.back.count('minecraft:emerald')"), 3)
  on("bank", "chests.back.slots = {} return true")
end)

test("a standing order pays when due, once, and can be stopped", function()
  ada.get("/standing")
  ada.post("/standing", { to = "bob", amount = "2", every = "game day" })
  adaPhone.answer()
  has(ada.get("/standing"), "2 emerald to bob every game day")
  eq(balance("bank", "bob"), 7)
  -- Twenty minutes later, for the half minute the bank needs to notice.
  on("bank", "if not realEpoch then realEpoch = os.epoch end os.epoch = function(k) return realEpoch(k) + 1300000 end return true")
  waitUntil("the standing payment", function()
    sleep(2)
    return balance("bank", "bob") == 9
  end, 60)
  on("bank", "os.epoch = realEpoch return true")
  ada.get("/standing")
  local id = truthy(ada.body:match('name="cancel" value="([%w%-]+)"'))
  has(ada.post("/standing", { account = "ada", cancel = id }), "Stopped.")
  hasNot(ada.body, "every game day")
end)

test("a business account has limits, and whoever pays approves on their own phone", function()
  ada.get("/business")
  has(ada.post("/business", { open = "shop" }), "Your limit: none")
  has(ada.post("/business", { account = "shop", person = "bob", limit = "3" }), "bob: 3 a day")
  ada.get("/")
  ada.post("/send", { to = "shop", amount = "20" })
  adaPhone.answer()
  eq(balance("bank", "shop"), 20)
  has(bob.get("/business?account=shop"), 'name="from" value="shop"')
  bob.get("/send?from=shop&to=bob")
  has(bob.post("/send", { from = "shop", to = "bob", amount = "5" }), "Now approve it")
  bobPhone.answer()
  has(bob.get(bob.response.url), "over your limit")
  eq(balance("bank", "shop"), 20)
  bob.get("/send?from=shop&to=bob")
  bob.post("/send", { from = "shop", to = "bob", amount = "3" })
  bobPhone.answer()
  eq(balance("bank", "shop"), 17)
  has(ada.get("/history?account=shop"), "(bob)")
  has(bob.post("/business", { account = "shop", person = "bob", limit = "" }), "Managers only.")
end)

test("money goes to another bank, and comes back when that bank has no such customer", function()
  local olga = person("other.craft")
  local carl = person("other.craft")
  has(deposit("other", olga.signIn("olga", "olga-secret") and olga, 1), "Deposited 1 emerald.")
  local funding = person("other.craft")
  funding.signIn("bankcraft", "bankcraft-secret")
  has(deposit("other", funding, 50), "Deposited 50 emerald.")
  local before = balance("bank", "ada")
  ada.get("/")
  ada.post("/send", { to = "carl", amount = "4", bank = "other.craft" })
  adaPhone.answer()
  eq(balance("bank", "ada"), before - 4)
  waitUntil("carl to be paid", function()
    sleep(3)
    return balance("other", "carl") == 4
  end, 90)
  eq(balance("other", "bankcraft"), 46)
  ada.get("/")
  ada.post("/send", { to = "nobody", amount = "6", bank = "other.craft" })
  adaPhone.answer()
  waitUntil("the money back", function()
    sleep(3)
    return balance("bank", "ada") == before - 4
  end, 90)
  has(ada.get("/history"), "returned: no such account")
  carl.signIn("carl", "carl-secret")
  has(carl.get("/history"), "from bank.craft")
end)

local order
test("a shop takes a payment once, hands over once and refunds through the bank", function()
  local buyer = person("shop.craft")
  buyer.get("/")
  local _, response = visit("https://shop.craft/", buyer.jar, { good = "1" })
  local url = response.url
  has(url, "https://bank.craft/pay?")
  order = truthy(url:match("order=(%x+)"))
  has(buyer.get("/done?order=" .. order), "The bank has no payment")
  ada.get(url)
  local before = balance("bank", "ada")
  has(ada.post("/pay", { to = "shop", amount = "2", order = order, back = "https://shop.craft/done" }),
    "Now approve it")
  adaPhone.answer()
  eq(balance("bank", "ada"), before - 2)
  has(ada.get(ada.response.url), "Continue")
  has(ada.get(url), "This order is paid.")
  has(buyer.get("/done?order=" .. order), "Diamond is in the pickup box.")
  eq(on("shop", "return chests.back.count('minecraft:diamond')"), 1)
  has(buyer.get("/done?order=" .. order), "handed over before")
  eq(on("shop", "return chests.back.count('minecraft:diamond')"), 1)
  -- Refund: by somebody who may spend from the shop's account (ada manages it), on her phone.
  local refund = "/refund?" .. http.buildQuery({ to = "shop", order = order, back = "https://shop.craft/refunded" })
  has(bob.get(refund), "Ask my phone") -- bob may spend up to 3 a day, 3 of which he has used
  ada.get(refund)
  ada.post("/refund", { to = "shop", order = order, back = "https://shop.craft/refunded" })
  adaPhone.answer()
  eq(balance("bank", "ada"), before)
  has(ada.get("/wait?id=refund-shop-" .. order), "Done.")
  has(visit("https://shop.craft/refunded?order=" .. order), "Refunded")
  has(buyer.get("/done?order=" .. order), "This order was refunded.")
  has(ada.get(refund), "given back before")
end)

test("a provider sells a plan, renewing adds to it", function()
  local me = person("net.craft")
  has(me.get("/"), "Buy Small")
  local function buy()
    local page_, response = visit("https://net.craft/", me.jar, { plan = "1" })
    local url = response.url
    has(url .. " " .. page_, "https://bank.craft/pay?")
    ada.get(url)
    ada.post("/pay", { to = "net", amount = "1", order = url:match("order=(%x+)"),
      back = "https://net.craft/done" })
    adaPhone.answer()
    return "/done?order=" .. url:match("order=(%x+)")
  end
  ada.get("/business")
  ada.post("/business", { open = "net" })
  local done = buy()
  has(me.get(done), "Small is on.")
  has(me.get(done), "This order is already on.")
  local device = "device-" .. net.localAddress()
  eq(on("net", "return records[%q].bytes", device), 500000)
  has(me.get("/"), "Renew Small")
  has(me.get(buy()), "Small is on.")
  eq(on("net", "return records[%q].bytes", device), 1000000)
end)

---------------------------------------------------------------------------- the desk at the computer
test("the desk of the bank's computer reads the section of the bank running in another tab", function()
  local titles = on("bank", [[local desk = require('ownerdesk.desk')
    local out = {}
    for _, s in ipairs(desk.open():list('owner')) do out[#out + 1] = s.title end
    return table.concat(out, ',')]])
  has(titles, "Bank")
  local shown = on("bank", [[local desk = require('ownerdesk.desk')
    local view = assert(desk.open():view('bank', { role = 'owner' }))
    return view.lists[1].title .. ' | ' .. view.figures[1].label .. ' ' .. view.figures[1].value]])
  has(shown, "Customers 1-50 of")
  has(shown, "Owed to customers")
  -- A row on a later page can still be acted on, and the page buttons turn.
  local said = on("bank", [[local desk = require('ownerdesk.desk')
    local open = desk.open()
    assert(open:perform('bank', 'freeze', { reason = 'checking' }, { role = 'owner', row = 'zz60' }))
    assert(open:perform('bank', 'unfreeze', {}, { role = 'owner', row = 'zz60' }))
    assert(open:perform('bank', 'next-1', {}, { role = 'owner' }))
    local view = open:view('bank', { role = 'owner' })
    local title = view.lists[1].title
    assert(desk.open():perform('bank', 'prev-1', {}, { role = 'owner' }))
    return title]])
  has(said, "Customers 51-")
end)

test("the full screen desk shows the running bank", function()
  local shown = on("bank", [[return drive({ 'desk' }, function(screen)
      screen.waitFor('Bank')
      screen.key('enter')
      screen.waitFor('Owed to customers')
      screen.char('q')
      sleep(0.5)
      screen.char('q')
    end)]])
  truthy(shown)
end)

---------------------------------------------------------------------------- the desk from another computer
local boss = person("desk.craft")
local sections = {}

test("bank, shop and provider join the desk and offer their sections", function()
  for _, name in ipairs({ "bank", "shop", "net" }) do
    local code = on("desk", [[local desk = require('ownerdesk.desk')
      return (require('ownerdesk.deskremote').code(desk.config(), 'console'))]])
    assert(on(name, "return require('ownerdesk.deskremote').join('desk.craft', %q, %q)", code, name), "join " .. name)
    on(name, "os.queueEvent('start_agent') return true")
  end
  boss.get("/desk")
  has(boss.post("/desk/signin", { name = "boss", password = "boss-secret" }), "Hello boss.")
  waitUntil("the sections", function()
    sleep(2)
    local body = boss.get("/desk")
    for id, title in body:gmatch('<a href="/desk/s/([%w%-]+)">([^<]+)</a>') do sections[title] = id end
    return sections["bank: Bank"] and sections["shop: Shop"] and sections["net: Provider"]
  end, 90)
end)

local function deskPage(title) return boss.get("/desk/s/" .. sections[title]) end

local function act(title, name, fields)
  boss.get("/desk/s/" .. sections[title] .. "/" .. name .. (fields.row and ("?row=" .. fields.row) or ""))
  return boss.post("/desk/s/" .. sections[title] .. "/" .. name, fields)
end

test("from afar: the owner reaches a customer past the first page and freezes them", function()
  local body = deskPage("bank: Bank")
  has(body, "Customers 1-50 of")
  hasNot(body, "row=zz60")
  has(act("bank: Bank", "next-1", {}), "Next page.")
  waitUntil("the second page", function()
    sleep(2)
    return deskPage("bank: Bank"):find("Customers 51-", 1, true) ~= nil
  end, 40)
  has(act("bank: Bank", "freeze", { row = "zz60", reason = "left town" }), "Frozen.")
  eq(on("bank", "return require('biz.ledger').open('/srv/bank').settings.frozen.zz60.by"), "boss@desk")
end)

test("from afar: shop orders offer the refund at the bank, the provider cuts a device off", function()
  local body = deskPage("shop: Shop")
  has(body, "refunded")
  has(act("shop: Shop", "edit", { row = "1:minecraft:diamond", price = "3" }), "Saved.")
  local device = "device-" .. net.localAddress()
  has(act("net: Provider", "cut", { row = device }), "Cut off.")
  eq(on("net", "return records[%q] == nil", device), true)
end)

---------------------------------------------------------------------------- a name which passes to someone else
local function signInMember(site, password)
  local someone = person(site)
  if site == "bank.craft" then return someone, someone.signIn("mo", password) end
  someone.get("/account")
  return someone, someone.post("/account", { name = "mo", password = password })
end

test("a removed member's money, roles and orders do not pass to a later member of that name", function()
  local mo, body = signInMember("bank.craft", "mo-secret-1")
  has(body, "mo: 0 emerald")
  local moPhone = linkPhone(mo, "bank.craft")
  local shopper = signInMember("shop.craft", "mo-secret-1")
  local _, response = visit("https://shop.craft/", shopper.jar, { good = "1" })
  has(response.url, "amount=3")
  has(shopper.get("/account"), "Diamond, 3 coins")
  ada.get("/")
  ada.post("/send", { to = "mo", amount = "5" })
  adaPhone.answer()
  eq(balance("bank", "mo"), 5)
  has(act("bank: Bank", "prev-1", {}), "Previous page.")
  waitUntil("the first page again", function()
    sleep(2)
    return deskPage("bank: Bank"):find("Customers 1-50 of", 1, true) ~= nil
  end, 40)
  has(act("bank: Bank", "statement", { row = "mo" }), "mo has 5")

  sleep(2)
  assert(member("return db:remove('mo', 'delete') == true"))
  sleep(2)
  assert(member("return db:add({ name = 'mo', password = 'mo-secret-2', number = false }) ~= nil"))
  sleep(12) -- the services hear of it

  local _, shown = signInMember("shop.craft", "mo-secret-2")
  has(shown, "No orders yet.")
  local _, refused = signInMember("bank.craft", "mo-secret-2")
  has(refused, "earlier member")
  eq(select(2, moPhone.waiting()).code, "unknown_link")
  eq(balance("bank", "mo"), 5, "the money is kept")
  -- The owner moves it, and the new member starts with nothing of the old one's.
  has(act("bank: Bank", "correct", { from = "mo", to = "ada", amount = "5", reason = "left the town" }),
    "Corrected.")
  local again, welcome = signInMember("bank.craft", "mo-secret-2")
  has(welcome, "mo: 0 emerald")
  has(again.get("/history"), "Nothing yet.")
end)

---------------------------------------------------------------------------- goods kept at the bank
test("a shop sells from its account at the bank: the goods arrive with the payment", function()
  local function items(account)
    return on("bank", "return require('biz.ledger').open('/srv/bank').items:count(%q, 'minecraft:diamond')",
      account)
  end
  on("bank", "chests.back.slots = {} chests.back.add('minecraft:diamond', 3) return true")
  local shown = stand("bank", ada)
  has(ada.post("/counter", { seen = shown:match('name="seen" value="([^"]*)"'), from = "shop" }),
    "Deposited 3 x Diamond.")
  ada.get("/shops")
  ada.post("/shops", { account = "shop", site = "shop.craft" })
  adaPhone.answer()
  has(ada.get("/shops"), "shop: shop.craft")
  has(act("shop: Shop", "add", { item = "bank:minecraft:diamond", name = "Banked", price = "4", count = "1" }), "Added.")
  local buyer = person("shop.craft")
  has(buyer.get("/"), "3 left. Into your bank account.")
  local picked = on("shop", "return chests.back.count('minecraft:diamond')")
  local _, response = visit("https://shop.craft/", buyer.jar, { good = "2" })
  local url = response.url
  local order = truthy(url:match("order=(%x+)"), "sent to the bank: " .. url)
  has(ada.get(url), "1 x Diamond")
  ada.post("/pay", { to = "shop", amount = "4", order = order, back = "https://shop.craft/done", deliver = "1" })
  adaPhone.answer()
  eq(items("ada"), 1)
  eq(items("shop"), 2)
  has(buyer.get("/done?order=" .. order), "is in your account at bank.craft")
  has(visit("https://bank.craft/receipt?to=shop&order=" .. order), "delivered the goods")
  eq(on("shop", "return chests.back.count('minecraft:diamond')"), picked, "nothing from the pickup side")
  has(buyer.get("/done?order=" .. order), "handed over before")
end)

harness.put("done", true)
