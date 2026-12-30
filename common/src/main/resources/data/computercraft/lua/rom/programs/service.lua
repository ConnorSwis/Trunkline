-- service: keep daemons running, also after a reboot.
local ui = require("trunkline.ui")
local service = require("trunkline.service")

local argv, flags = ui.args({ ... })
local command, name = argv[1] or "status", argv[2]

local function usage()
  print("Usage: service <cmd>")
  print(" status          (list)")
  print(" enable <name> [cmd..]")
  print(" disable <name>")
  print(" start stop <name>")
  print(" restart <name>")
  print(" logs <name> [lines]")
  print(" run   start services")
  print("Names: webd dnsd")
  print(" eventd certd, or")
  print(" your own")
  print(" program with a command.")
end

if flags.help or command == "help" then return usage() end

local function failed(code, message)
  ui.fail(tostring(message), code, code == "invalid" and "Run 'service --help'." or nil)
end

local function launch()
  if service.status().alive then return end
  if multishell and shell.openTab then
    local tab = shell.openTab("/rom/programs/service.lua", "run")
    if tab then
      multishell.setTitle(tab, "services")
      print("Started in a new tab.")
    else
      print("Next: run 'service run'")
    end
  else
    print("Next: reboot, or run 'service run'")
  end
end

if command == "status" or command == "list" then
  local config, code, message = service.load()
  if not config then return failed(code, message) end
  local status = service.status()
  local names = service.names(config)
  if #names == 0 then
    print("No services.")
    print("Next: service enable webd")
    return
  end
  if not status.alive then print("Supervisor not running.") end
  for _, each in ipairs(names) do
    local entry, live = config.services[each], status.services[each]
    local state = not entry.enabled and "disabled" or (live and live.state) or "not running"
    ui.print(each .. ": " .. state, state == "running" and colours.lime or colours.orange)
    if live and live.restarts > 0 then print("  restarts " .. live.restarts) end
    if live and live.detail then print("  " .. ui.clip(live.detail, 48)) end
  end
  if not status.alive then print("Next: service run") end
  return
end

if command == "run" then
  if flags.boot and (service.status().alive or not service.anyEnabled()) then return end
  -- A tab of its own only needs the supervisor; a single screen also needs a prompt.
  local tabbed = multishell ~= nil
  local ok, code, message = service.supervise({ shell = shell, interactive = not tabbed and not flags["no-shell"] })
  if not ok then return failed(code, message) end
  return
end

if not name then
  ui.fail("missing service name", "invalid", "Run 'service --help'.")
  return
end

if command == "enable" then
  local program, args = argv[3], nil
  if program then
    args = {}
    -- Flags belong to the service, so take the words as typed.
    local words = { ... }
    for i = 4, #words do args[#args + 1] = words[i] end
  end
  local config = service.load()
  local existing = config and config.services[name]
  local check = program or (existing and existing.command) or name
  if not shell.resolveProgram(check) then
    return failed("not_found", "no program named " .. check)
  end
  local ok, code, message = service.enable(name, program, args)
  if not ok then return failed(code, message) end
  print("Enabled " .. name .. ".")
  if not multishell then
    ok, code, message = service.installStartup()
    if not ok then return failed(code, message) end
  end
  launch()
elseif command == "disable" or command == "start" or command == "stop" or command == "restart" then
  local ok, code, message = service[command](name)
  if not ok then return failed(code, message) end
  print("OK")
  if command == "disable" and not service.anyEnabled() then service.removeStartup() end
  if command == "start" or command == "restart" then launch() end
elseif command == "logs" or command == "log" then
  local lines, code, message = service.tail(name, tonumber(argv[3]))
  if not lines then return failed(code, message) end
  if #lines == 0 then print("No log for " .. name .. " yet.") end
  for _, line in ipairs(lines) do print((line:gsub("^%d+ INFO ", ""))) end
else
  usage()
end
