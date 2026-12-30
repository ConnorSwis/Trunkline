-- trunkline.sim with a stand-in for the drive (the real one is Java): what reaches the card, what the exchange
-- keeps, and what is taken back.
local sim = require("pbx.sim")
local pbx = require("pbx.server")
local auth = require("trunkline.auth")

local card, written, refuse
_G.trunkline_sim = {
  read = function() return { id = card.id, blank = card.number == "", number = card.number, wifi = {} } end,
  write = function(_, value)
    if refuse then return nil, "storage_full", "the SIM could not be saved" end
    written, card.number, card.id = value, value.number, "card-1"
    return card.id
  end,
  erase = function()
    card.number = ""
    return card.id
  end,
}

local function setup(name)
  local root = "/t/sim-" .. name
  fs.delete(root)
  local store = require("trunkline.store")
  store.writeTable(root .. "/pbxd.cfg", assert(pbx.normalise({ domain = "acme.craft" })))
  card, written, refuse = { id = "", number = "" }, nil, false
  return { config = root .. "/pbxd.cfg", data = root .. "/data", known = root .. "/sim.cfg" }
end

local function login(options, number)
  local signups = assert(pbx.loadSignups(options.data))
  return signups.sims[number]
end

test("a card gets the next free number and a login only it can use", function()
  local options = setup("write")
  local first = pbx.SIGNUP.first
  local number = assert(sim.write("left", { name = "Alice", wifi = { { name = "Town", password = "pw" } } }, options))
  eq(number, tostring(first))
  eq(written.account, "sim." .. number); eq(written.domain, "acme.craft"); eq(written.exchange, "acme.craft")
  eq(written.name, "Alice"); eq(written.wifi[1].password, "pw")
  local record = login(options, number)
  eq(record.account, "sim." .. number); eq(record.card, "card-1")
  local crypto = _G.trunkline.crypto
  eq(crypto.toHex(auth.verifier(written.password, crypto.fromHex(record.salt), record.iterations)), record.verifier)
  eq(sim.known(options)[1].password, "pw")
  -- The next card takes the next number and the remembered password.
  card = { id = "", number = "" }
  local second = assert(sim.write("left", { wifi = { { name = "Town" } } }, options))
  eq(second, tostring(first + 1))
  eq(written.wifi[1].password, "pw")
end)

test("a number in use is only taken when told to", function()
  local options = setup("used")
  assert(sim.write("left", { number = "205" }, options))
  local verifier = login(options, "205").verifier
  card = { id = "", number = "" }
  local number, code = sim.write("left", { number = "205" }, options)
  eq(number, nil); eq(code, "exists")
  eq(login(options, "205").verifier, verifier)
  assert(sim.write("left", { number = "205", replace = true }, options))
  truthy(login(options, "205").verifier ~= verifier, "the old card still logs in")
end)

test("a write which the drive refuses leaves the exchange as it was", function()
  local options = setup("refused")
  refuse = true
  local number, code = sim.write("left", { number = "205" }, options)
  eq(number, nil); eq(code, "storage_full")
  eq(login(options, "205"), nil)
end)

test("a blanked card ends its own login only", function()
  local options = setup("erase")
  assert(sim.write("left", { number = "205" }, options))
  assert(sim.erase("left", options))
  eq(login(options, "205"), nil)
end)

test("without an exchange the writer is told", function()
  local options = setup("missing")
  options.config = "/t/sim-nowhere/pbxd.cfg"
  local number, code = sim.write("left", { number = "205" }, options)
  eq(number, nil); eq(code, "no_exchange")
end)
