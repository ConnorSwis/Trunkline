-- hostd: rent out web space, or put your files on someone's.
-- Its own modules lie beside it; others come from installed packages.
package.path = "/pkg/members/?.lua;" .. package.path
if shell then package.path = "/" .. fs.combine(shell.getRunningProgram(), "../?.lua") .. ";" .. package.path end
local ui = require("trunkline.ui")

local argv, flags = ui.args({ ... })
local command = argv[1] or "run"

local function usage()
  print("Usage: hostd [cmd]")
  print("Run a host:")
  print(" init, run, list")
  print(" suspend <name>")
  print(" resume <name>")
  print(" extend <name> <days>")
  print(" remove <name>")
  print(" members join <d> <code>")
  print("Use a host:")
  print(" ls <host>")
  print(" put <host> <file> [as]")
  print(" get <host> <file>")
  print(" rm <host> <file>")
  print(" domains <host>")
  print(" domain <host> <name>")
  print(" undomain <host> <name>")
end

if flags.help or command == "help" then return usage() end

if command == "members" then
  if ui.requireNetwork() then require("trunkline.accounts").command("web", "hostd", argv) end
  return
end

local hostd = require("hosting.hostd")
local store = require("trunkline.store")

local function failed(code, message) ui.fail(tostring(message), code, code == "invalid" and "Run 'hostd --help'." or nil) end

---------------------------------------------------------------------------- the customer's side
local client = { ls = true, put = true, get = true, rm = true, domains = true, domain = true, undomain = true }
if client[command] then
  if not ui.requireNetwork() then return end
  local provider, file = argv[2], argv[3]
  if not provider or (command ~= "ls" and command ~= "domains" and not file) then return usage() end
  local fields = { action = command }
  if command == "put" then
    local content, code, message = store.read("/" .. shell.resolve(file))
    if not content then return failed(code, message) end
    fields.content, fields.path = content, argv[4] or fs.getName(file)
  elseif command == "domain" or command == "undomain" then
    fields.domain = file:lower()
  elseif file then
    fields.path = file
  end
  if command == "get" and fs.exists(shell.resolve(fs.getName(file))) then
    return failed("exists", fs.getName(file) .. " is already here. Move it first.")
  end
  fields.name = ui.ask("Account", "")
  write("Password: ")
  fields.password = read("*")
  local reply, code, message = hostd.call(provider:lower(), fields)
  if not reply then return failed(code, message) end
  if command == "get" then
    assert(store.writeAtomic("/" .. shell.resolve(fs.getName(file)), reply))
    print("Saved " .. fs.getName(file))
  elseif command == "ls" or command == "domains" then
    write(reply)
  elseif command == "domain" then
    print("Added. The owner of " .. fields.domain .. " now runs:")
    print(" cert sign " .. fields.domain .. " " .. provider:lower())
  else
    print("Done.")
  end
  return
end

---------------------------------------------------------------------------- the host
local config, code, message = hostd.config()
if not config then return failed(code, message) end

if command == "init" then
  if not ui.requireNetwork() then return end
  local registry = require("trunkline.registry")
  local secure = require("trunkline.secure")
  print("Rent out web space as")
  print("name.<your domain>.")
  local domain = ui.ask("Your domain", config.domain):lower()
  if not registry.loadKey(domain) then
    -- Only a registered name (name.tld) can be registered: web.acme.craft is part of acme.craft.
    local registered = secure.domainOf(domain) or domain
    if registered ~= domain then
      return failed("not_found", domain .. " is part of " .. registered .. ". Give " .. registered
        .. " here ('domain register " .. registered .. "' if it is not yours yet).")
    end
    return failed("not_found", "this computer does not own " .. domain .. ". Run 'domain register " .. domain .. "'.")
  end
  config.domain = domain
  config.open = ui.confirm("Let anyone sign up", config.open)
  assert(store.writeTable(hostd.CONFIG, config))
  local address = require("trunkline.net").localAddress()
  if address and ui.confirm("Point *." .. domain .. " here", true) then
    shell.run("domain", "add", domain, "*", "A", address)
    shell.run("domain", "add", domain, "@", "A", address)
  end
  local cert, problem, why = secure.newCert("*." .. domain)
  if not cert then return failed(problem, why) end
  print("Padlock made.")
  print("Next: hostd, then visit")
  print(" https://www." .. domain)
  print("Keep it on: service enable hostd")
  print(" " .. "/" .. shell.getRunningProgram())
  return
end

if not config.domain then return failed("not_found", "not set up yet. Run 'hostd init'.") end

if command == "list" then
  local host = hostd.open(config)
  local names = host:customers()
  if #names == 0 then print("No customers yet.") end
  for _, name in ipairs(names) do
    local info = assert(host:info(name))
    local _, used = host:files(name)
    print(name .. " " .. (info.suspended and "suspended" or host:live(info) and "open" or "unpaid") .. " " .. used .. "b")
  end
  return
end

if command == "suspend" or command == "resume" or command == "remove" or command == "extend" then
  local host = hostd.open(config)
  local name = (argv[2] or ""):lower()
  local info = host:info(name)
  if not info then return failed("not_found", "no customer " .. name) end
  if command == "remove" then
    if not ui.confirm("Delete " .. name .. " and all files", false) then return end
    host:remove(name)
  elseif command == "extend" then
    local days = tonumber(argv[3])
    if not days then return usage() end
    host:extend(name, days)
  else
    info.suspended = command == "suspend" or nil
    host:saveInfo(name, info)
  end
  print("Done.")
  return
end

if command ~= "run" then return usage() end
if not ui.requireNetwork() then return end

local http = require("trunkline.http")
local net = require("trunkline.net")
local secure = require("trunkline.secure")
local host = hostd.open(config)
fs.makeDir("/srv/hostd/www")
local function handle(request, response) return host:handle(request, response) end
-- Every path of every host goes to the one handler; nothing is served from a folder.
local handlers = setmetatable({}, { __index = function() return handle end })
local wildcard = "*." .. config.domain
if not secure.loadCert(wildcard) then return failed("not_found", "no padlock. Run 'hostd init'.") end
local made, server = pcall(http.server, {
  port = config.port or 80, maxBody = 32768,
  default = { root = "/srv/hostd/www", handlers = handlers, secure = true, redirect = true, host = wildcard },
})
if not made then return failed("invalid", server) end
local scheduler = net.scheduler(function(err) printError(tostring(err)) end)
local listening
listening, code, message = server:start(scheduler)
if not listening then return failed(code, "cannot listen: " .. tostring(message)) end
secure.autoRenew()
scheduler:spawn(function()
  while true do
    sleep(3600)
    pcall(secure.autoRenew)
  end
end)
-- Visit counters, and customers' domains which lapsed or changed hands.
scheduler:spawn(function()
  while true do
    sleep(60)
    local ran, problem = pcall(host.maintain, host)
    if not ran then printError(tostring(problem)) end
  end
end)
print("Hosting " .. wildcard)
print("Control: https://www." .. config.domain)
print("Hold Ctrl+T to stop.")
local ok, err = pcall(scheduler.run, scheduler)
listening.close()
host:flush(true)
if not ok and err ~= "Terminated" then ui.fail(tostring(err)) end
