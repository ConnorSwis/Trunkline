-- pbx.sim: SIM cards of this exchange. It gives a number its login and writes the card through trunkline.sim's
-- drive. Run on the computer which runs pbxd.
--
--   local sim = require("pbx.sim")
--   sim.write("left", { number = "205", name = "Alice", wifi = { { name = "Town", password = "x" } },
--     home = "https://town.craft", contacts = { { name = "Shop", number = "100" } } })
--   sim.read("left")     sim.erase("left")
--
-- Failures are nil, code, message. The card holds only what its writer put on it.

local store = require("trunkline.store")

local sim = {}

sim.CONFIG = "/etc/pbxd.cfg"
sim.DATA = "/srv/pbxd"
sim.KNOWN = "/etc/sim.cfg" -- networks written before, so that a password is typed once

local NO_EXCHANGE = "run this on the computer which runs pbxd (set it up with 'pbxd init')"

local card = require("trunkline.sim")
sim.findDrive, sim.read = card.findDrive, card.read

local function drive()
  local api = _G.trunkline_sim
  if not api then return nil, "unavailable", "this computer cannot write SIM cards" end
  return api
end

--- The exchange of this computer: its settings and data folder, or nil, code, message.
function sim.exchange(options)
  options = options or {}
  local path = options.config or sim.CONFIG
  local text = store.read(path)
  if not text then return nil, "no_exchange", NO_EXCHANGE end
  local pbx = require("pbx.server")
  local config, message = pbx.normalise(textutils.unserialise(text))
  if not config then return nil, "invalid", path .. ": " .. tostring(message) end
  return { config = config, data = options.data or sim.DATA, pbx = pbx }
end

--- Networks written from this computer before: { {name=, password=}, ... }.
sim.known = card.known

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
  store.writeTable(options and options.known or card.KNOWN, { wifi = all })
end

--- Writes a card. card: {number?, name?, wifi?, home?, contacts?, apps?, domain?, replace?}; without a number the
-- next free one is taken. Returns the number.
function sim.write(side, card, options)
  local api, code, message = drive()
  if not api then return nil, code, message end
  if type(card) ~= "table" then return nil, "invalid", "give a table such as { number = \"205\" }" end
  local before
  before, code, message = api.read(side)
  if not before then return nil, code, message end
  local exchange
  exchange, code, message = sim.exchange(options)
  if not exchange then return nil, code, message end
  local config, pbx = exchange.config, exchange.pbx

  local domain = card.domain or config.domain
  if domain ~= "" and domain ~= config.domain and not config.aliases[domain] then
    return nil, "invalid", domain .. " is not a domain of this exchange"
  end
  local provider = domain
  if provider == "" then
    provider = require("trunkline.net").localAddress()
    if not provider then return nil, "no_address", "this computer has no network address" end
  end

  ---@type string?
  local number = card.number and tostring(card.number)
  if not number then
    local problem
    number, problem = pbx.freeNumber(config, exchange.data)
    if not number then return nil, "limit", problem end
  end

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

  local login, undo, note = pbx.assignSim(config, exchange.data, number,
    -- An old copy of a card does not stand for the number the card has now.
    { name = card.name, replace = card.replace, card = not before.replaced and before.id or nil })
  if not login then
    return nil, undo, note -- here they are the code and the message
  end
  local ok, id
  ok, id, code, message = pcall(api.write, side, {
    number = number, account = login.account, password = login.password, exchange = provider --[[@as string]],
    domain = domain ~= "" and domain or nil, name = card.name, home = card.home, wifi = wifi,
    contacts = card.contacts or {}, apps = card.apps,
  })
  if not ok or not id then
    undo()
    if not ok then return nil, "invalid", tostring(id) end
    return nil, code, message
  end
  note(id)
  if before.number ~= "" and before.number ~= number then pbx.releaseSim(exchange.data, before.number, before.id) end
  if #wifi > 0 then remember(options, wifi) end
  return number
end

--- Blanks a card. The login it had at this exchange ends with it.
function sim.erase(side, options)
  local api, code, message = drive()
  if not api then return nil, code, message end
  local before
  before, code, message = api.read(side)
  if not before then return nil, code, message end
  local exchange = sim.exchange(options)
  local id
  id, code, message = api.erase(side)
  if not id then return nil, code, message end
  if exchange and before.number ~= "" then
    exchange.pbx.releaseSim(exchange.data, before.number, before.id)
  end
  return true
end

return sim
