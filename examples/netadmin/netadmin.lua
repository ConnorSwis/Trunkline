-- netadmin: look at and manage the network from one screen.
local ui = require("trunkline.ui")
local net = require("trunkline.net")
local service = require("trunkline.service")
local diagnose = require("trunkline.diagnose")

local argv, flags = ui.args({ ... })
if flags.help then
  print("Usage: netadmin")
  print("  menu; number opens, q quit")
  print("netadmin <view> [arg]")
  print("  prints a view and exits")
  print("Views: status devices")
  print(" routes router services")
  print(" traffic domain <name>")
  print(" diagnose [host] [port]")
  return
end
if not ui.requireNetwork() then return end

local function sorted(map)
  local names = {}
  for name in pairs(map) do names[#names + 1] = name end
  table.sort(names)
  return names
end

local function router()
  return peripheral.find("trunkline_router")
end

-- A peripheral call which failed returns nil, code, message.
local function value(result, code, message)
  if result == nil then return nil, tostring(message or code) end
  return result
end

local noRouter = "No router attached. Place this computer beside a router to manage it."

---------------------------------------------------------------------------- views
-- Each view adds lines with put(text, colour).
local views = {}

function views.status(put)
  local interfaces = trunkline.interfaces()
  local names = sorted(interfaces)
  if #names == 0 then
    put("No network interface.", colours.red)
    put("Place an interface beside this computer.")
  end
  for _, name in ipairs(names) do
    local info = interfaces[name]
    put(name .. " " .. (info.up and "up" or "DOWN") .. " " .. info.kind, info.up and colours.lime or colours.red)
    put(" addr " .. (info.address and (info.address .. "/" .. info.prefix) or "none"))
    if info.gateway then put(" gw " .. info.gateway) end
    if #info.dns > 0 then put(" dns " .. table.concat(info.dns, " ")) end
    if info.reason then put(" " .. tostring(info.reason), colours.orange) end
  end
end

-- A router shows its lists only to a computer its owner has allowed, or one which knows its password.
local LOCKED = "not allowed yet: on the router, Computers, press Allow"

function views.devices(put)
  put("Attached devices:", colours.yellow)
  local found = false
  for _, name in ipairs(peripheral.getNames()) do
    local kind = peripheral.getType(name)
    if kind:sub(1, 10) == "trunkline_" then
      found = true
      local device = peripheral.wrap(name)
      local status = device.info() or {}
      put(" " .. name .. " " .. kind:sub(11) .. " " .. (status.linked == false and "unlinked" or "ok"),
        status.linked == false and colours.orange or colours.white)
    end
  end
  if not found then put(" none") end
  local device = router()
  if not device then return end
  put("Router neighbours:", colours.yellow)
  local list, code = device.neighbours()
  if code == "denied" then
    if device.requestAccess then device.requestAccess(os.getComputerLabel() or "netadmin", { "lines" }) end
    return put(" " .. LOCKED, colours.orange)
  end
  list = list or {}
  if #list == 0 then put(" none") end
  for _, n in ipairs(list) do
    put(" " .. (n.side or "-") .. " " .. (n.address or "away"))
    put("  id " .. n.id, colours.lightGrey)
  end
  put("Addresses given:", colours.yellow)
  local leased = {}
  local rows = device.devices() or {}
  for _, row in ipairs(rows.devices or {}) do
    if row.lease then leased[#leased + 1] = row end
  end
  if #leased == 0 then put(" none") end
  for _, row in ipairs(leased) do
    put((" %s %s %s"):format(row.side or "-", row.lease.address, row.state))
  end
end

function views.routes(put)
  put("This computer:", colours.yellow)
  local list = trunkline.routes()
  if #list == 0 then put(" no routes") end
  for _, route in ipairs(list) do
    put(" " .. route.prefix .. " via " .. (route.gateway or route.interface))
  end
  local device = router()
  if not device then return put(noRouter, colours.lightGrey) end
  put("Router:", colours.yellow)
  local found, code = device.routes()
  if code == "denied" then return put(" " .. LOCKED, colours.orange) end
  for _, route in ipairs(found or {}) do
    put((" %s %s m%d %s"):format(route.prefix, route.gateway or route.side or "-", route.metric, route.source))
  end
end

local function ruleText(rule)
  local port = rule.port
  if type(port) == "table" then port = port[1] .. "-" .. port[2] end
  return rule.action .. " " .. (rule.proto or "any") .. (rule.from and (" from " .. rule.from) or "")
    .. (rule.to and (" to " .. rule.to) or "") .. (port and (" port " .. port) or "")
end

function views.router(put)
  local device = router()
  if not device then return put(noRouter, colours.orange) end
  local status = device.info() or {}
  put("Router " .. (status.unlocked and "(unlocked)" or "(locked: u)"), colours.yellow)
  put("Keys: u unlock, a add rule, d delete rule, p port on/off, h DHCP on/off", colours.lightGrey)
  local ports, code = device.ports()
  if code == "denied" then return put("Locked: u and the password.", colours.orange) end
  for _, port in ipairs(ports or {}) do
    put((" %s %s%s"):format(port.side, not port.enabled and "disabled" or port.linked and "up" or "no link",
      port.dhcp and " dhcp" or ""), port.enabled and port.linked and colours.lime or colours.lightGrey)
    if port.address then put("  " .. port.address) end
  end
  put("Firewall (first match wins):", colours.yellow)
  local found, why, message = device.rules()
  if not found then
    return put(" " .. (why == "denied" and LOCKED or tostring(message or why)), colours.orange)
  end
  local rules = found.firewall or {}
  if #rules == 0 then put(" no rules: everything allowed") end
  for i, rule in ipairs(rules) do put(" " .. i .. " " .. ruleText(rule)) end
end

function views.services(put)
  local config, _, message = service.load()
  if not config then return put(message, colours.red) end
  local status = service.status()
  local names = service.names(config)
  if #names == 0 then put("Press e to enable a service.") end
  for _, name in ipairs(names) do
    local live = status.services[name]
    local state = not config.services[name].enabled and "disabled" or (live and live.state) or "not running"
    put(name .. ": " .. state, state == "running" and colours.lime or colours.orange)
    if live and live.detail then put("  " .. live.detail, colours.lightGrey) end
  end
  if #names > 0 and not status.alive then put("Supervisor stopped. Run 'service run'.", colours.orange) end
end

local function counters()
  local out = {}
  for name, info in pairs(trunkline.interfaces()) do
    out[name] = { rx = info.rxBytes, tx = info.txBytes, drops = info.drops }
  end
  local device = router()
  local hidden = false
  for _, port in ipairs(device and device.ports() or {}) do
    -- What a port has carried is told only to who may read the router.
    if port.linked and not port.rxBytes then
      hidden = true
    elseif port.linked then
      out["port " .. port.side] = { rx = port.rxBytes, tx = port.txBytes, drops = port.drops }
    end
  end
  return out, hidden
end

function views.traffic(put)
  local before, started = counters(), os.clock()
  sleep(1)
  local after, hidden = counters()
  local seconds = math.max(0.05, os.clock() - started)
  put("Bytes per second:", colours.yellow)
  for _, name in ipairs(sorted(after)) do
    local a, b = before[name] or after[name], after[name]
    put(name)
    put((" in %d out %d"):format((b.rx - a.rx) / seconds, (b.tx - a.tx) / seconds))
    put((" total %d/%d drops %d"):format(b.rx, b.tx, b.drops), colours.lightGrey)
  end
  if hidden then put("Router ports: " .. LOCKED, colours.orange) end
end

function views.domain(put, name)
  local registry = require("trunkline.registry")
  if not name or name == "" then
    put("Local domain keys:", colours.yellow)
    local files = fs.isDir(registry.KEY_DIR) and fs.list(registry.KEY_DIR) or {}
    local found = false
    for _, file in ipairs(files) do
      local domain = file:match("^([^%.].*)%.key$")
      if domain then
        found = true
        put(" " .. domain)
      end
    end
    if not found then put(" none. Run 'netsetup'.") end
    return
  end
  local reply, code, message = registry.info(name)
  if not reply then
    put(name .. ": " .. tostring(message), colours.red)
    put("Next: " .. select(2, diagnose.explain(code)))
    return
  end
  put(name .. (reply.lease == 0 and " does not expire"
    or " expires in " .. math.floor(reply.expiresIn / 86400) .. " days"), colours.yellow)
  for _, ns in ipairs(reply.ns or {}) do put(" NS " .. ns.host .. " " .. ns.a) end
  for _, rr in ipairs(reply.records or {}) do
    put(" " .. rr.n .. " " .. rr.t .. " " .. tostring(rr.a or rr.d or rr.s)
      .. (rr.port and (":" .. rr.port) or "") .. " " .. rr.ttl .. "s")
  end
end

function views.diagnose(put, target, port)
  for _, check in ipairs(diagnose.run(target, tonumber(port))) do
    put((check.ok and "ok   " or "FAIL ") .. check.title, check.ok and colours.lime or colours.red)
    if check.detail then put("     " .. check.detail) end
    if check.fix then put("     Do: " .. check.fix, colours.yellow) end
  end
end

local order = {
  { "status", "Interfaces" }, { "devices", "Devices & neighbours" }, { "routes", "Routes" },
  { "router", "Router, firewall, DHCP" }, { "services", "Services" }, { "traffic", "Traffic" },
  { "domain", "Domain records" }, { "diagnose", "Diagnose" },
}

if argv[1] then
  if not views[argv[1]] then
    ui.fail("no view called " .. argv[1], "invalid", "Run 'netadmin --help'.")
    return
  end
  views[argv[1]](function(text, colour)
    ui.print(text, colour)
  end, argv[2], argv[3])
  return
end

---------------------------------------------------------------------------- actions
local function prompt(question, default)
  local _, height = term.getSize()
  term.setCursorPos(1, height)
  term.clearLine()
  return ui.ask(question, default)
end

local function done(ok, message)
  if ok then return "Done." end
  return "Failed: " .. tostring(message)
end

local function peripheralDone(result, code, message)
  return done(value(result, code, message))
end

local actions = {}

actions.router = { keys = "u a d p h" }
function actions.router.u(device)
  term.setCursorPos(1, select(2, term.getSize()))
  term.clearLine()
  write("Password: ")
  return peripheralDone(device.unlock(ui.fromDisplay(read("*"))))
end

function actions.router.a(device)
  local rule = { action = prompt("allow or deny", "deny") }
  local proto = prompt("stream datagram icmp (blank any)")
  if proto ~= "" then rule.proto = proto end
  local from = prompt("from net/len (blank any)")
  if from ~= "" then rule.from = from end
  local to = prompt("to net/len (blank any)")
  if to ~= "" then rule.to = to end
  local port = tonumber(prompt("port (blank any)"))
  if port then rule.port = port end
  local current, _, why = device.rules()
  if not current then return "Failed: " .. tostring(why) end
  local rules = current.firewall
  local at = tonumber(prompt("position", tostring(#rules + 1))) or #rules + 1
  table.insert(rules, math.max(1, math.min(at, #rules + 1)), rule)
  return peripheralDone(device.setRules({ firewall = rules }))
end

function actions.router.d(device)
  local current, _, why = device.rules()
  if not current then return "Failed: " .. tostring(why) end
  local rules = current.firewall
  local at = tonumber(prompt("delete rule number"))
  if not at or not rules[at] then return "Rule not found." end
  table.remove(rules, at)
  return peripheralDone(device.setRules({ firewall = rules }))
end

local function portToggle(field)
  return function(device)
    local side = prompt("side (up down north ...)")
    local ports, _, why = device.ports()
    if not ports then return "Failed: " .. tostring(why) end
    for _, port in ipairs(ports) do
      if port.side == side then return peripheralDone(device.setPort(side, { [field] = not port[field] })) end
    end
    return "Invalid side."
  end
end
actions.router.p = portToggle("enabled")
actions.router.h = portToggle("dhcp")

actions.routes = { keys = "a:add d:delete (router)" }
function actions.routes.a(device)
  local prefix, via = prompt("network/len"), prompt("via address")
  return peripheralDone(device.setRoute(prefix, { via = via, metric = tonumber(prompt("metric", "1")) }))
end
function actions.routes.d(device)
  return peripheralDone(device.setRoute(prompt("network/len"), false))
end

actions.services = { keys = "e:on x:off r:again", noDevice = true }
local function serviceAction(operation)
  return function()
    local name = prompt("service name")
    if operation == "enable" and not shell.resolveProgram(name) then return "No program called " .. name end
    local ok, _, message = service[operation](name)
    if ok and operation == "enable" and not service.status().alive and multishell then
      shell.openTab("/rom/programs/service.lua", "run")
    end
    return done(ok, message)
  end
end
actions.services.e = serviceAction("enable")
actions.services.x = serviceAction("disable")
actions.services.r = serviceAction("restart")

---------------------------------------------------------------------------- screen
local current, lines, scroll, message, argument, port = nil, {}, 0, "", nil, nil

local function refresh()
  lines = {}
  if not current then
    for i, entry in ipairs(order) do lines[i] = { i .. " " .. entry[2] } end
    return
  end
  local width = term.getSize()
  views[current](function(text, colour)
    text = ui.toDisplay(text)
    repeat
      lines[#lines + 1] = { text:sub(1, width), colour }
      text = text:sub(width + 1)
    until text == ""
  end, argument, port)
end

local function draw()
  local width, height = term.getSize()
  local room = height - 2
  scroll = math.max(0, math.min(scroll, #lines - room))
  ui.row(1, current and ("netadmin: " .. current) or "netadmin", colours.white, colours.blue)
  for row = 1, room do
    local line = lines[scroll + row]
    ui.row(row + 1, line and line[1] or "", line and line[2])
  end
  local footer = message
  if footer == "" then
    footer = not current and "1-8 open  q quit"
      or ((actions[current] and actions[current].keys .. " " or "r:reload ") .. "b:back")
  end
  ui.row(height, ui.clip(footer, width), colours.black, colours.lightGrey)
  ui.reset()
end

local function open(name)
  current, scroll, message, argument, port = name, 0, "", nil, nil
  if name == "domain" then
    refresh()
    draw()
    argument = prompt("domain (blank: list)")
  elseif name == "diagnose" then
    argument = prompt("host to test (blank: none)")
    ui.row(select(2, term.getSize()), "Checking...")
  end
  refresh()
end

refresh()
local running = true
local timer, due = os.startTimer(2), os.clock() + 2
local ok, err = pcall(function()
  while running do
    draw()
    local event, a = os.pullEvent()
    if event == "char" then
      message = ""
      local action = current and actions[current] and actions[current][a]
      if action then
        local device = router()
        if not device and not actions[current].noDevice then
          message = "No router attached."
        else
          message = action(device)
          refresh()
        end
      elseif a == "q" then
        running = false
      elseif a == "b" then
        current, scroll = nil, 0
        refresh()
      elseif a == "r" then
        refresh()
      elseif not current and order[tonumber(a)] then
        open(order[tonumber(a)][1])
      end
    elseif event == "key" then
      if a == keys.up then scroll = scroll - 1
      elseif a == keys.down then scroll = scroll + 1
      elseif a == keys.pageUp then scroll = scroll - 10
      elseif a == keys.pageDown then scroll = scroll + 10
      elseif a == keys.backspace then
        current, scroll, message = nil, 0, ""
        refresh()
      end
    elseif event == "mouse_scroll" then
      scroll = scroll + a
    elseif event == "term_resize" then
      refresh()
    end
    -- Judged by the clock, so that a lost timer event cannot stop the live views for good.
    if os.clock() >= due then
      os.cancelTimer(timer)
      timer, due = os.startTimer(2), os.clock() + 2
      if current == "traffic" or current == "services" then refresh() end
    end
  end
end)
ui.clear()
if not ok and err ~= "Terminated" then ui.fail(tostring(err), nil, "Run 'netadmin' again.") end
