-- A pawn shop which buys and sells at published prices. swapshop [settings, /etc/swapshop.cfg]: { domain, name,
-- owner, vault, counter, coin, prices = { ["minecraft:diamond"] = { pays = 4, charges = 6, limit = 64 } } }
-- The shared modules of this example lie in biz/, one folder up (examples/README.md).
package.path = "/pkg/members/?.lua;/pkg/desk/?.lua;" .. package.path
if shell then package.path = "/" .. fs.combine(shell.getRunningProgram(), "../../?.lua") .. ";" .. package.path end
local http = require("trunkline.http")
local net = require("trunkline.net")
local secure = require("trunkline.secure")
local store = require("trunkline.store")
local staff = require("biz.staff")
local ledger = require("biz.ledger")
local holdings = require("biz.holdings")
local counters = require("biz.counter")
local trade = require("biz.trade")
local sites = require("biz.site")

local path = (...) or "/etc/swapshop.cfg"
local config = store.readTable(path) or staff.setup(path, "New pawn shop", {
  { "domain", "Domain", "pawn.craft" }, { "name", "Name of the shop", "The Pawn Shop" },
  { "owner", "Owner username" }, { "coin", "Item which is worth one coin", "minecraft:emerald" } })
local domain = assert(config.domain, "settings need a domain")
local owner = config.owner and config.owner:lower()
local coin = config.coin or "minecraft:emerald"

local DATA = "/srv/swapshop"
fs.makeDir(DATA)
local books = ledger.open(DATA)
local names = holdings.names(DATA .. "/names", function() return books.items:held() end)
local counter, _, broken = counters.new({ dir = DATA, vault = config.vault or "top", counter = config.counter or "back",
  money = { { item = coin, value = 1 } }, names = names, place = "the shop",
  heading = { config.name or domain, "https://" .. domain }, booked = function(id) return books.done[id] ~= nil end })
assert(counter, broken)
local market = assert(trade.new({ ledger = books, names = names, money = function(key) return key == coin end }))
for key, p in pairs(config.prices or {}) do
  local ok, _, why = market:setPrice(key, p.pays, p.charges, p.limit, "settings")
  assert(ok, why)
end
local function newId(kind) return kind .. "-" .. _G.trunkline.crypto.toHex(_G.trunkline.crypto.randomBytes(8)) end
local e, page, form, input, link, note, hidden = staff.e, staff.page, staff.form, staff.input, staff.link,
  staff.note, staff.hidden

local function home(response, session, said)
  local name = session.data.name
  page(response, config.name or domain, note(said))
  if not name then
    response:write(form("/", session.token, "Sign in", input("Name", "name"),
      input("Password", "password", "password")), link("/open", "Open an account"))
  else
    response:write("<p>", e(name .. ": " .. books:balance(name)), " coins</p>", link("/counter", "At the counter"))
  end
  for _, key in ipairs(market:list()) do
    response:write("<p>", e(names:name(key)), ": ", e(market:text(key)), "</p>")
    if name then
      response:write(form("/trade", session.token, "Sell 1", hidden("k", key), hidden("act", "sell")),
        form("/trade", session.token, "Buy 1", hidden("k", key), hidden("act", "buy")))
    end
  end
  if name then response:write(form("/out", session.token, "Sign out")) end
end

local site = assert(sites.new({ host = domain, name = config.name or domain, dir = DATA, config = config,
  owner = owner, home = home }))
local handlers = site:mount({})
handlers["/trade"] = site:guard(function(request, response, session)
  local f, name = request.form, session.data.name
  local quote, _, why = market:quote(name, f.k or "", 1, f.act == "sell")
  if not quote then return home(response, session, why) end
  local done, _, refused = market:carry(quote)
  return home(response, session, done and "Done." or refused)
end)

local function putIn(name, seen)
  local id, ready, accept = newId("in"), books:intake(name) -- what the books have no room for stays
  local done, _, why = counter:takeIn(id, name, { seen = seen, ready = ready, accept = accept,
    book = function(value, items)
      local moves = {}
      for key, n in pairs(items) do moves[#moves + 1] = { from = "cash", to = name, key = key, count = n } end
      assert(books:post(id, "cash", name, value, "put in", { restore = true, items = moves }))
      return true
    end })
  return done and "It is in your account." or why, done
end

-- Coins (no key) or one kind of thing, out of the account. Books first: what could not come out goes back.
local function takeOut(name, key, count)
  local id, plan, why = newId("out"), nil, nil
  if key then
    if books.items:count(name, key) < count then return "Not enough items in this account." end
    plan = { [key] = count }
  else
    if books:balance(name) < count then return "Not enough money." end
    plan, _, why = counter:coins(count, books.items:held())
    if not plan then return why end
  end
  local function move(from, to, n, tag, memo, extra)
    local items = key and { { from = from, to = to, key = key, count = n } } or nil
    return books:post(id .. tag, from, to, key and 0 or n, memo, { restore = extra, items = items })
  end
  local took, _, message = counter:handOut(id, name, plan, {
    book = function() return move(name, "cash", count, "", "took out") end,
    settle = function(moved)
      local out = key and (moved[key] or 0) or counter:value(moved)
      if out < count then move("cash", name, count - out, "-back", "not handed out", true) end
    end })
  return took and "Take it from the counter." or message, took
end

handlers["/counter"] = site:guard(function(request, response, session)
  local name, f, said = session.data.name, request.form, nil
  if request.method == "POST" and f.code then
    local ok, _, why = counter:check(name, f.code, tostring(request.remoteAddress))
    if ok then session.data.lease = counter:claim(name) else said = why end
  elseif request.method == "POST" and counter:claimed(session.data.lease, name) then
    local count, key, done = staff.whole(f.count or "1", 1, holdings.MAX_COUNT), f.k ~= "" and f.k or nil, nil
    if f.act == "in" then said, done = putIn(name, f.seen or "")
    elseif not count then said = "How many?"
    elseif f.act == "out" then said, done = takeOut(name, key, count)
    elseif name == owner and (f.act == "till" or f.act == "untill") then
      local ok, _, why -- the till pays for what is bought and sells what it holds: the owner fills it
      if key then ok, _, why = market:stock(name, key, count, f.act == "till", name)
      else ok, _, why = market:fund(name, count, f.act == "till", name) end
      said = ok and "Moved." or why
    end
    if done then counter:release() end -- the number was for one move of things
  end
  page(response, "At the counter", note(said))
  if not counter:claimed(session.data.lease, name) then
    return response:write("<p>Type the number on the shop's screen.</p>",
      form("/counter", session.token, "Continue", input("Number", "code")), link("/", "Back"))
  end
  local _, _, _, seen = counter:lying()
  response:write(form("/counter", session.token, "Put in what lies there", hidden("act", "in"), hidden("seen", seen)),
    "<p>You have ", tostring(books:balance(name)), " coins</p>")
  for key, n in pairs(books.items:of(name)) do response:write("<p>", e(names:things(n, key)), " (", e(key), ")</p>") end
  local what = input("Item id (empty: coins)", "k") .. input("How many", "count", "text", 1)
  response:write(form("/counter", session.token, "Take out", hidden("act", "out"), what))
  if name == owner then
    response:write("<p>Till: ", tostring(books:balance(market.till)), " coins</p>",
      form("/counter", session.token, "Into the till", hidden("act", "till"), what),
      form("/counter", session.token, "Out of the till", hidden("act", "untill"), what))
  end
  response:write(link("/", "Back"))
end)

assert(secure.loadCert(domain) or secure.newCert(domain))
staff.firstPassword(site.users, owner)
local server = http.server({ default = { root = DATA .. "/www", host = domain, secure = true, redirect = true,
  handlers = handlers } })
local scheduler = net.scheduler()
assert(server:start(scheduler))
counter:run(scheduler)
scheduler:run()
