-- webd: web server for static files and Lua applications.
local ui = require("trunkline.ui")
local store = require("trunkline.store")

local argv, flags = ui.args({ ... }, { config = true, p = true })
local configPath = flags.config or "/etc/webd.cfg"

if flags.help then
  print("Usage:")
  print(" webd          run")
  print(" webd <dir>    serve dir")
  print(" webd init     sample site")
  print(" webd members join <d> <code>")
  print(" -p <port>")
  print(" --config <file>")
  print("Padlock: cert <name>,")
  print(" then secure = true")
  print("Apps: <site>/app/*.lua")
  print("Sites: run 'site'")
  print("Errors:")
  print(" <site>/errors/404.html")
  return
end

local config, _, problem = store.readTable(configPath, {})
if not config then
  ui.fail(problem, "invalid", "Fix or delete " .. configPath)
  return
end
config.port = tonumber(flags.p) or config.port or 80
config.log = config.log or "/srv/webd/access.log"
config.default = config.default or (not (config.sites and next(config.sites)) and { root = "/www" }) or nil

if argv[1] == "init" then
  local missing = false
  local function create(path, text)
    if fs.exists(path) then
      print("kept  " .. path)
    elseif store.writeAtomic(path, text) then
      print("wrote " .. path)
    else
      missing = true
      ui.fail("cannot write " .. path, "limit")
    end
  end
  create("/www/index.html", [[<html><head><title>Home</title></head><body>
<h1>It works</h1>
<p>Edit /www/index.html.</p>
<p><a href="/hello">A dynamic page</a></p>
</body></html>
]])
  create("/www/app/hello.lua", [[return function(request, response)
  local http = require("trunkline.http")
  local name = request.form.name or request.query.name or "stranger"
  response:write("<title>Hello</title><h1>Hello ", http.escapeHtml(name), "</h1>")
  response:write('<form method="post"><input name="name"> <input type="submit" value="Greet"></form>')
  response:write('<p><a href="/">Home</a></p>')
end
]])
  if not fs.exists(configPath) then
    create(configPath, textutils.serialise({ port = 80, default = { root = "/www" }, log = config.log }))
  end
  if not missing then print("Next: run 'webd'") end
  return
end

if not ui.requireNetwork() then return end
if argv[1] == "members" then
  require("trunkline.accounts").command("web", "webd", argv)
  return
end
local http = require("trunkline.http")
local net = require("trunkline.net")

if argv[1] then
  local root = "/" .. shell.resolve(argv[1])
  if not fs.isDir(root) then
    ui.fail(root .. " is not a directory", "not_found", "Run 'webd init' to make a sample site.")
    return
  end
  config.sites, config.default = {}, { root = root }
end

local log = require("trunkline.log").open(config.log)
local secure = require("trunkline.secure")
secure.autoRenew()
-- Said on the screen, and in the log of 'service' when it runs this program.
local function tell(text)
  ui.print(text, colours.orange)
  if _G.trunklineServiceNote then _G.trunklineServiceNote(text) end
end

-- Errors of the sites, their first line only: the same one once a minute, and five a minute at most.
local told, since, count = {}, nil, 0
local function report(line)
  local text = line:match("^[^\r\n]*")
  local now = os.clock()
  if not since or now - since >= 60 then told, since, count = {}, now, 0 end
  local what = text:match("^error in .-: (.*)$") or text
  if told[what] or count > 5 then return end
  count = count + 1
  if count > 5 then
    tell("More errors: see the log.")
    return
  end
  told[what] = true
  tell(text)
end

local made, server = pcall(http.server, {
  port = config.port, sites = config.sites, default = config.default, rate = config.rate,
  maxClients = config.maxClients, maxBody = config.maxBody, securePort = config.securePort,
  logger = function(line) log:write(line) end, report = report,
})
if not made then
  ui.fail(tostring(server), "invalid", "Fix " .. configPath)
  return
end
if server.certName then
  local usable = 0
  for _, name in ipairs(server.certNames) do
    local cert = secure.loadCert(name)
    if not cert then
      ui.print("No certificate for " .. name .. ": run 'cert " .. name .. "'.", colours.orange)
    else
      usable = usable + 1
      if cert.expires <= os.epoch("utc") then
        ui.print("The certificate ran out. Run 'cert " .. cert.host .. "'.", colours.orange)
      end
    end
  end
  if usable == 0 then
    ui.fail("no certificate for " .. server.certName, "not_found", "Run 'cert " .. server.certName .. "'.")
    return
  end
end

local scheduler = net.scheduler(function(err) log:error(tostring(err)) end)
local handle, code, message = server:start(scheduler)
if not handle then
  ui.fail("cannot listen on port " .. config.port .. (server.certName and (" or " .. server.securePort) or "")
    .. ": " .. tostring(message), code)
  return
end
if server.certName then
  -- Without 'service' nothing else would renew it.
  scheduler:spawn(function()
    while true do
      sleep(3600)
      pcall(secure.autoRenew)
    end
  end)
end
-- Events a site queued for the owner's other computers are sent from here, and what was journaled when pages
-- were published or secured. Nothing is opened while nobody subscribed.
local courier = require("trunkline.events").courier()
scheduler:spawn(function()
  while true do
    sleep(2)
    local hooks = require("trunkline.hooks")
    if fs.exists(hooks.CONFIG) then pcall(hooks.deliver) end
    pcall(courier)
  end
end)
local address = net.localAddress()
print("webd on " .. (address or "?") .. ":" .. config.port)
if not address then print("Warning: no address yet. Run 'ip'.") end
if server.certName then print("https: " .. table.concat(server.certNames, " ")) end
for host, site in pairs(server.sites) do print(" " .. host .. " -> /" .. site.root) end
if server.default then print(" * -> /" .. server.default.root) end
local roots = {}
for _, site in pairs(server.sites) do roots[site.root] = true end
if server.default then roots[server.default.root] = true end
for root in pairs(roots) do
  local index, program = fs.combine(root, "index.html"), fs.combine(root, "app/_site.lua")
  if fs.exists(index) and fs.exists(program) then tell("/" .. index .. " hides /" .. program .. " at /") end
end
print("Log: " .. config.log)
print("Hold Ctrl+T to stop.")
local ok, err = pcall(scheduler.run, scheduler)
handle.close()
if not ok and err ~= "Terminated" then ui.fail(tostring(err), nil, "Check " .. config.log) end
