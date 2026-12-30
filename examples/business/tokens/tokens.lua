-- An arcade: buy tokens at a counter, spend them to open a door. tokens [settings, /etc/tokens.cfg]:
-- { domain, name, owner, coin (the item which buys one), price (of one entry), door, vault, counter }
-- The shared modules of this example lie in biz/, one folder up (examples/README.md).
package.path = "/pkg/members/?.lua;/pkg/desk/?.lua;" .. package.path
if shell then package.path = "/" .. fs.combine(shell.getRunningProgram(), "../../?.lua") .. ";" .. package.path end
local http, net = require("trunkline.http"), require("trunkline.net")
local secure = require("trunkline.secure")
local store = require("trunkline.store")
local staff = require("biz.staff")
local ledger = require("biz.ledger")
local counters = require("biz.counter")
local sites = require("biz.site")

local path = (...) or "/etc/tokens.cfg"
local config = store.readTable(path) or staff.setup(path, "New arcade", {
  { "domain", "Domain", "arcade.craft" }, { "name", "Name of the arcade", "The Arcade" },
  { "owner", "Owner username" }, { "coin", "One of which item buys a token", "minecraft:iron_ingot" },
  { "price", "Tokens for one entry", "1" }, { "door", "Side of the door", "left" } })
local domain = assert(config.domain, "settings need a domain")
local owner = config.owner and config.owner:lower()
local price = assert(staff.whole(config.price or 1), "price is a whole number of tokens")

local DATA = "/srv/tokens"
fs.makeDir(DATA)
local books = ledger.open(DATA) -- an account holds tokens
local counter, _, broken = counters.new({ dir = DATA, vault = config.vault or "top", counter = config.counter or "back",
  money = { { item = config.coin or "minecraft:iron_ingot", value = 1 } }, unit = "tokens", place = "the arcade",
  heading = { config.name or domain, "https://" .. domain }, booked = function(id) return books.done[id] ~= nil end })
assert(counter, broken)

local function newId(kind) return kind .. "-" .. _G.trunkline.crypto.toHex(_G.trunkline.crypto.randomBytes(8)) end
local e, page, form, input, link, note = staff.e, staff.page, staff.form, staff.input, staff.link, staff.note

local function home(response, session, said)
  local name = session.data.name
  page(response, config.name or domain, note(said))
  if not name then
    return response:write(form("/", session.token, "Sign in", input("Name", "name"),
      input("Password", "password", "password")), link("/open", "Open an account"))
  end
  response:write("<p>", e(name), ": ", tostring(books:balance(name)), " tokens</p>", link("/counter", "Buy tokens"),
    form("/door", session.token, "Open the door (" .. price .. ")"), form("/out", session.token, "Sign out"))
end

---@type trunkline.net.Scheduler?, integer
local scheduler, opened = nil, 0
local site = assert(sites.new({ host = domain, name = config.name or domain, dir = DATA, config = config,
  owner = owner, home = home }))
local handlers = site:mount({})

handlers["/door"] = site:guard(function(request, response, session)
  local name = session.data.name
  if books:balance(name) < price then return home(response, session, "Buy more tokens first.") end
  assert(books:post(newId("door"), name, ledger.FEES, price, "entry"))
  local side = config.door or "left"
  redstone.setOutput(side, true)
  opened = opened + 1 -- only the latest entry closes the door
  scheduler:spawn(function(mine) sleep(3) if mine == opened then redstone.setOutput(side, false) end end, opened)
  return home(response, session, "The door is open. In you go.")
end)

local function buy(name, seen)
  local id = newId("buy")
  local done, _, why = counter:takeIn(id, name, { seen = seen, ready = (books:intake(name)),
    accept = function() return false, "Only coins are taken." end,
    book = function(value)
      assert(books:post(id, "cash", name, value, "bought", { restore = true }))
      return true
    end })
  if not done then return why end
  counter:release()
  return "You bought " .. done.value .. " tokens."
end

-- The owner takes what was spent at the door, as coins. Books first: what could not come out goes back.
local function collect()
  local amount, held = books:balance(ledger.FEES), books.items:held()
  local plan, _, why = counter:coins(amount, held)
  if not plan then return why end
  local id, paid = newId("collect"), 0
  local took, _, message = counter:handOut(id, owner, plan, {
    book = function() return books:post(id, ledger.FEES, "cash", amount, "collected") end,
    settle = function(moved)
      paid = counter:value(moved)
      if paid < amount then
        books:post(id .. "-back", "cash", ledger.FEES, amount - paid, "not paid out", { restore = true })
      end
    end })
  if not took then return message end
  counter:release()
  return "Collected " .. paid .. " coins."
end

handlers["/counter"] = site:guard(function(request, response, session)
  local name, f, said = session.data.name, request.form, nil
  if request.method == "POST" and f.code then
    local ok, _, why = counter:check(name, f.code, tostring(request.remoteAddress))
    if ok then session.data.lease = counter:claim(name) else said = why end
  elseif request.method == "POST" and counter:claimed(session.data.lease, name) then
    if f.act == "buy" then said = buy(name, f.seen or "") elseif name == owner then said = collect() end
  end
  page(response, "At the counter", note(said))
  if not counter:claimed(session.data.lease, name) then
    return response:write("<p>Put coins in the counter, then type the number on the arcade's screen.</p>",
      form("/counter", session.token, "Continue", input("Number", "code")), link("/", "Back"))
  end
  local value, _, _, seen = counter:lying()
  response:write("<p>In the counter: ", tostring(value), " tokens' worth</p>",
    form("/counter", session.token, "Buy tokens", staff.hidden("act", "buy"), staff.hidden("seen", seen)))
  if name == owner then
    local spent = books:balance(ledger.FEES)
    response:write(form("/counter", session.token, "Collect " .. spent, staff.hidden("act", "collect")))
  end
  response:write(link("/counter", "Look again"), link("/", "Back"))
end)

assert(secure.loadCert(domain) or secure.newCert(domain))
staff.firstPassword(site.users, owner)
local server = http.server({ default = { root = DATA .. "/www", host = domain, secure = true, redirect = true,
  handlers = handlers } })
scheduler = net.scheduler()
assert(server:start(scheduler))
counter:run(scheduler)
scheduler:run()
