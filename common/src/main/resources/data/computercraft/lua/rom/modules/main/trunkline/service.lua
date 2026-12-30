-- Trunkline: background services. The list lives in /etc/service.cfg and a supervisor keeps the enabled ones
-- running. The command line and the supervisor talk through that file, so a lost event only delays a change.
local store = require("trunkline.store")
local logs = require("trunkline.log")

local service = {}

service.CONFIG = "/etc/service.cfg"
service.DIR = "/srv/service"
service.STATUS = "/srv/service/status"
service.STARTUP = "/startup/zz_trunkline_service.lua"
service.MARKER = "-- Added by 'service enable'. Deleting this file stops services starting here."
service.MAX_BACKOFF = 60
service.STABLE = 60

--- Daemons which can be enabled by name alone. Others are enabled with their path:
-- service enable <name> /pkg/<package>/<program>.lua
service.KNOWN = { webd = "web server", dnsd = "name server", certd = "authority", eventd = "events" }

--- A token which changes at every reboot and is the same in every tab.
function service.bootId()
  local id = rawget(_G, "__trunkline_boot")
  if not id then
    id = ("%d-%d"):format(os.epoch("utc"), math.random(1, 2147483646))
    rawset(_G, "__trunkline_boot", id)
  end
  return id
end

local function validName(name)
  return type(name) == "string" and #name <= 32 and name:match("^[%w_%-]+$") ~= nil and name ~= "status"
end

function service.load()
  local config, _, message = store.readTable("/" .. fs.combine(service.CONFIG), { services = {} })
  if not config then return nil, "invalid", message end
  if type(config.services) ~= "table" then config.services = {} end
  return config
end

local function save(config)
  return store.writeTable(service.CONFIG, config)
end

function service.names(config)
  local names = {}
  for name in pairs(config.services) do names[#names + 1] = name end
  table.sort(names)
  return names
end

function service.anyEnabled()
  local config = service.load()
  if not config then return false end
  for _, entry in pairs(config.services) do
    if entry.enabled then return true end
  end
  return false
end

local function change(name, edit)
  if not validName(name) then return nil, "invalid", "bad service name" end
  local config, code, message = service.load()
  if not config then return nil, code, message end
  local ok
  ok, code, message = edit(config, config.services[name])
  if not ok then return nil, code, message end
  ok, code, message = save(config)
  if not ok then return nil, code, message end
  os.queueEvent("trunkline_service")
  return true
end

local function missing(name)
  return nil, "not_found", "no service called " .. name .. "; see 'service list'"
end

--- Add or update a service and mark it enabled. command and args default to the name alone.
function service.enable(name, command, args)
  return change(name, function(config, entry)
    entry = entry or { generation = 0 }
    entry.command = command or entry.command or name
    if command then entry.args = args or {} end
    entry.args = entry.args or {}
    entry.enabled, entry.stopped = true, nil
    config.services[name] = entry
    return true
  end)
end

function service.disable(name)
  return change(name, function(_, entry)
    if not entry then return missing(name) end
    entry.enabled, entry.stopped = false, nil
    return true
  end)
end

--- Stop until `start` or the next reboot.
function service.stop(name)
  return change(name, function(_, entry)
    if not entry then return missing(name) end
    entry.stopped = service.bootId()
    return true
  end)
end

function service.start(name)
  return change(name, function(_, entry)
    if not entry then return missing(name) end
    if not entry.enabled then return nil, "invalid", name .. " is disabled; use 'service enable " .. name .. "'" end
    entry.stopped = nil
    return true
  end)
end

function service.restart(name)
  return change(name, function(_, entry)
    if not entry then return missing(name) end
    if not entry.enabled then return nil, "invalid", name .. " is disabled; use 'service enable " .. name .. "'" end
    entry.stopped = nil
    entry.generation = (entry.generation or 0) + 1
    return true
  end)
end

--- What the supervisor last reported: {alive, services = {[name] = {state, restarts, detail}}}.
function service.status()
  local data = store.read(service.STATUS)
  local status = data and textutils.unserialise(data)
  if type(status) ~= "table" or status.boot ~= service.bootId()
      or math.abs(os.epoch("utc") - (status.at or 0)) > 15000 then
    return { alive = false, services = {} }
  end
  status.alive = true
  return status
end

function service.logPath(name)
  return fs.combine(service.DIR, name .. ".log")
end

--- The last `count` log lines of a service.
function service.tail(name, count)
  if not validName(name) then return nil, "invalid", "bad service name" end
  local data = store.read("/" .. service.logPath(name))
  if not data then return {} end
  local lines = {}
  for line in data:gmatch("[^\n]+") do lines[#lines + 1] = line end
  while #lines > (count or 15) do table.remove(lines, 1) end
  return lines
end

---------------------------------------------------------------------------- start after reboot
--- For computers without tabs: a file of its own in /startup/, never touching the user's files.
function service.installStartup()
  local dir = fs.getDir(service.STARTUP)
  if fs.exists(dir) and not fs.isDir(dir) then
    return nil, "exists", "/startup is a file. Rename it to /startup.lua, then enable again."
  end
  return store.writeAtomic(service.STARTUP,
    service.MARKER .. "\nshell.execute(\"/rom/programs/service.lua\", \"run\", \"--boot\")\n")
end

function service.removeStartup()
  local data = store.read(service.STARTUP)
  if data and data:sub(1, #service.MARKER) == service.MARKER then fs.delete(service.STARTUP) end
end

---------------------------------------------------------------------------- supervisor
-- What ui.fail printed, up to its advice: it says why better than the last line of the screen.
local function failure(lines)
  for i = #lines, 1, -1 do
    if lines[i]:sub(1, 7) == "Error: " then
      local text = lines[i]
      for j = i + 1, #lines do
        if lines[j]:sub(1, 6) == "Next: " then break end
        text = text .. " " .. lines[j]
      end
      return text
    end
  end
end

local inputEvents = { key = true, key_up = true, char = true, paste = true, mouse_click = true,
  mouse_up = true, mouse_drag = true, mouse_scroll = true, terminate = true }

local function socketSet()
  local out = {}
  if _G.trunkline then
    for _, socket in ipairs(_G.trunkline.sockets()) do out[socket.id] = true end
  end
  return out
end

-- Resume a task inside its own terminal, noting which sockets it opened.
local function resume(task, ...)
  local before = socketSet()
  local previous = term.redirect(task.term)
  -- A running program may add a line to its service's log; it is written once the program yields.
  local note = _G.trunklineServiceNote
  _G.trunklineServiceNote = task.notes and function(text) task.notes[#task.notes + 1] = tostring(text) end
  local ok, value = coroutine.resume(task.co, ...)
  _G.trunklineServiceNote = note
  task.term = term.current()
  term.redirect(previous)
  local after = socketSet()
  for sid in pairs(after) do
    if not before[sid] then task.sockets[sid] = true end
  end
  for sid in pairs(task.sockets) do
    if not after[sid] then task.sockets[sid] = nil end
  end
  if not ok then
    task.error = tostring(value)
    task.done = true
  elseif coroutine.status(task.co) == "dead" then
    task.done = true
  else
    task.filter = value
  end
end

--- Run enabled services until terminated. options: shell (required), interactive (also run a prompt).
function service.supervise(options)
  local shell = assert(options.shell, "shell required")
  if service.status().alive then
    return nil, "in_use", "services are already running here; see 'service status'"
  end
  local screen = term.current()
  local width, height = screen.getSize()
  local boot = service.bootId()
  local tasks = {} -- name -> record
  local writers = {}

  local function record(name, text, ...)
    writers[name] = writers[name] or logs.open(service.logPath(name), { maxBytes = 8192, keep = 1 })
    if select("#", ...) > 0 then text = text:format(...) end
    writers[name]:info("%s", text)
    if not options.interactive then print(name .. ": " .. text) end
  end

  -- Written when something changed, and every five seconds as a sign of life.
  local written, writtenAt = nil, 0
  local function writeStatus()
    local states = {}
    for name, task in pairs(tasks) do
      states[name] = { state = task.state, restarts = task.restarts, detail = task.detail }
    end
    local parts = {}
    for name, each in pairs(states) do
      parts[#parts + 1] = name .. each.state .. each.restarts .. tostring(each.detail)
    end
    table.sort(parts)
    local summary = table.concat(parts, "|")
    if summary == written and os.clock() - writtenAt < 5 then return end
    written, writtenAt = summary, os.clock()
    store.writeAtomic(service.STATUS, textutils.serialise({ boot = boot, at = os.epoch("utc"), services = states }))
  end

  local function release(task)
    for sid in pairs(task.sockets) do _G.trunkline.close(sid) end
    task.sockets, task.co, task.term, task.filter = {}, nil, nil, nil
  end

  -- What the program left on its screen explains why it stopped.
  local function output(task)
    local out = {}
    if task.window then
      for y = 1, select(2, task.window.getSize()) do
        local line = task.window.getLine(y):gsub("%s+$", "")
        if line ~= "" then out[#out + 1] = line end
      end
    end
    while #out > 8 do table.remove(out, 1) end
    return out
  end

  local function finished(name, task)
    local lines = output(task)
    for _, line in ipairs(lines) do record(name, "  %s", line) end
    local ran = os.clock() - task.started
    release(task)
    task.done = nil
    if ran >= service.STABLE then task.delay = nil end
    task.delay = math.min(service.MAX_BACKOFF, task.delay and task.delay * 2 or 1)
    task.retryAt = os.clock() + task.delay
    task.restarts = task.restarts + 1
    task.state = "waiting"
    local crash = task.error ~= "the program failed" and task.error
    task.detail = crash or failure(lines) or lines[#lines] or task.error or "exited"
    task.error = nil
    record(name, "stopped after %ds, restarting in %ds", ran, task.delay)
  end

  local function step(name, task, ...)
    resume(task, ...)
    for _, text in ipairs(task.notes) do record(name, "  %s", text) end
    task.notes = {}
  end

  local function start(name, task)
    local command, args = task.entry.command, task.entry.args or {}
    task.window = window.create(screen, 1, 1, width, height, false)
    task.term, task.sockets, task.notes = task.window, {}, {}
    task.started, task.retryAt, task.done, task.filter = os.clock(), nil, nil, nil
    task.co = coroutine.create(function()
      if not shell.resolveProgram(command) then error("program not found: " .. command, 0) end
      if not shell.execute(command, table.unpack(args)) then error("the program failed", 0) end
    end)
    task.state, task.detail = "running", nil
    record(name, "starting %s", table.concat({ command, table.unpack(args) }, " "))
    step(name, task)
    if task.done then finished(name, task) end
  end

  local function stop(name, task, why)
    if task.co then
      for _ = 1, 5 do
        if task.done then break end
        resume(task, "terminate")
      end
      release(task)
      record(name, "stopped: %s", why)
    end
    task.done, task.retryAt, task.delay, task.state = nil, nil, nil, "stopped"
  end

  local function reconcile()
    local config, _, message = service.load()
    if not config then
      printError(message)
      return
    end
    for name, task in pairs(tasks) do
      if not config.services[name] or not config.services[name].enabled then
        stop(name, task, "disabled")
        tasks[name] = nil
      end
    end
    for _, name in ipairs(service.names(config)) do
      local entry = config.services[name]
      if entry.enabled then
        local task = tasks[name]
        if not task then
          task = { restarts = 0, sockets = {}, state = "stopped", generation = entry.generation }
          tasks[name] = task
        end
        task.entry = entry
        if entry.stopped == boot then
          if task.state ~= "stopped" then stop(name, task, "stopped by request") end
        elseif task.generation ~= entry.generation then
          task.generation = entry.generation
          stop(name, task, "restart")
          start(name, task)
        elseif task.state == "stopped" then
          start(name, task)
        end
      end
    end
  end

  local prompt
  if options.interactive then
    print("Services run in the background.")
    print("Typing 'exit' stops them.")
    prompt = { sockets = {}, term = screen }
    prompt.co = coroutine.create(function() shell.execute("shell") end)
    resume(prompt)
  end

  -- The computer's domain names and certificates are looked after too, in a task of their own so that a slow
  -- registry delays nobody.
  -- Which certificates are here, told from the files alone.
  local function certificateFiles()
    local read, list = pcall(function() return require("trunkline.secure").list() end)
    local parts = {}
    for _, each in ipairs(read and list or {}) do parts[#parts + 1] = each.host .. ":" .. tostring(each.expires) end
    table.sort(parts)
    return table.concat(parts, "|")
  end
  local renewal = coroutine.create(function()
    local registry = require("trunkline.registry")
    while true do
      local ok, results, again = pcall(registry.autoRenew)
      if ok then
        for _, result in ipairs(results) do
          if result.renewed then record("domains", "renewed %s", result.domain) end
        end
      else
        record("domains", "renewal failed: %s", tostring(results))
      end
      local made, certificates, sooner = pcall(function() return require("trunkline.secure").autoRenew() end)
      if made then
        for _, result in ipairs(certificates) do
          if result.renewed then record("domains", "new certificate for %s", result.host) end
        end
      else
        record("domains", "certificate renewal failed: %s", tostring(certificates))
      end
      -- The next look may be an hour away: a certificate made meanwhile is looked at within a minute.
      local due, known = os.clock() + math.min(ok and again or 60, made and sooner or 60), certificateFiles()
      repeat sleep(math.max(0, math.min(60, due - os.clock()))) until os.clock() >= due or certificateFiles() ~= known
    end
  end)
  local renewalFilter
  local function renew(...)
    if coroutine.status(renewal) == "dead" then return end
    local ok, filter = coroutine.resume(renewal, ...)
    if ok then renewalFilter = filter end
  end
  if _G.trunkline then renew() end

  local timer, due
  local nextCheck = 0
  while true do
    local now = os.clock()
    if now >= nextCheck then
      reconcile()
      nextCheck = os.clock() + 1
    end
    for name, task in pairs(tasks) do
      if task.retryAt and os.clock() >= task.retryAt and task.state == "waiting" then start(name, task) end
    end
    writeStatus()
    if prompt and prompt.done then break end
    if not timer or os.clock() >= due then
      timer, due = os.startTimer(0.5), os.clock() + 0.5
    end
    local event = table.pack(os.pullEventRaw())
    if event[1] == "timer" and event[2] == timer then timer = nil end
    if event[1] == "terminate" and not prompt then break end
    if event[1] == "trunkline_service" then nextCheck = 0 end
    if prompt and (prompt.filter == nil or prompt.filter == event[1] or event[1] == "terminate") then
      resume(prompt, table.unpack(event, 1, event.n))
    end
    if not inputEvents[event[1]] and _G.trunkline and (renewalFilter == nil or renewalFilter == event[1]) then
      renew(table.unpack(event, 1, event.n))
    end
    if not inputEvents[event[1]] then
      for name, task in pairs(tasks) do
        if task.co and not task.done and (task.filter == nil or task.filter == event[1]) then
          step(name, task, table.unpack(event, 1, event.n))
          if task.done then finished(name, task) end
        end
      end
    end
  end

  for name, task in pairs(tasks) do stop(name, task, "supervisor ended") end
  fs.delete(service.STATUS)
  term.redirect(screen)
  return true
end

return service
