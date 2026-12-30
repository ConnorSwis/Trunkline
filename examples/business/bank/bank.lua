-- A bank: online banking for customers (money and any item, business accounts, standing orders, swaps), staff,
-- an owner, a vault of real items, confirmations on the phone, refunds, signed receipts, goods delivered into an
-- account and payments to other banks. Usage: bank [settings file, /etc/bank.cfg] or bank members join <domain>
-- <code>. With no settings file it asks you. To make it yours: the folder is examples/business (examples/README.md). Edit the files in
-- bank/ (this file loads the others from beside it). docs/BUSINESS.md. The books are
-- biz.ledger; the items held for people and the chests are biz.holdings.
--
-- It needs: a registered domain whose key is on this computer, a DNS A record pointing here, and inventories
-- beside the computer (or on a wired network). The VAULT holds everything which belongs to customers; the
-- COUNTER is where they put things in and take them out. /etc/bank.cfg holds a table:
--   { domain = "bank.craft", name = "The Bank", owner = "sam", vault = "top", counter = "back",
--     money = { { item = "minecraft:emerald", value = 1 }, { item = "minecraft:emerald_block", value = 9 } },
--     unit = "coins", sign = "c" }
-- vault may be a list of inventories. Money can be changed later at the owner's desk. Also: accounts = {name = password}, signInWith = "members.other.craft" (their
-- members may sign in too), members = false (only the bank's own accounts), shops = { account = "shop.craft" }
-- (that site may deliver goods from that account), opening = { account = { ["mod:item"] = count } } (book what
-- lies unclaimed in the vault, once), peers = { ["other.craft"] = { ours = "our account there",
-- theirs = "their account here" } }, subscribers = { { url = "https://bell.craft/bank", key = "16 characters or
-- more, shared with it", types = { "payment.*", "mandate.*" } } } (computers told of payments, docs/PAYMENTS.md).
--
-- The rest of the bank lies beside this file: money.lua, cashier.lua (the counter), asking.lua (sign-in and the
-- phone), the pages, admin.lua with staff.lua and owner.lua, desk.lua and others.lua. What they share is one
-- table. The parts anybody can use again are biz.counter, agree, trade and site.
-- The shared modules of this example lie in biz/, one folder up (examples/README.md).
package.path = "/pkg/members/?.lua;/pkg/desk/?.lua;" .. package.path
if shell then package.path = "/" .. fs.combine(shell.getRunningProgram(), "../../?.lua") .. ";" .. package.path end
local http = require("trunkline.http")
local net = require("trunkline.net")
local web = require("trunkline.web")
local store = require("trunkline.store")
local secure = require("trunkline.secure")
local registry = require("trunkline.registry")
local ledger = require("biz.ledger")
local holdings = require("biz.holdings")
local staff = require("biz.staff")

if (...) == "members" then
  require("trunkline.accounts").command("web", "bank", { ... })
  return
end

local path = (...) or "/etc/bank.cfg"
local config = store.readTable(path)

-- At the computer, the first time: what counts as money is what the owner lays into the counter chest.
local function chooseMoney(made)
  local counter = peripheral.wrap(made.counter or "back")
  if not counter or not read then return end
  print("")
  print("Put one of each currency item")
  print("in the counter chest and press Enter.")
  print("Leave it empty to set up currency later.")
  read()
  local money, seen = {}, {}
  for _, stack in ipairs(holdings.stacks(counter)) do
    if stack.key == stack.name and not seen[stack.name] then
      seen[stack.name] = true
      write("Value of one " .. holdings.describe(counter, stack.slot, stack.key).label .. " (blank to skip): ")
      local value = staff.whole(read(), 1, holdings.MAX_VALUE)
      if value then money[#money + 1] = { item = stack.name, value = value } end
    end
  end
  if #money > 0 then
    write("Name of the unit [coins]: ")
    local unit = read()
    made.unit = unit ~= "" and unit:sub(1, 16) or "coins"
    write("Symbol, e.g. c or $ (optional): ")
    made.sign = read():sub(1, 3)
  end
  made.money = money
  assert(store.writeTable(path, made))
end

if not config then
  config = staff.setup(path, "New bank", {
    { "domain", "Domain", "bank.craft" }, { "name", "Name of the bank", "The Bank" },
    { "owner", "Owner username" }, { "vault", "Side of the vault", "top" },
    { "counter", "Side of the counter", "back" } })
  chooseMoney(config)
end
local domain = config.domain
local owner = config.owner and config.owner:lower()
local peers = config.peers or {}
assert(domain, "settings need a domain")
local DATA = "/srv/bank"
local users = web.users(DATA .. "/users", { max = config.max or 100 })
if not fs.exists(DATA) then fs.makeDir(DATA) end
local books = ledger.open(DATA)

local B = { config = config, domain = domain, owner = owner, peers = peers,
  counterName = config.counter or "back", DATA = DATA, users = users, books = books, settings = books.settings }
function B.newId(kind) return kind .. "-" .. _G.trunkline.crypto.toHex(_G.trunkline.crypto.randomBytes(8)) end

-- The parts run in this program's environment, one after the other.
local here = fs.getDir(debug.getinfo(1, "S").source:sub(2))
for _, part in ipairs({ "money", "cashier", "asking", "pages", "items", "prices", "counter", "send", "swaps",
    "payments", "business", "admin", "staff", "owner", "desk", "others" }) do
  assert(loadfile(fs.combine(here, part .. ".lua"), "t", _ENV))(B)
end
local settings, handlers, site = B.settings, B.handlers, B.site

---------------------------------------------------------------------------- run
for name, password in pairs(config.accounts or {}) do
  if not users:exists(name) then assert(users:register(name, password)) end
end
if not site.members.members then staff.firstPassword(users, owner) end
-- What the settings say lies in the vault for an account already (a shop's first stock) is booked once.
for account, list in pairs(config.opening or {}) do
  for key, count in pairs(list) do
    local id = "open-" .. account .. "-" .. key
    local free = (B.vault:counts()[key] or 0) - (books.items:held()[key] or 0)
    if not books.done[id] and site:known(account) and holdings.valid(key) and free >= count then
      for _, inventory in ipairs(B.vault.invs) do
        for _, stack in ipairs(holdings.stacks(inventory)) do
          if stack.key == key then B.remember(inventory, stack.slot, key) end
        end
      end
      books:post(id, "cash", account, 0, "opening stock",
        { items = { { from = "cash", to = account, key = key, count = count } } })
    end
  end
end
staff.frame(handlers, config.name or domain, nil, function(request)
  local session = B.sessions.peek and B.sessions:peek(request)
  return session and session.data.name
end)

local server = http.server({ default = { root = DATA .. "/www", host = domain, secure = true, redirect = true,
  handlers = handlers } })
local scheduler = net.scheduler()
assert(server:start(scheduler))
B.counter:run(scheduler) -- shows the number, and keeps it fresh
staff.publish("bank", B.section)

-- The phone's answer arrives as an event: move the money at once, whether or not anyone is looking.
scheduler:spawn(function()
  while true do
    local _, approval = os.pullEvent("trunkline_approval")
    B.asking:approved(approval)
    B.desk:approved(approval)
  end
end)

-- Subscribers are told. A call which has nothing to send reads nothing.
scheduler:spawn(function()
  while true do
    sleep(5)
    B.journal:deliver()
  end
end)

scheduler:spawn(function()
  while true do
    sleep(30)
    books:runStanding()
    B.desk:tick()
  end
end)

scheduler:spawn(function()
  while true do
    sleep(3600)
    secure.autoRenew()
    registry.autoRenew()
    B.desk.cert = B.certificate()
  end
end)

staff.run("bank", scheduler)
