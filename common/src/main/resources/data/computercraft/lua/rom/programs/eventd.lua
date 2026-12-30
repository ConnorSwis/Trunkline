-- eventd: delivers this computer's event journal to its subscribers, and turns what its routers, lines and fax
-- machines report into events. Settings in /etc/eventd.cfg, the journal in /srv/events. While it runs, a phone company,
-- printd and webd on this computer leave the delivering to it.
local ui = require("trunkline.ui")
local store = require("trunkline.store")

local argv, flags = ui.args({ ... }, { config = true, data = true })
local configPath = flags.config or "/etc/eventd.cfg"
local dataDir = flags.data or "/srv/events"

local usage = {
  "Usage: eventd [command]",
  " (none)  run",
  " add <url> <type..>",
  "  e.g. payment.*",
  " remove <url>",
  " list",
  " unlock <device>",
  "  to hear a router",
  " forget <device>",
}

if flags.help or argv[1] == "help" then
  textutils.pagedPrint(table.concat(usage, "\n"))
  return
end

if not ui.requireNetwork() then return end
local events = require("trunkline.events")

local function load()
  local data = store.read(configPath) or ""
  local config = data ~= "" and textutils.unserialise(data) or {}
  if type(config) ~= "table" then return nil, data end
  if type(config.unlock) ~= "table" then config.unlock = {} end
  return config, data
end

local function save(config)
  local written, code, message = store.writeTable(configPath, config)
  if not written then return ui.fail("cannot write " .. configPath .. ": " .. tostring(message), code) end
  return true
end

local function subscribers()
  return store.readTable(fs.combine(dataDir, "subscribers"), {}) or {}
end

local config, loaded = load()
if not config then return ui.fail(configPath .. " is damaged", "invalid", "Fix or delete it.") end

local journal, openCode, openMessage = events.open({ dir = dataDir })
if not journal then return ui.fail(tostring(openMessage), openCode, "Check " .. dataDir) end

local command = argv[1]
if command == "add" then
  if #argv < 3 then return ui.fail("say: eventd add <url> <type..>", "invalid", "eventd --help") end
  write("Shared key: ")
  local key = read("*")
  local ok, code, message = journal:subscribe(argv[2], key or "", { table.unpack(argv, 3) })
  if not ok then return ui.fail(tostring(message), code, "A key has 16 characters or more.") end
  print("Added " .. argv[2])
  return
elseif command == "remove" then
  local ok, code, message = journal:unsubscribe(argv[2] or "")
  if not ok then return ui.fail(tostring(message), code) end
  print("Removed.")
  return
elseif command == "list" then
  local stats, lines = journal:stats(), {}
  for _, entry in ipairs(subscribers()) do
    local state = stats.paused[entry.url] and "paused" or (tostring(stats.lag[entry.url] or 0) .. " waiting")
    lines[#lines + 1] = entry.url .. " " .. state
    lines[#lines + 1] = "  " .. table.concat(entry.types or entry.events or {}, " ")
  end
  if #lines == 0 then lines = { "Nobody subscribed." } end
  for name in pairs(config.unlock) do lines[#lines + 1] = "unlocks " .. name end
  textutils.pagedPrint(table.concat(lines, "\n"))
  return
elseif command == "unlock" then
  local device = argv[2]
  if not device then return ui.fail("say: eventd unlock <device>", "invalid", "eventd --help") end
  write("Device password: ")
  local password = read("*")
  if not password or password == "" then return ui.fail("no password given", "invalid") end
  if peripheral.isPresent(device) then
    local called, ok, code, message = pcall(peripheral.call, device, "unlock", password)
    if not called or not ok then
      return ui.fail(tostring(called and message or ok), called and code or nil, "Nothing was saved.")
    end
  else
    print("Not attached yet; saved.")
  end
  config.unlock[device] = password
  if save(config) then print("Saved in " .. configPath) end
  return
elseif command == "forget" then
  config.unlock[argv[2] or ""] = nil
  if save(config) then print("Forgotten.") end
  return
elseif command then
  return ui.fail("unknown command " .. command, "invalid", "eventd --help")
end

local kept, keptCode, keptMessage = journal:keep()
if not kept then return ui.fail(keptMessage, keptCode, "Stop the other eventd.") end

local net = require("trunkline.net")
local log = require("trunkline.log").open(fs.combine(dataDir, "eventd.log"), { maxBytes = 8192 })
local scheduler = net.scheduler(function(err) log:error(tostring(err)) end)

-- What waits to be worked on. Device events are hints, so a full queue drops the newest.
local queue, MAX_QUEUE = {}, 64
local locked, shown, waiting = nil, nil, 0

local function push(item)
  if #queue >= MAX_QUEUE then return end
  queue[#queue + 1] = item
  os.queueEvent("trunkline_eventd")
end

local function draw()
  local height = select(2, term.getSize())
  local now = table.concat({ #subscribers(), waiting, tostring(locked) }, "\n")
  if now == shown then return end
  shown = now
  ui.clear()
  ui.row(1, "eventd", colours.black, colours.lightGrey)
  ui.row(2, "Subscribers " .. #subscribers())
  ui.row(3, "Waiting " .. waiting)
  if locked then ui.row(5, locked, colours.orange) end
  ui.row(height, "Q quit", colours.black, colours.lightGrey)
  ui.reset()
end

local function unlock()
  locked = nil
  for device, password in pairs(config.unlock) do
    if peripheral.isPresent(device) then
      local called, ok = pcall(peripheral.call, device, "unlock", password)
      if not called or not ok then
        locked = "Cannot unlock " .. device
        log:warn(locked)
      end
    end
  end
end

scheduler:spawn(function()
  while true do
    journal:keep()
    sleep(2)
  end
end)

-- Only listens, so that nothing is missed while a device is being asked.
scheduler:spawn(function()
  while true do
    local event = table.pack(os.pullEvent())
    if events.deviceEvent(event[1]) then
      push(event)
    elseif event[1] == "peripheral" then
      push({ relink = true })
    end
  end
end)

scheduler:spawn(function()
  while true do
    local item = table.remove(queue, 1)
    if not item then
      os.pullEvent("trunkline_eventd")
    elseif item.relink then
      unlock()
    else
      local ok, result, code, message = pcall(journal.device, journal, table.unpack(item, 1, item.n))
      if not ok then
        if result == "Terminated" then error(result, 0) end
        log:error(tostring(result))
      elseif result == nil and code then
        log:warn(tostring(item[1]) .. ": " .. tostring(message))
      end
    end
  end
end)

scheduler:spawn(function()
  while true do
    local ok, due, _, left = pcall(journal.deliver, journal)
    if ok then
      waiting = left or 0
    else
      if due == "Terminated" then error(due, 0) end
      log:error(tostring(due))
    end
    -- Parsed only when the text has changed.
    if (store.read(configPath) or "") ~= loaded then
      local fresh, data = load()
      loaded = data
      if fresh then
        config = fresh
        push({ relink = true })
      end
    end
    draw()
    sleep(2)
  end
end)

scheduler:spawn(function()
  while true do
    local _, char = os.pullEvent("char")
    if char:lower() == "q" then
      scheduler:stop()
      return
    end
  end
end)

push({ relink = true })
draw()
local ok, err = pcall(scheduler.run, scheduler)
journal:leave()
ui.clear()
if not ok and err ~= "Terminated" then return ui.fail(tostring(err), nil, "Check " .. dataDir .. "/eventd.log") end
print("eventd stopped.")
