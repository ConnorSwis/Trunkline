-- A shop: shows its stock, sends the buyer to a bank to pay, checks the signed receipt once and hands over.
-- Goods come from the stock chest to the pickup chest, or from the shop's account at the bank straight into the
-- buyer's account: then the bank moves them with the payment, and the shop only hears that it did.
-- The owner's desk at /desk changes goods and prices, sees the orders and gives money back through the bank.
-- Usage: shop [settings file, /etc/shop.cfg] or shop members join <domain> <code>. With no settings file it asks you. Copy this file and make it
-- yours (docs/BUSINESS.md).
--
-- It needs: a registered domain whose key is on this computer, a DNS A record pointing here, an account at a
-- bank running `bank`, and two inventories: STOCK and PICKUP, where bought things appear. /etc/shop.cfg:
--   { domain = "shop.craft", name = "My Shop", bank = "bank.craft", account = "shop", stock = "top",
--     pickup = "back", owner = "sam",
--     goods = { { item = "minecraft:diamond", name = "Diamond", count = 1, price = 5, deliver = "account" },
--       { item = "minecraft:apple", name = "Apples", count = 4, price = 1 } } }
-- deliver = "account": the items are in the shop's account at the bank, and its owner has let this site
-- deliver from it (More, Shop delivery). unit is the word for the bank's money ("coins").
-- The shared modules of this example lie in biz/, one folder up (examples/README.md).
package.path = "/pkg/members/?.lua;/pkg/desk/?.lua;" .. package.path
if shell then package.path = "/" .. fs.combine(shell.getRunningProgram(), "../../?.lua") .. ";" .. package.path end
local http = require("trunkline.http")
local net = require("trunkline.net")
local secure = require("trunkline.secure")
local store = require("trunkline.store")
local registry = require("trunkline.registry")
local staff = require("biz.staff")
local layout = require("trunkline.layout")
local holdings = require("biz.holdings")
local portal = require("accounts.portal")
local ops = require("trunkline.ops")

if (...) == "members" then
  require("trunkline.accounts").command("web", "shop", { ... })
  return
end

local e, hidden, form, input, link, note_, whole = staff.e, staff.hidden, staff.form, staff.input, staff.link,
  staff.note, staff.whole
local page = staff.page

local path = (...) or "/etc/shop.cfg"
local config = store.readTable(path) or staff.setup(path, "New shop", {
  { "domain", "Domain", "shop.craft" }, { "name", "Name of the shop", "My Shop" },
  { "bank", "Bank domain", "bank.craft" }, { "account", "Bank account", "shop" },
  { "owner", "Owner username" }, { "stock", "Side of the stock chest", "top" },
  { "pickup", "Side of the pickup chest", "back" } })
local domain, bank = assert(config.domain), assert(config.bank)
local unit = config.unit or "coins"
-- "1 coin", not "1 coins".
local function cash(amount) return amount .. " " .. (amount == 1 and unit:gsub("s$", "") or unit) end
local stock = assert(peripheral.wrap(config.stock or "top"), "no stock inventory")
local pickup = config.pickup or "back"
assert(peripheral.wrap(pickup), "no pickup inventory")

local DATA = "/srv/shop"
local ORDERS, GOODS = DATA .. "/orders", DATA .. "/goods"
local MAX_GOODS = 40
-- order id -> { item, name, count, price, state = "new"|"paid"|"done"|"refunded", at }
local orders = store.readTable(ORDERS, {}) or {}
-- Finished orders are kept up to this many: the disk is small.
local MAX_CLOSED = 500
local function save()
  local closed = {}
  for id, order in pairs(orders) do
    if order.state == "done" or order.state == "refunded" then closed[#closed + 1] = id end
  end
  if #closed > MAX_CLOSED then
    table.sort(closed, function(a, b) return orders[a].at < orders[b].at end)
    for i = 1, #closed - MAX_CLOSED do orders[closed[i]] = nil end
  end
  assert(store.writeTable(ORDERS, orders))
end
-- Goods changed at the desk are kept beside the orders; until then they come from the settings.
local goods = store.readTable(GOODS) or config.goods or {}
local function saveGoods() assert(store.writeTable(GOODS, goods)) end

local accounts = portal.accounts(config, domain)
local desk = staff.desk({ dir = DATA, title = config.name or domain,
  owner = config.owner and config.owner:lower(), accounts = accounts })

-- What our account at the bank holds, key -> {count, name}. Signed with our certificate: only we are told.
local stockSeen, stockAt
local function bankStock()
  if stockAt and os.epoch("utc") - stockAt < 3000 then return stockSeen end
  local out = {}
  local token = secure.sign(secure.loadCert(domain), "stock", { iss = domain, aud = bank, to = config.account }, 60)
  local reply = token and http.request({ url = "https://" .. bank .. "/stock", method = "POST", body = token,
    headers = { ["Content-Type"] = "text/plain" }, timeout = 8 })
  local said = reply and reply.status == 200 and textutils.unserialiseJSON(reply.body)
  for _, one in ipairs(type(said) == "table" and type(said.items) == "table" and said.items or {}) do
    if type(one.key) == "string" and type(one.count) == "number" then
      out[one.key] = { count = one.count, name = tostring(one.name) }
    end
  end
  stockSeen, stockAt = out, os.epoch("utc")
  return out
end

local function inStock(item, deliver)
  if deliver == "account" then
    local held = bankStock()[item]
    return held and held.count or 0
  end
  local total = 0
  for _, found in pairs(stock.list()) do
    -- The very item: an enchanted or named one is not a plain one, unless that variant is what is sold.
    if holdings.key(found.name, found.nbt) == item then total = total + found.count end
  end
  return total
end

-- Handing over is an operation of trunkline.ops: written down before the items move, so that a stop in between
-- neither hands over twice nor loses the order. When nobody can tell what happened, the staff decide.
local moves = assert(ops.open(DATA))
local function opId(id) return "order-" .. id end

-- A move which a stop cut off is looked at now, before another order's items move and confuse the count.
moves:settle()
do
  local found = {}
  for id, order in pairs(orders) do
    local record = order.state == "paid" and moves:get(opId(id))
    if record and record.state == "done" then
      order.state, found[#found + 1] = "done", id
    end
  end
  if #found > 0 then
    save()
    for _, id in ipairs(found) do moves:forget(opId(id)) end
  end
end

-- true, or nil and a code: "full" (a part is still to come), "review", "busy", "limit" or "not_found".
local function release(id, order)
  return moves:move({ id = opId(id), from = config.stock or "top", to = pickup, item = order.item,
    count = order.count })
end

local function toCheck(id)
  local record = moves:get(opId(id))
  return record and record.state == "review" and record or nil
end

local function newId() return _G.trunkline.crypto.toHex(_G.trunkline.crypto.randomBytes(8)) end

-- A buyer may have paid without coming back yet, so a young order is never thrown away, and an old one only when
-- the bank itself says there is no payment. Returns false when this buyer, or everyone, has too many waiting.
local KEEP, PER_BUYER, MAX_UNPAID = 3600000, 5, 200

local function room(buyer)
  local mine, all, old = 0, 0, {}
  for id, order in pairs(orders) do
    if order.state == "new" and not order.paid then
      if os.epoch("utc") - order.at >= KEEP then
        old[#old + 1] = id
      else
        all = all + 1
        if order.buyer == buyer then mine = mine + 1 end
      end
    end
  end
  table.sort(old, function(a, b) return orders[a].at < orders[b].at end)
  for i = 1, math.min(#old, 3) do
    local id = old[i]
    local reply = http.get("https://" .. bank .. "/receipt?" .. http.buildQuery({ to = config.account, order = id }))
    if reply and reply.status == 404 then
      orders[id] = nil
    elseif reply and (reply.status == 200 or reply.status == 409) then
      orders[id].paid = true -- kept for when the buyer comes back
    end
  end
  return mine < PER_BUYER and all < MAX_UNPAID and all + #old < 1000
end

-- What the bank says about an order, checked: signed by our bank, for this order, to us, for the right amount.
-- A refund is signed for its own purpose.
-- For goods which the bank delivers the proof is of another purpose, and names what it delivered.
local function bankSays(id, order, refund)
  local kind = refund and "refund" or order.give and "delivery" or nil
  local query = { to = config.account, order = id, kind = kind }
  local reply = http.get("https://" .. bank .. "/receipt?" .. http.buildQuery(query))
  if not reply or reply.status ~= 200 then return false end
  local receipt, issuer = secure.verifySigned(reply.body, kind or "receipt")
  if not receipt or issuer ~= bank or receipt.order ~= id or receipt.to ~= config.account
      or receipt.amount ~= order.price then
    return false
  end
  return kind ~= "delivery" or receipt.item == order.item and receipt.count == order.give
end

local handlers = {}

local STATES = { new = "not paid yet", paid = "paid, to collect", done = "handed over", refunded = "refunded" }

local function myOrders(response, name, since)
  local ids = {}
  for id, order in pairs(orders) do
    -- Not those of an earlier member who had this name.
    if order.who == name and not portal.newer(since, order.at) then ids[#ids + 1] = id end
  end
  table.sort(ids, function(a, b) return orders[a].at > orders[b].at end)
  for i = 1, math.min(#ids, 8) do
    local order = orders[ids[i]]
    response:write("<p>", e(order.name), ", ", e(cash(order.price)), " - ", STATES[order.state], "</p>")
    if order.state == "paid" or order.state == "new" then response:write(link("/done?order=" .. ids[i], "Collect")) end
  end
  if #ids == 0 then response:write("<p>No orders yet.</p>") end
end

---------------------------------------------------------------------------- customers: the domain's one account
-- Signing in is never needed to buy. It puts a name on the order, and shows it again later.
local sessions = accounts.on and require("trunkline.web").sessions({ name = "shopper" })

-- The signed-in customer of this visit and their session, or nil.
local function customerOf(request)
  if not sessions or not request.headers then return nil end
  local session = sessions:peek(request)
  local data = session and session.data
  if not data or not data.name then return nil end
  if data.member and not accounts:person(data.name, data.member, data.uid) then return nil end
  if not data.member and not accounts.with then return nil end
  return data.name, session
end

if accounts.on then
  local function signInPage(response, session, message)
    page(response, "Sign in", layout.note(message, true), accounts.members
      and form("/account", session.token, "Sign in", input("Name", "name"), input("Password", "password", "password"))
      or "", accounts:link(), link("/", "Back"))
  end

  local function enter(request, response, session, name, tag, since, uid)
    sessions:renew(session, request, response)
    session.data.name, session.data.member, session.data.since = name, tag, since
    session.data.uid = uid
    return response:redirect("/account")
  end

  handlers["/account"] = function(request, response)
    if not request.secure then return response:redirect("https://" .. domain .. "/account") end
    local session = sessions:get(request, response)
    if request.method == "POST" then
      if not require("trunkline.web").checkToken(session, request) then
        return signInPage(response, session, "That form was old. Try again.")
      end
      if request.form.out then
        sessions:destroy(request, response)
        return response:redirect("/")
      end
      local person, why = accounts:check((request.form.name or ""):lower(), request.form.password,
        request.remoteAddress)
      if not person then return signInPage(response, session, why) end
      return enter(request, response, session, person.name, person.tag, person.since, person.uid)
    end
    local name, current = customerOf(request)
    if not name then return signInPage(response, session) end
    page(response, "Your account") -- the foot says who
    myOrders(response, name, current.data.since)
    response:write(form("/account", session.token, "Sign out", hidden("out", "yes")), link("/", "Back"))
  end

  if accounts.with then
    handlers["/signin/go"] = function(request, response)
      return response:redirect(accounts:go(sessions:get(request, response)))
    end
    handlers["/signin/return"] = function(request, response)
      local session = sessions:get(request, response)
      local name, since, uid = accounts:accept(session, request.query.signin)
      if not name then return signInPage(response, session, "Sign-in failed.") end
      return enter(request, response, session, name, nil, since, uid)
    end
  end
end

handlers["/"] = function(request, response)
  if request.method == "POST" then
    local good = goods[tonumber(request.form.good) or 0]
    if not good or inStock(good.item, good.deliver) < good.count then
      return page(response, "Sold out", '<p>Sorry.</p><p><a href="/">Back</a></p>')
    end
    local buyer = tostring(request.remoteAddress)
    if not room(buyer) then
      save()
      return page(response, "Too many unpaid orders", "<p>Pay for one, or try again later.</p>", link("/", "Back"))
    end
    local id = newId()
    orders[id] = { item = good.item, name = good.name, count = good.count, price = good.price, state = "new",
      at = os.epoch("utc"), buyer = buyer, who = customerOf(request),
      give = good.deliver == "account" and good.count or nil }
    save()
    return response:redirect("https://" .. bank .. "/pay?" .. http.buildQuery({
      to = config.account, amount = tostring(good.price), order = id, back = "https://" .. domain .. "/done",
      what = good.name, deliver = good.deliver == "account" and "1" or nil }))
  end
  page(response, config.name or domain, "<p>Pay with your account at ", e(bank), ".</p>")
  for i, good in ipairs(goods) do
    response:write("<h2>", e(good.name), "</h2><p>", e(cash(good.price)), ". ",
      tostring(math.floor(inStock(good.item, good.deliver) / good.count)), " left.",
      good.deliver == "account" and " Into your bank account." or "", "</p>",
      '<form method="post" action="/">', hidden("good", i),
      '<input type="submit" value="Buy ', e(good.name), '"></form>')
  end
  if #goods == 0 then response:write("<p>Nothing for sale yet.</p>") end
  if accounts.on then response:write(link("/account", "Your orders")) end
  if staff.deskHost() then
    response:write(link("https://" .. staff.deskHost() .. "/desk", "Staff"))
  elseif desk.owner then
    response:write(link("/desk", "Staff"))
  end
end

local function refunded(order)
  order.state = "refunded"
  save()
end

-- The bank asks what an order of ours is for, before it shows the buyer the price.
handlers["/order"] = function(request, response)
  local order = orders[request.query.order or ""]
  response:setHeader("Content-Type", "application/json")
  if not order or order.state ~= "new" then
    response.status = 404
    return "{}"
  end
  return textutils.serialiseJSON({ amount = order.price, what = order.name,
    item = order.give and order.item or nil, count = order.give })
end

handlers["/done"] = function(request, response)
  local id = request.query.order or ""
  local order = orders[id]
  if not order then return page(response, "No such order", link("/", "Shop")) end
  local function closed()
    if order.state == "refunded" then
      return page(response, "Money given back", "<p>This order was refunded.</p>", link("/", "Shop"))
    end
    if order.state == "done" then
      return page(response, "Already collected", "<p>This order was handed over before.</p>", link("/", "Shop"))
    end
  end
  if order.state == "done" or order.state == "refunded" then return closed() end
  if order.state == "new" and not bankSays(id, order) then
    return page(response, "Not paid", "<p>The bank has no payment for this order.</p>", link("/", "Shop"))
  end
  if bankSays(id, order, true) then
    refunded(order)
    return closed()
  end
  -- Asking the bank took a while: somebody else may have collected it meanwhile.
  if order.state == "done" or order.state == "refunded" then return closed() end
  if order.give then
    -- The bank moved the goods with the money: there is nothing to hand over here.
    order.state = "done"
    save()
    return page(response, "Thank you", "<p>", e(order.name), " is in your account at ", e(bank), ".</p>",
      link("https://" .. bank .. "/items", "My items"), link("/", "Shop"))
  end
  -- Paid is written down first; handed over only when the items have moved.
  if order.state ~= "paid" then
    order.state = "paid"
    save()
  end
  local moved, code, why = release(id, order)
  if moved then
    order.state = "done"
    save()
    moves:forget(opId(id))
    return page(response, "Thank you", "<p>", e(order.name), " is in the pickup box.</p>", link("/", "Shop"))
  end
  if code == "review" then
    return page(response, "Being checked", "<p>The shop has to look at this order. Ask the staff.</p>",
      link("/", "Shop"))
  end
  page(response, code == "full" and "Partly handed over" or "Not handed over yet", "<p>",
    e(code == "full" and why or "Your order is kept."), ". Tell the shop, ",
    'or try again later.</p><p><a href="/done?order=', e(id), '">Try again</a></p>')
end

-- The bank sends the staff here after a refund. Believed only when the bank signed it.
handlers["/refunded"] = function(request, response)
  local id = request.query.order or ""
  local order = orders[id]
  if order and order.state ~= "refunded" and bankSays(id, order, true) then
    refunded(order)
    desk:log("bank", "refunded order " .. id:sub(1, 8) .. ", " .. cash(order.price))
  end
  page(response, order and order.state == "refunded" and "Refunded" or "Not refunded",
    link("/desk/orders", "Back to the orders"))
end

---------------------------------------------------------------------------- what staff can do
-- The shop's own desk pages and the owner's desk (docs/DESK.md) both call these.
local admin = {}

function admin.removeGood(me, i)
  local good = goods[i or 0]
  if not good then return nil, "Item no longer for sale." end
  table.remove(goods, i)
  saveGoods()
  desk:log(me, "removed " .. good.name)
  return "Removed."
end

-- i is the good to change, or nil to add one; then item says what it is.
function admin.saveGood(me, i, name, price, count, item)
  local good = i and goods[i]
  name = (name or ""):sub(1, 40)
  if name == "" or name:find("%c") or not price or not count then return nil, "Enter a name, price and quantity per sale." end
  if good then
    desk:log(me, ("%s: price %d to %d, %d a sale"):format(name, good.price, price, count))
    good.name, good.price, good.count = name, price, count
    saveGoods()
    return "Saved."
  end
  -- "bank:mod:item" is an item of our account at the bank, delivered into the buyer's account.
  local banked = item and item:match("^bank:(.+)$")
  item = banked or item
  if #goods >= MAX_GOODS or not item or not holdings.valid(item) then
    return nil, "Choose an item from the stock chest or shop account."
  end
  goods[#goods + 1] = { item = item, name = name, price = price, count = count, deliver = banked and "account" or nil }
  saveGoods()
  desk:log(me, ("added %s at %d"):format(name, price))
  return "Added."
end

-- Ask the bank about a few unpaid orders, so that a buyer who did not come back shows as paid.
function admin.checkPayments()
  local ids = {}
  for id, order in pairs(orders) do
    if order.state == "new" then ids[#ids + 1] = id end
  end
  table.sort(ids, function(a, b) return orders[a].at > orders[b].at end)
  local found = 0
  for i = 1, math.min(#ids, 3) do
    local order = orders[ids[i]]
    if order and order.state == "new" and bankSays(ids[i], order) and order.state == "new" then
      order.state, found = order.give and "done" or "paid", found + 1
      save()
    end
  end
  return found
end

-- What the staff found out about an order which the shop could not be sure of: handed over, or not.
function admin.decide(me, id, handed)
  local order = orders[id or ""]
  if not order or not toCheck(id) then return nil, "There is nothing to decide." end
  local ok, code, message = moves:resolve(opId(id), handed and "done" or "retry", me)
  if not ok then return nil, message or code end
  if handed then
    order.state = "done"
    save()
    moves:forget(opId(id))
  end
  desk:log(me, (handed and "marked handed over " or "allowed handing over again ") .. id:sub(1, 8))
  return handed and "Marked as handed over." or "The buyer can collect it."
end

local function refundUrl(id)
  return "https://" .. bank .. "/refund?" .. http.buildQuery({
    to = config.account, order = id, back = "https://" .. domain .. "/refunded" })
end

-- What can be offered: {value, label}. Chest items go to the pickup chest; account items into the buyer's.
local function choices(chest)
  local out = {}
  for item in pairs(chest) do
    local name, nbt = holdings.split(item)
    out[#out + 1] = { item, nbt and name .. " (special " .. nbt:sub(-4) .. ")" or item }
  end
  for key, held in pairs(bankStock()) do out[#out + 1] = { "bank:" .. key, held.name .. " (in our account)" } end
  table.sort(out, function(a, b) return a[2] < b[2] end)
  return out
end

local function stockNote(good, chest)
  if good.deliver == "account" then return inStock(good.item, "account") .. " in our account" end
  return (chest[good.item] or 0) .. " in the chest"
end

local function inChest()
  local totals = {}
  for _, found in pairs(stock.list()) do
    local key = holdings.key(found.name, found.nbt)
    totals[key] = (totals[key] or 0) + found.count
  end
  return totals
end

---------------------------------------------------------------------------- the shop's own desk
desk:mount(handlers, function(response, session, who)
  local waiting, sold, taken = 0, 0, 0
  for _, order in pairs(orders) do
    if order.state == "paid" then waiting = waiting + 1 end
    if order.state == "done" then sold, taken = sold + 1, taken + order.price end
  end
  page(response, (config.name or domain) .. " desk", "<p>Signed in as ", e(who.name), "</p>",
    "<p>Handed over: ", tostring(sold), " orders, ", e(cash(taken)), "</p>",
    "<p>Paid, not collected: ", tostring(waiting), "</p>", link("/desk/goods", "Goods and stock"),
    link("/desk/orders", "Orders"), desk:footer(session, who))
end)

handlers["/desk/goods"] = desk:guard(function(request, response, session, who)
  local note
  local f, q = request.form, request.query
  if request.method == "POST" then
    local done, why
    if f.remove then
      done, why = admin.removeGood(who.name, tonumber(f.i))
    else
      local i = tonumber(f.i)
      done, why = admin.saveGood(who.name, goods[i or 0] and i or nil, f.name, whole(f.price), whole(f.count, 1, 1728),
        f.item and f.item ~= "" and f.item or f.pick)
    end
    note = done or why
  end
  local chest = inChest()
  local i = request.method ~= "POST" and tonumber(q.i)
  local good = i and goods[i]
  if good then
    return page(response, good.name, "<p>", e(good.item), ": ", e(stockNote(good, chest)), "</p>",
      form("/desk/goods", session.token, "Save", hidden("i", i), input("Name", "name", "text", good.name),
        input("Price", "price", "text", good.price), input("Per sale", "count", "text", good.count)),
      form("/desk/goods", session.token, "Remove " .. good.name, hidden("i", i), hidden("remove", "yes")),
      link("/desk/goods", "Back"))
  end
  if request.method ~= "POST" and q.add then
    local options = {}
    for _, choice in ipairs(choices(chest)) do
      options[#options + 1] = '<option value="' .. e(choice[1]) .. '">' .. e(choice[2]) .. "</option>"
    end
    return page(response, "Add goods", form("/desk/goods", session.token, "Add",
      '<p>Item <select name="pick">' .. table.concat(options) .. "</select></p>",
      input("Or item id", "item"), input("Name", "name"), input("Price", "price"), input("Per sale", "count", "text", 1)),
      link("/desk/goods", "Back"))
  end
  page(response, "Goods", note_(note))
  for n, one in ipairs(goods) do
    response:write(link("/desk/goods?i=" .. n, one.name .. " (" .. stockNote(one, chest) .. ")"))
  end
  if #goods == 0 then response:write("<p>Nothing for sale yet.</p>") end
  response:write(link("/desk/goods?add=1", "Add goods"),
    "<p>Restock in the stock chest, or by depositing into the account ", e(config.account), " at the bank.</p>",
    link("/desk", "Back"))
end)

handlers["/desk/orders"] = desk:guard(function(request, response, session, who)
  local note
  if request.method == "POST" then
    local done, why = admin.decide(who.name, request.form.order, request.form.handed ~= nil)
    note = done or why
  end
  admin.checkPayments()
  local ids = {}
  for id in pairs(orders) do ids[#ids + 1] = id end
  table.sort(ids, function(a, b) return orders[a].at > orders[b].at end)
  local first = ((whole(request.query.page, 1, 1000) or 1) - 1) * 8
  page(response, "Orders", note_(note))
  for i = first + 1, math.min(#ids, first + 8) do
    local id, order = ids[i], orders[ids[i]]
    response:write("<p>", e(order.name), ", ", e(cash(order.price)), " - ", STATES[order.state],
      " (", staff.ago(order.at), ")</p>")
    local check = order.state == "paid" and toCheck(id)
    if check then
      response:write("<p>Check: ", e(check.evidence or "it is not known what happened"), "</p>",
        form("/desk/orders", session.token, "It was handed over", hidden("order", id), hidden("handed", "yes")),
        form("/desk/orders", session.token, "Not handed over", hidden("order", id)))
    end
    if order.state == "paid" or order.state == "done" then
      response:write(link(refundUrl(id), "Refund " .. id:sub(1, 8)))
    end
  end
  if #ids == 0 then response:write("<p>No orders yet.</p>") end
  if first + 8 < #ids then response:write(link("/desk/orders?page=" .. (first / 8 + 2), "Older")) end
  response:write(link("/desk", "Back"))
end)

---------------------------------------------------------------------------- the shop's section of the desk
local function by(ctx) return ctx.who or "console" end

-- A row of goods is "3:minecraft:apple", so that a page which is out of date never changes another thing.
local function goodAt(row)
  local i, item = tostring(row):match("^(%d+):(.+)$")
  i = tonumber(i)
  if i and goods[i] and goods[i].item == item then return i end
end

local pick = { name = "pick", label = "Item (chest, or bank:... in our account)", type = "select", options = {} }

local section = require("ownerdesk.desk").section({
  id = "shop", title = "Shop",
  view = function()
    local chest, waiting, sold, taken = inChest(), 0, 0, 0
    local forSale, list, ids, names = {}, {}, {}, {}
    for id, order in pairs(orders) do
      ids[#ids + 1] = id
      if order.state == "paid" then waiting = waiting + 1 end
      if order.state == "done" then sold, taken = sold + 1, taken + order.price end
    end
    table.sort(ids, function(a, b) return orders[a].at > orders[b].at end)
    for i, good in ipairs(goods) do
      forSale[#forSale + 1] = { id = i .. ":" .. good.item, text = good.name,
        note = ("%s for %d, %s"):format(cash(good.price), good.count, stockNote(good, chest)),
        actions = { "edit", "remove" } }
    end
    for i = 1, #ids do
      local order = orders[ids[i]]
      local check = order.state == "paid" and toCheck(ids[i])
      list[#list + 1] = { id = ids[i], text = order.name .. ", " .. cash(order.price),
        note = (check and "to check" or STATES[order.state]) .. (order.who and ", " .. order.who or "") .. ", "
          .. staff.ago(order.at),
        actions = check and { "handed", "again", "refund" }
          or (order.state == "paid" or order.state == "done") and { "refund" } or {} }
    end
    for _, choice in ipairs(choices(chest)) do names[#names + 1] = choice[1] end
    pick.options = names
    return {
      figures = { { label = "Handed over", value = sold }, { label = "Taken in " .. unit, value = taken },
        { label = "Paid, not collected", value = waiting } },
      notes = { "Restock in the stock chest, or by depositing into our account at the bank." },
      lists = { { title = "Goods", empty = "Nothing for sale yet.", rows = forSale, actions = { "add" } },
        { title = "Orders", empty = "No orders yet.", rows = list, actions = { "check" } } },
    }
  end,
  actions = {
    add = { label = "Add goods", fields = { pick,
      { name = "item", label = "Or item id", max = 64 }, { name = "name", label = "Name", required = true, max = 40 },
      { name = "price", label = "Price", required = true, max = 7 },
      { name = "count", label = "Per sale", required = true, value = "1", max = 4 } },
      run = function(values, ctx)
        return admin.saveGood(by(ctx), nil, values.name, whole(values.price), whole(values.count, 1, 1728),
          values.item or values.pick)
      end },
    edit = { label = "Change", fields = { { name = "name", label = "Name (blank to keep)", max = 40 },
      { name = "price", label = "Price (blank to keep)", max = 7 },
      { name = "count", label = "Per sale (blank to keep)", max = 4 } },
      run = function(values, ctx)
        local i = goodAt(ctx.row)
        if not i then return nil, "Item no longer for sale." end
        local good = goods[i]
        local price, count = good.price, good.count
        if values.price then price = whole(values.price) end
        if values.count then count = whole(values.count, 1, 1728) end
        return admin.saveGood(by(ctx), i, values.name or good.name, price, count)
      end },
    remove = { label = "Remove", confirm = "Stop selling this?",
      run = function(_, ctx) return admin.removeGood(by(ctx), goodAt(ctx.row)) end },
    check = { label = "Check payments", run = function() return admin.checkPayments() .. " newly paid." end },
    handed = { label = "It was handed over", run = function(_, ctx) return admin.decide(by(ctx), ctx.row, true) end },
    again = { label = "Not handed over", run = function(_, ctx) return admin.decide(by(ctx), ctx.row, false) end },
    refund = { label = "Refund", run = function(_, ctx)
      return "Approve it at the bank: " .. refundUrl(ctx.row)
    end },
  },
})

if not secure.loadCert(domain) then assert(secure.newCert(domain)) end
if not accounts.members and not staff.deskHost() then staff.firstPassword(desk.users, desk.owner) end
staff.frame(handlers, config.name or domain, { { "Bank", "https://" .. bank .. "/" } }, customerOf)
local server = http.server({ default = { root = DATA .. "/www", host = domain, secure = true, redirect = true,
  handlers = handlers } })
local scheduler = net.scheduler()
assert(server:start(scheduler))
staff.publish("shop", section)
print((config.name or domain) .. " is open at https://" .. domain)
scheduler:spawn(function()
  while true do
    sleep(3600)
    secure.autoRenew()
    registry.autoRenew()
  end
end)
staff.run("shop", scheduler)
