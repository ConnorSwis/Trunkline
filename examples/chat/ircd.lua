-- ircd: chat server. Settings in /etc/ircd.cfg, accounts and registered channels in /srv/ircd.
-- Its modules lie in the folder beside this program.
if shell then package.path = "/" .. fs.combine(shell.getRunningProgram(), "../?.lua") .. ";" .. package.path end
local ui = require("trunkline.ui")
local store = require("trunkline.store")

local argv, flags = ui.args({ ... }, { config = true, p = true })
local configPath = flags.config or "/etc/ircd.cfg"

if flags.help then
  print("Usage:")
  print(" ircd             run")
  print(" ircd init [name] settings")
  print(" ircd oper <user> add")
  print("   an operator")
  print(" ircd password    set or")
  print("   clear server pass")
  print(" ircd members join <d> <code>")
  print(" ircd accounts    list")
  print(" ircd drop <acct> delete")
  print(" -p <port>")
  print(" --config <file>")
  print("Ctrl+T stops it.")
  return
end

local config, _, problem = store.readTable(configPath, {})
if not config then
  ui.fail(tostring(problem), "invalid", "Fix or delete " .. configPath)
  return
end

local function saveConfig()
  local ok, code, message = store.writeTable(configPath, config)
  if not ok then ui.fail("cannot write " .. configPath .. ": " .. tostring(message), code) end
  return ok
end

local function defaultName()
  local label = (os.getComputerLabel() or ""):lower():gsub("[^a-z0-9%-]", "")
  return "irc." .. (label ~= "" and label or "local")
end

local function askPassword(prompt)
  write(prompt)
  local first = read("*")
  if first == "" then return "" end
  write("Again: ")
  if read("*") ~= first then
    ui.fail("the passwords differ", "invalid", "Run the command again.")
    return nil
  end
  return first
end

-- Server-side secrets are hashed on every attempt, so they use fewer rounds than client logins.
local function hashed(password)
  if not ui.requireNetwork() then return nil end
  local record, code, message = require("trunkline.auth").register(password, 1000)
  if not record then ui.fail(tostring(message), code) end
  return record
end

local command = argv[1]
if command == "init" then
  config.name = argv[2] or config.name or defaultName()
  config.port = tonumber(flags.p) or config.port or 6667
  config.motd = config.motd or ("Welcome. Edit motd in " .. configPath)
  if saveConfig() then
    print("Wrote " .. configPath)
    print("Server name: " .. config.name)
    print("Next: run 'ircd'")
  end
  return
elseif command == "oper" then
  local name = argv[2]
  if not name then return ui.fail("no operator name", "invalid", "ircd oper <name>") end
  local password = askPassword("Operator password: ")
  if not password then return end
  config.opers = config.opers or {}
  if password == "" then
    config.opers[name] = nil
    if saveConfig() then print("Removed operator " .. name) end
    return
  end
  config.opers[name] = hashed(password)
  if config.opers[name] and saveConfig() then
    print("Saved. In irc: /oper " .. name)
    print("Restart ircd to apply.")
  end
  return
elseif command == "password" then
  local password = askPassword("Server password (empty: none): ")
  if not password then return end
  if password == "" then
    config.password = nil
  else
    config.password = hashed(password)
    if not config.password then return end
  end
  if saveConfig() then print("Saved. Restart ircd to apply.") end
  return
end

if command == "members" then
  if ui.requireNetwork() then require("trunkline.accounts").command("chat", "ircd", argv) end
  return
end

config.name = config.name or defaultName()
config.port = tonumber(flags.p) or config.port or 6667
config.data = config.data or "/srv/ircd"

local ircserver = require("chatd.server")

local function open()
  local server, code, message = ircserver.new(config)
  if not server then
    ui.fail("cannot load " .. config.data .. ": " .. tostring(message), code,
      "Repair or move that directory. Nothing was changed.")
  end
  return server
end

if command == "accounts" or command == "drop" then
  if not ui.requireNetwork() then return end
  local server = open()
  if not server then return end
  if command == "accounts" then
    local names = {}
    for _, account in pairs(server.accounts) do names[#names + 1] = account.name end
    table.sort(names)
    textutils.pagedPrint(#names > 0 and table.concat(names, "\n") or "No accounts.")
    return
  end
  local key = (argv[2] or ""):lower()
  if not server.accounts[key] then return ui.fail("no such account", "not_found", "Run 'ircd accounts'.") end
  server.accounts[key] = nil
  for name, record in pairs(server.registered) do
    if record.founder == key then server.registered[name] = nil
    else record.access[key] = nil end
  end
  local ok, message = server:_save("accounts") ---@diagnostic disable-line: invisible
  if ok then ok, message = server:_save("channels") end ---@diagnostic disable-line: invisible
  if not ok then return ui.fail(tostring(message), "limit") end
  print("Dropped " .. argv[2] .. " and its channels.")
  print("Restart ircd if it is running.")
  return
elseif command then
  return ui.fail("unknown command " .. command, "invalid", "ircd --help")
end

if not ui.requireNetwork() then return end
config.log = require("trunkline.log").open(fs.combine(config.data, "log/ircd.log"))
local client = require("trunkline.accounts").client("chat")
local work
if client then config.members, work = ircserver.members(client) end
local server = open()
if not server then return end

local net = require("trunkline.net")
local function started()
  local address = net.localAddress()
  print("ircd " .. config.name)
  print("Listening on " .. (address or "?") .. ":" .. config.port)
  if not address then print("Warning: no address yet. Run 'ip'.") end
  print("Log: " .. config.data .. "/log/ircd.log")
  print("Hold Ctrl+T to stop.")
end
local ok, code, message
if work then
  parallel.waitForAny(function() ok, code, message = server:run(started) end, function() work(server) end)
else
  ok, code, message = server:run(started)
end
if not ok then
  return ui.fail("cannot listen on port " .. config.port .. ": " .. tostring(message), code)
end
print("ircd stopped.")
