-- trunkline.sim: write, read and blank SIM cards lying in a disk drive beside this computer.
--
--   local sim = require("trunkline.sim")
--   sim.write("left", { number = "205", account = "205", password = "secret", exchange = "phone.acme.craft",
--     name = "Alice", wifi = { { name = "Town", password = "x" } }, home = "https://town.craft",
--     apps = { "dial.town.craft" } })
--   sim.read("left")     sim.erase("left")
--
-- Failures are nil, code, message. The card holds only what its writer put on it. The number, account and password
-- have to be known to a telephone exchange, which is a player's program (examples/exchange, docs/protocols/phone.md):
-- writing and erasing here touch the card only.

local store = require("trunkline.store")

local sim = {}

sim.KNOWN = "/etc/sim.cfg" -- networks written before, so that a password is typed once

local function drive()
  local api = _G.trunkline_sim
  if not api then return nil, "unavailable", "this computer cannot write SIM cards" end
  return api
end

--- The side with a drive holding a SIM card, or the first side with a drive, or nil. Only a drive touching the
-- computer can write a card.
function sim.findDrive()
  local api = drive()
  local first
  for _, name in ipairs(redstone.getSides()) do
    if peripheral.getType(name) == "drive" then
      first = first or name
      if api and api.read(name) then return name end
    end
  end
  return first
end

--- Networks written from this computer before: { {name=, password=}, ... }.
function sim.known(options)
  local saved = store.readTable(options and options.known or sim.KNOWN, {})
  return type(saved) == "table" and type(saved.wifi) == "table" and saved.wifi or {}
end

local function remember(options, used)
  local all, seen = {}, {}
  for _, list in ipairs({ used, sim.known(options) }) do
    for _, network in ipairs(list) do
      if not seen[network.name] and #all < 16 then
        seen[network.name] = true
        all[#all + 1] = { name = network.name, password = network.password }
      end
    end
  end
  store.writeTable(options and options.known or sim.KNOWN, { wifi = all })
end

--- What is on the card: {blank, replaced, number, domain, exchange, name, wifi = names, home, contacts,
-- apps, id}.
function sim.read(side)
  local api, code, message = drive()
  if not api then return nil, code, message end
  return api.read(side)
end

--- Writes a card: {number, account, password, exchange, domain?, name?, home?, wifi?, contacts?,
-- apps? = up to 4 secure sites to offer}. exchange is the address or name of the phone company. Returns the card's id.
function sim.write(side, card, options)
  local api, code, message = drive()
  if not api then return nil, code, message end
  if type(card) ~= "table" then return nil, "invalid", "give a table such as { number = \"205\" }" end
  for _, field in ipairs({ "number", "account", "password", "exchange" }) do
    if type(card[field]) ~= "string" or card[field] == "" then
      return nil, "invalid", field .. " is missing; your phone company's program gives it (docs/protocols/phone.md)"
    end
  end
  local out = {}
  for key, value in pairs(card) do out[key] = value end
  local wifi = {}
  for i, network in ipairs(card.wifi or {}) do
    if type(network) ~= "table" or type(network.name) ~= "string" then
      return nil, "invalid", "wifi is a list of { name = , password = }"
    end
    local password = network.password
    if not password then
      for _, known in ipairs(sim.known(options)) do
        if known.name == network.name then password = known.password end
      end
    end
    wifi[i] = { name = network.name, password = password or "" }
  end
  out.wifi, out.contacts = wifi, card.contacts or {}
  local id
  id, code, message = api.write(side, out)
  if not id then return nil, code, message end
  if #wifi > 0 then remember(options, wifi) end
  return id
end

--- Blanks a card. Returns true. Ending the number's login is the phone company's part.
function sim.erase(side)
  local api, code, message = drive()
  if not api then return nil, code, message end
  local id
  id, code, message = api.erase(side)
  if not id then return nil, code, message end
  return true
end

return sim
