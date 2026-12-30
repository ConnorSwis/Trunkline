-- dnsd: authoritative name server and caching resolver.
local ui = require("trunkline.ui")
local store = require("trunkline.store")

local argv, flags = ui.args({ ... }, { config = true })
local configPath = flags.config or "/etc/dnsd.cfg"

if flags.help then
  print("Usage:")
  print(" dnsd              run")
  print(" dnsd init [zone ip]")
  print(" dnsd add <zone> <host>")
  print("   <type> <value..>")
  print(" dnsd remove <zone>")
  print("   <host> [type]")
  print(" dnsd delegate <zone>")
  print("   <sub> <server-ip>")
  print(" dnsd list  reload")
  print("host @ = zone, * = any")
  print("--config <file>")
  return
end

local function defaults()
  return {
    port = 53,
    recursive = true,
    roots = { "10.255.0.53" },
    zones = {},
    log = "/srv/dnsd/dnsd.log",
  }
end

local function load()
  local config, _, message = store.readTable(configPath, defaults())
  if not config then
    ui.fail(message, "invalid", "Fix or delete " .. configPath)
    return nil
  end
  for key, value in pairs(defaults()) do
    if config[key] == nil then config[key] = value end
  end
  return config
end

local config = load()
if not config then return end
local command = argv[1]
local dnsserver = require("trunkline.dnsserver")

local function buildZones(from)
  local zones, names = {}, {}
  for name in pairs(from.zones) do names[#names + 1] = name end
  table.sort(names)
  for _, name in ipairs(names) do
    local zone, _, message = dnsserver.zone(name, from.zones[name])
    if not zone then return nil, "zone " .. name .. ": " .. tostring(message) end
    zones[#zones + 1] = zone
  end
  return zones
end

-- Save an edited configuration once it still builds, and tell a running server.
local function publish(done)
  local zones, message = buildZones(config)
  if not zones then
    ui.fail(message, "invalid", "Run 'dnsd --help'.")
    return false
  end
  if not store.writeTable(configPath, config) then
    ui.fail("cannot write " .. configPath, "limit")
    return false
  end
  os.queueEvent("trunkline_dnsd_reload")
  print(done)
  return true
end

if command == "init" then
  local zoneName, address = argv[2], argv[3]
  if zoneName then
    if not address then
      ui.fail("usage: dnsd init <zone> <ip>", "invalid", "Give this server's address.")
      return
    end
    if config.zones[zoneName] then
      print("Zone " .. zoneName .. " already exists.")
      return
    end
    config.zones[zoneName] = {
      { name = "@", type = "A", value = address },
      { name = "ns", type = "A", value = address },
    }
    publish("Zone " .. zoneName .. " created. Run 'dnsd' or 'service enable dnsd'.")
  elseif fs.exists(configPath) then
    print(configPath .. " already exists.")
  elseif publish("Wrote " .. configPath) then
    print("Next: dnsd init <zone> <ip>")
  end
  return
end

local function append(zoneName, entry)
  config.zones[zoneName] = config.zones[zoneName] or {}
  table.insert(config.zones[zoneName], entry)
end

if command == "add" then
  local zoneName, host, type, value = argv[2], argv[3], argv[4] and argv[4]:upper(), argv[5]
  if not value then
    ui.fail("usage: dnsd add <zone> <host> <type> <value>", "invalid", "Run 'dnsd --help'.")
    return
  end
  local entry = { name = host, type = type, value = value }
  if type == "MX" and argv[6] then entry.priority, entry.value = tonumber(argv[5]), argv[6] end
  if type == "SRV" then
    entry.priority, entry.weight, entry.port, entry.value = tonumber(argv[5]), tonumber(argv[6]), tonumber(argv[7]), argv[8]
  end
  if type == "TXT" then entry.value = ui.fromDisplay(table.concat(argv, " ", 5)) end
  append(zoneName, entry)
  publish("Added.")
  return
end

if command == "delegate" then
  local zoneName, sub, address = argv[2], argv[3], argv[4]
  if not address then
    ui.fail("usage: dnsd delegate <zone> <sub> <server-ip>", "invalid", "Run 'dnsd --help'.")
    return
  end
  append(zoneName, { name = sub, type = "NS", value = "ns." .. sub })
  append(zoneName, { name = "ns." .. sub, type = "A", value = address })
  publish("Delegated " .. sub .. "." .. zoneName .. " to " .. address .. ".")
  return
end

if command == "remove" then
  local zoneName, host, type = argv[2], argv[3], argv[4] and argv[4]:upper()
  if not host then
    ui.fail("usage: dnsd remove <zone> <host> [type]", "invalid", "Run 'dnsd --help'.")
    return
  end
  local entries, removed = config.zones[zoneName] or {}, 0
  for i = #entries, 1, -1 do
    if entries[i].name == host and (not type or tostring(entries[i].type):upper() == type) then
      table.remove(entries, i)
      removed = removed + 1
    end
  end
  if removed == 0 then
    ui.fail("no such record", "not_found", "Run 'dnsd list'.")
    return
  end
  publish("Removed " .. removed .. " record(s).")
  return
end

if command == "reload" then
  local zones, message = buildZones(config)
  if not zones then
    ui.fail(message, "invalid", "Fix " .. configPath)
    return
  end
  os.queueEvent("trunkline_dnsd_reload")
  print("Configuration is valid; a running dnsd reloads it.")
  return
end

if command ~= "list" and not ui.requireNetwork() then return end
local zones, problem = buildZones(config)
if not zones then
  ui.fail(problem, "invalid", "Fix " .. configPath)
  return
end

if command == "list" then
  for _, zone in ipairs(zones) do
    print("zone " .. (zone.name == "" and "." or zone.name))
    for _, recordName in ipairs(zone.names) do
      for _, rr in ipairs(zone.records[recordName]) do
        print(" " .. rr.n .. " " .. rr.t .. " " .. tostring(rr.a or rr.d or rr.s))
      end
    end
  end
  return
elseif command then
  ui.fail("unknown command " .. command, "invalid", "Run 'dnsd --help'.")
  return
end

local net = require("trunkline.net")
local log = require("trunkline.log").open(config.log)
local scheduler = net.scheduler(function(err) log:error(tostring(err)) end)

local function resolverFor(from)
  return from.recursive and dnsserver.resolver({ roots = from.roots }) or nil
end

local active = { zones = zones, resolver = resolverFor(config) }
local handle, code, message = dnsserver.start(active, {
  scheduler = scheduler, port = config.port, rate = config.rate,
  log = function(line) log:info(line) end,
})
if not handle then
  ui.fail("cannot listen on port " .. config.port .. ": " .. tostring(message), code)
  return
end

-- Zone reload: the file is checked every two seconds, and at once on 'dnsd reload'. A bad edit keeps the zones
-- which are already being served.
local loaded = store.read(configPath) or ""
scheduler:spawn(function()
  while true do
    net.wait(function(event)
      if event and event[1] == "trunkline_dnsd_reload" then return true end
      return false
    end, 2)
    local text = store.read(configPath) or ""
    if text ~= loaded then
      loaded = text
      local value = textutils.unserialise(text)
      local problem = "not a valid table"
      local rebuilt
      if type(value) == "table" then
        for key, default in pairs(defaults()) do
          if value[key] == nil then value[key] = default end
        end
        local ok
        ok, rebuilt, problem = pcall(buildZones, value)
        if not ok then rebuilt, problem = nil, rebuilt end
      end
      if rebuilt then
        active.zones, active.resolver = rebuilt, resolverFor(value)
        log:info("reloaded " .. #rebuilt .. " zone(s)")
        print("Reloaded " .. #rebuilt .. " zone(s).")
      else
        log:error("reload failed: " .. tostring(problem))
        printError("Reload failed, keeping the old zones: " .. tostring(problem))
      end
    end
  end
end)

print("dnsd on port " .. config.port .. ", " .. #zones .. " zone(s)")
print(config.recursive and "Recursion on." or "Authoritative only.")
print("Hold Ctrl+T to stop.")
local ok, err = pcall(scheduler.run, scheduler)
handle.close()
if not ok and err ~= "Terminated" then ui.fail(tostring(err), nil, "Check " .. config.log) end
