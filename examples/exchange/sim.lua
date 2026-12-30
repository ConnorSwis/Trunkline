-- sim.lua of the exchange example: write, read and blank SIM cards in a disk drive beside the computer which
-- runs pbxd, with the number's login made at this exchange. Run it as /pkg/exchange/sim.lua.
-- The exchange's modules lie in pbx/, beside this program (README.md).
if shell then package.path = "/" .. fs.combine(shell.getRunningProgram(), "../?.lua") .. ";" .. package.path end
local ui = require("trunkline.ui")

local usage = {
  "sim            write a card, asking",
  "sim read       show a card",
  "sim erase      blank a card",
  "sim write <number>",
  "  --name <name>",
  "  --wifi <network>",
  "    [--password <p>]",
  "  --home <page>",
  "  --app <site>",
  "  --contact \"<name> <number>\"",
  "  --domain <domain>",
  "  --replace",
  "  --side <drive>",
}

if not ui.requireNetwork() then return end
local sim = require("pbx.sim")

-- --wifi and --contact may be given several times, a password after its network.
local function parse(args)
  local positional, card = {}, { wifi = {}, contacts = {}, apps = {} }
  local side
  local i = 1
  local function value()
    i = i + 1
    return args[i] and ui.fromDisplay(args[i]) or ""
  end
  while i <= #args do
    local arg = args[i]
    if arg == "--help" or arg == "-h" then
      return nil, nil, nil, true
    elseif arg == "--name" then card.name = value()
    elseif arg == "--wifi" then card.wifi[#card.wifi + 1] = { name = value() }
    elseif arg == "--password" then
      local password = value()
      local network = card.wifi[#card.wifi]
      if not network then return nil, "--password comes after its --wifi" end
      network.password = password
    elseif arg == "--home" then card.home = value()
    elseif arg == "--app" then card.apps[#card.apps + 1] = value():lower()
    elseif arg == "--domain" then card.domain = value():lower()
    elseif arg == "--side" then side = value()
    elseif arg == "--replace" then card.replace = true
    elseif arg == "--contact" then
      local name, number = value():match("^(.-)%s+(%S+)$")
      if not name then return nil, "--contact takes \"Name 100\"" end
      card.contacts[#card.contacts + 1] = { name = name, number = number }
    elseif arg:sub(1, 2) == "--" then
      return nil, "no option " .. arg
    else
      positional[#positional + 1] = arg
    end
    i = i + 1
  end
  return positional, card, side
end

local positional, card, side, help = parse({ ... })
if help then
  textutils.pagedPrint(table.concat(usage, "\n"))
  return
end
if not positional then return ui.fail(tostring(card), "invalid", "sim --help") end

side = side or sim.findDrive()
if not side then return ui.fail("no disk drive", "no_drive", "Put a disk drive beside this computer.") end

local command = positional[1]

local function failed(code, message)
  local hints = {
    no_drive = "Put a disk drive beside this computer.",
    no_sim = "Put a SIM card in the drive.",
    no_exchange = "Run sim on the computer that runs pbxd.",
    rate_limited = "Wait a second and try again.",
    exists = "Take another number, or say --replace.",
  }
  ui.fail(tostring(message), code, hints[code] or "sim --help")
end

local function show()
  local on, code, message = sim.read(side)
  if not on then return failed(code, message) end
  if on.replaced then return print("An old copy of a card. It no longer works.") end
  if on.blank then return print("Blank SIM.") end
  print("Number   " .. on.number)
  if on.name ~= "" then print("Name     " .. ui.toDisplay(on.name)) end
  if on.domain ~= "" then print("Provider " .. on.domain) end
  for _, network in ipairs(on.wifi) do print("Wi-Fi    " .. ui.toDisplay(network)) end
  if on.home ~= "" then print("Home     " .. ui.toDisplay(on.home)) end
  for _, app in ipairs(on.apps or {}) do print("App      " .. app) end
  for _, contact in ipairs(on.contacts) do
    print("Contact  " .. ui.toDisplay(contact.name) .. " " .. contact.number)
  end
end

local function write(request)
  local number, code, message = sim.write(side, request)
  if not number then
    failed(code, message)
    return false
  end
  print("Ready. Put it in a phone.")
  print("Number " .. number)
  return true
end

local function ask(question, default)
  local answer = ui.ask(question, default)
  if answer ~= "" then return answer end
end

local function wizard()
  local on, code, message = sim.read(side)
  if not on then return failed(code, message) end
  local exchange
  exchange, code, message = sim.exchange()
  if not exchange then return failed(code, message) end
  if not on.blank and not on.replaced then
    print("This card holds " .. on.number .. ". Writing replaces it.")
  end
  print("Enter skips a question.")
  local request = { wifi = {}, contacts = {} }

  local suggested = not on.blank and not on.replaced and on.number or exchange.pbx.freeNumber(exchange.config, exchange.data)
  request.number = ask("Number", suggested)
  request.name = ask("Name")

  local known = sim.known()
  local offered = {}
  for _, network in ipairs(known) do offered[#offered + 1] = network.name end
  for name, info in pairs(trunkline.interfaces()) do
    if info.kind == "wireless" then
      for _, network in ipairs(trunkline.networks(name) or {}) do
        local seen = false
        for _, have in ipairs(offered) do seen = seen or have == network.ssid end
        if not seen then offered[#offered + 1] = network.ssid end
      end
    end
  end
  if #offered > 0 then print("Networks: " .. ui.toDisplay(table.concat(offered, ", "))) end
  while #request.wifi < 8 do
    local name = ask(#request.wifi == 0 and "Wi-Fi network" or "Another network")
    if not name then break end
    local saved
    for _, network in ipairs(known) do
      if network.name == name then saved = network.password end
    end
    if not saved then
      io.write("Its password: ")
      saved = ui.fromDisplay(read("*") or "")
    end
    request.wifi[#request.wifi + 1] = { name = name, password = saved }
  end

  local domain = exchange.config.domain
  if domain ~= "" then request.domain = ask("Provider", domain) end
  request.home = ask("Home page")
  while #request.contacts < 16 do
    local name = ask(#request.contacts == 0 and "Contact name (shop, help desk)" or "Another contact")
    if not name then break end
    local number = ask("Its number")
    if number then request.contacts[#request.contacts + 1] = { name = name, number = number } end
  end

  -- Sites whose apps the card offers, as --app gives them.
  while true do
    local apps = {}
    for host in (ask("Apps to offer (site addresses)") or ""):gmatch("[^%s,]+") do apps[#apps + 1] = host:lower() end
    if #apps <= 4 then
      if #apps > 0 then request.apps = apps end
      break
    end
    print("At most 4.")
  end

  print("")
  print("Number " .. tostring(request.number) .. (request.name and ", " .. ui.toDisplay(request.name) or ""))
  for _, network in ipairs(request.wifi) do print("Wi-Fi " .. ui.toDisplay(network.name)) end
  if request.home then print("Home " .. ui.toDisplay(request.home)) end
  for _, contact in ipairs(request.contacts) do
    print("Contact " .. ui.toDisplay(contact.name) .. " " .. contact.number)
  end
  for _, app in ipairs(request.apps or {}) do print("App " .. app) end
  if not ui.confirm("Write the card?", true) then return print("Nothing written.") end

  while true do
    local number
    number, code, message = sim.write(side, request)
    if number then
      print("Ready. Put it in a phone.")
      return print("Number " .. number)
    end
    if code == "exists" then
      print(message)
      if not ui.confirm("Take it over?", false) then return print("Nothing written.") end
      request.replace = true
    else
      return failed(code, message)
    end
  end
end

if not command then
  wizard()
elseif command == "read" then
  show()
elseif command == "erase" then
  local ok, code, message = sim.erase(side)
  if not ok then return failed(code, message) end
  print("Blank again.")
elseif command == "write" then
  card.number = positional[2]
  write(card)
else
  ui.fail("no command " .. command, "invalid", "sim --help")
end
