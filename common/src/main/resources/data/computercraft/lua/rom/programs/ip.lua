-- ip: show and configure network interfaces.
local ui = require("trunkline.ui")

local argv, flags = ui.args({ ... })
if flags.help then
  print("Usage:")
  print(" ip                show all")
  print(" ip set <if> dhcp")
  print(" ip set <if> static")
  print("    <addr>/<len> [gw] [dns..]")
  print(" ip renew <if>")
  print(" ip release <if>")
  return
end
if not ui.requireNetwork() then return end

local function sortedNames(map)
  local names = {}
  for name in pairs(map) do names[#names + 1] = name end
  table.sort(names)
  return names
end

local function speed(down, up)
  local function one(value) return value and (math.floor(value / 1000) .. " kB/s") or "no limit" end
  return one(down) .. " down, " .. one(up) .. " up"
end

local function show()
  local interfaces = trunkline.interfaces()
  local names = sortedNames(interfaces)
  if #names == 0 then
    ui.fail("no network interface", "no_address",
      "Place a network interface next to this computer and cable it.")
    return
  end
  for _, name in ipairs(names) do
    local info = interfaces[name]
    ui.print(name .. " " .. (info.up and "up" or "DOWN") .. " " .. info.kind .. " " .. info.mode,
      info.up and colours.lime or colours.red)
    if info.address then
      print(" addr " .. info.address .. (info.prefix and ("/" .. info.prefix) or ""))
    else
      print(" addr none")
    end
    if info.gateway then print(" gw   " .. info.gateway) end
    if info.dns and #info.dns > 0 then print(" dns  " .. table.concat(info.dns, " ")) end
    if info.reason then print(" " .. tostring(info.reason)) end
    if info.restricted then
      ui.print(" No service on this network", colours.yellow)
      if info.portal then print(" " .. info.portal) end
    end
    if info.downLimit or info.upLimit then print(" speed " .. speed(info.downLimit, info.upLimit)) end
  end
  local why = ui.why()
  if why then ui.print(why, colours.yellow) end
  local ran, state = pcall(function() return require("trunkline.line").state() end)
  if ran and state and (state.downLimit or state.upLimit) then
    print("Line speed " .. speed(state.downLimit, state.upLimit))
  end
end

local command, name = argv[1], argv[2]
if not command or command == "show" then
  show()
  return
end

if not name then
  ui.fail("missing interface name", "invalid", "Run 'ip' to list interfaces.")
  return
end
local ok, code, message
if command == "set" then
  if argv[3] == "dhcp" then
    ok, code, message = trunkline.configure(name, { mode = "dhcp" })
  elseif argv[3] == "static" and argv[4] then
    local dnsServers = {}
    for i = 6, #argv do dnsServers[#dnsServers + 1] = argv[i] end
    ok, code, message = trunkline.configure(name, {
      mode = "static", address = argv[4], gateway = argv[5], dns = #dnsServers > 0 and dnsServers or nil,
    })
  else
    ui.fail("expected 'dhcp' or 'static <addr>/<len>'", "invalid", "Run 'ip --help'.")
    return
  end
elseif command == "renew" then
  ok, code, message = trunkline.renew(name)
elseif command == "release" then
  ok, code, message = trunkline.release(name)
else
  ui.fail("unknown command " .. command, "invalid", "Run 'ip --help'.")
  return
end

if ok then
  print("OK")
else
  ui.fail(message or "could not change " .. name, code)
end
