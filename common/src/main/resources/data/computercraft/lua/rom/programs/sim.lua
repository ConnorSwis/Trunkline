-- sim: read, blank and write SIM cards in a disk drive beside this computer. Numbers and their passwords come from
-- a telephone company, which is a player's program (examples/exchange has a wizard of its own).
local ui = require("trunkline.ui")

local usage = {
  "sim read        show a card",
  "sim erase       blank a card",
  "sim write <number>",
  "  --account <name>",
  "  --password <p>",
  "  --exchange <address>",
  "  --name <name>",
  "  --side <drive>",
}

local argv, flags = ui.args({ ... }, { account = true, password = true, exchange = true, name = true, side = true })
local command = argv[1]

if flags.help then
  for _, line in ipairs(usage) do print(line) end
  return
end

if not command then
  for _, line in ipairs(usage) do print(line) end
  return
end
-- A telephone company keeps count of its own cards: erasing one behind its back would leave the number in use.
if command == "erase" and fs.exists("/etc/pbxd.cfg") then
  print("This computer is a phone company.")
  print("Run /pkg/exchange/sim.lua instead.")
  return
end

if not ui.requireNetwork() then return end
local sim = require("trunkline.sim")
local side = flags.side or sim.findDrive()
if not side then return ui.fail("no disk drive", "no_drive", "Put a disk drive beside this computer.") end

local function failed(code, message)
  local hints = { no_drive = "Put a disk drive beside this computer.", no_sim = "Put a SIM card in the drive.",
    rate_limited = "Wait a second and try again." }
  ui.fail(tostring(message), code, hints[code] or "sim --help")
end

if command == "read" then
  local on, code, message = sim.read(side)
  if not on then return failed(code, message) end
  if on.replaced then return print("An old copy of a card. It no longer works.") end
  if on.blank then return print("Blank SIM.") end
  print("Number   " .. on.number)
  if on.name ~= "" then print("Name     " .. ui.toDisplay(on.name)) end
  if on.domain ~= "" then print("Provider " .. on.domain) end
  for _, network in ipairs(on.wifi) do print("Wi-Fi    " .. ui.toDisplay(network)) end
  if on.home ~= "" then print("Home     " .. ui.toDisplay(on.home)) end
  for _, contact in ipairs(on.contacts) do
    print("Contact  " .. ui.toDisplay(contact.name) .. " " .. contact.number)
  end
elseif command == "erase" then
  local ok, code, message = sim.erase(side)
  if not ok then return failed(code, message) end
  print("Blank again.")
elseif command == "write" then
  local id, code, message = sim.write(side, { number = argv[2], account = flags.account, password = flags.password,
    exchange = flags.exchange, name = flags.name and ui.fromDisplay(flags.name) or nil })
  if not id then return failed(code, message) end
  print("Ready. Put it in a phone.")
else
  ui.fail("no command " .. tostring(command), "invalid", "sim --help")
end
