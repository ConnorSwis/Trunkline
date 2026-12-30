-- Trunkline: sets up one computer of the demonstration (/trunkline demo build). The operator's server tells
-- the computer its role through trunkline.provision(); everything done here writes ordinary files which you
-- can read and change afterwards. Running it again is safe.
local store = require("trunkline.store")

local demo = {}

demo.STATUS = "/.trunkline/demo.status"

local function status(text)
  store.writeAtomic(demo.STATUS, text .. "\n")
end

local function step(text)
  print(text)
  status("setting up: " .. text)
end

-- Poll until check() returns a true value. Other computers may still be starting.
local function waitFor(what, seconds, check)
  step("Waiting for " .. what)
  local deadline = os.clock() + seconds
  while true do
    local value, code, message = check()
    if value then return value end
    if os.clock() >= deadline then
      error("no " .. what .. " after " .. seconds .. "s: " .. tostring(message or code), 0)
    end
    sleep(1)
  end
end

local function ok(value, code, message)
  if not value then error(tostring(message or code), 0) end
  return value
end

local function writeOnce(path, text)
  if not fs.exists(path) then ok(store.writeAtomic(path, text)) end
end

local function readme(lines)
  ok(store.writeAtomic("/README.txt", table.concat(lines, "\n") .. "\n"))
  writeOnce("/startup.lua", [[
-- Written by the demonstration; delete or change it freely.
local file = fs.open("/README.txt", "r")
if file then
  textutils.pagedPrint(file.readAll())
  file.close()
end
]])
end

local function network(config)
  waitFor("a network interface", 60, function()
    local info = trunkline.interfaces().eth0
    return info and info.up ~= nil
  end)
  if config.address then
    ok(trunkline.configure("eth0", { mode = "static", address = config.address, gateway = config.gateway,
      dns = { config.dns } }))
  end
  return waitFor("an address", 90, function()
    local info = trunkline.interfaces().eth0
    return info.up and info.address
  end)
end

local function enable(shell, name, command)
  local service = require("trunkline.service")
  ok(service.enable(name, command))
  if not multishell then ok(service.installStartup()) end
end

-- Registers the name (or accepts that this computer already holds it) and publishes its addresses.
local function claim(domain, records)
  local registry = require("trunkline.registry")
  local record = require("trunkline.dnsserver").record
  waitFor("the registry to give us " .. domain, 120, function()
    local info = registry.info(domain)
    local key = registry.loadKey(domain)
    if info then
      return key and trunkline.crypto.toHex(key.public) == info.pub, "exists", domain .. " belongs to someone else"
    end
    return registry.register(domain)
  end)
  local out = {}
  for i, each in ipairs(records) do out[i] = ok(record(each, domain)) end
  waitFor("the records of " .. domain, 120, function() return registry.setRecords(domain, out) end)
end

---------------------------------------------------------------------------- roles
local roles = {}

function roles.dns(config, shell, address)
  local domain = config.domain
  local north = domain == config.north
  local hosts = north and config.northHosts or config.southHosts
  local records = {
    { name = "@", type = "A", value = hosts.web or hosts.app },
    { name = "www", type = "A", value = hosts.web or hosts.app },
    { name = "ns", type = "A", value = address },
  }
  claim(domain, records)
  if not fs.exists("/etc/dnsd.cfg") then
    ok(store.writeTable("/etc/dnsd.cfg", { port = 53, recursive = true, roots = { "10.255.0.53" },
      zones = { [domain] = records }, log = "/srv/dnsd/dnsd.log" }))
  end
  enable(shell, "dnsd")
  readme({
    "Name server for " .. domain .. ".",
    "It also looks up every other",
    "name for this network.",
    "",
    "dnsd list     the records",
    "edit /etc/dnsd.cfg",
    "domain info " .. domain,
    "service status",
    "service logs dnsd",
  })
end

function roles.web(config, shell)
  writeOnce("/www/index.html", "<html><head><title>" .. config.domain .. "</title></head><body>\n<h1>Welcome to "
    .. config.domain .. "</h1>\n<p>A plain page: edit /www/index.html.</p>\n<p><a href=\"http://" .. config.south
    .. "/\">Visit " .. config.south .. "</a></p>\n</body></html>\n")
  writeOnce("/etc/webd.cfg", textutils.serialise({ port = 80, default = { root = "/www" },
    log = "/srv/webd/access.log" }))
  enable(shell, "webd")
  readme({
    "Web server of " .. config.domain .. ".",
    "",
    "edit /www/index.html",
    "service status",
    "service logs webd",
    "browser " .. config.domain,
  })
end

function roles.app(config, shell)
  writeOnce("/www/index.html", "<html><head><title>" .. config.domain .. "</title></head><body>\n<h1>Welcome to "
    .. config.domain .. "</h1>\n<p><a href=\"/guestbook\">Sign the guestbook</a></p>\n<p><a href=\"http://"
    .. config.north .. "/\">Visit " .. config.north .. "</a></p>\n</body></html>\n")
  writeOnce("/www/app/guestbook.lua", [==[
-- A dynamic page with a form. Edit it, then: service restart webd
local http = require("trunkline.http")
local store = require("trunkline.store")
local FILE = "/srv/guestbook.txt"

return function(request, response)
  local entries = store.readTable(FILE, {}) or {}
  if request.method == "POST" then
    local name = (request.form.name or ""):sub(1, 30)
    local message = (request.form.message or ""):sub(1, 120)
    if name ~= "" and message ~= "" then
      entries[#entries + 1] = { name = name, message = message }
      while #entries > 20 do table.remove(entries, 1) end
      store.writeTable(FILE, entries)
    end
    return response:redirect("/guestbook")
  end
  response:write("<title>Guestbook</title><h1>Guestbook</h1>")
  if #entries == 0 then response:write("<p>Nobody has signed yet.</p>") end
  for _, entry in ipairs(entries) do
    response:write("<p>", http.escapeHtml(entry.name), ": ", http.escapeHtml(entry.message), "</p>")
  end
  response:write('<form method="post">Name <input name="name"><br>Message <input name="message"><br>')
  response:write('<input type="submit" value="Sign"></form><p><a href="/">Home</a></p>')
end
]==])
  writeOnce("/etc/webd.cfg", textutils.serialise({ port = 80, default = { root = "/www" },
    log = "/srv/webd/access.log" }))
  enable(shell, "webd")
  readme({
    "Dynamic web server of " .. config.domain .. ".",
    "",
    "edit /www/app/guestbook.lua",
    "service restart webd",
    "browser " .. config.domain .. "/guestbook",
  })
end

function roles.client(config, shell)
  local user = config.domain == config.north and "alice" or "bob"
  local data = require("trunkline.browserdata")
  data.addBookmark("http://" .. config.north .. "/", config.north)
  data.addBookmark("http://" .. config.south .. "/guestbook", "Guestbook")
  readme({
    "This is " .. user .. "'s computer.",
    "",
    "browser " .. config.north,
    "browser " .. config.south,
    "trunkline    all programs",
  })
end

function roles.diag(config)
  readme({
    "Diagnostics station, wired to",
    "the south router.",
    "",
    "diagnose " .. config.north,
    "ping " .. config.north,
    "traceroute " .. config.north,
    "nslookup " .. config.south,
    "The router password is on",
    "the sign beside it.",
  })
end

--- Set this computer up, if the server has given it a demonstration role and it is not done yet.
function demo.run(shell)
  local provision = _G.trunkline.provision()
  local role = provision and type(provision.role) == "string" and provision.role:match("^demo%.(%a+)$")
  if not role or not roles[role] then return end
  if (store.read(demo.STATUS) or ""):match("^ready") then return end
  local config = provision.config
  print("Demonstration: setting up " .. tostring(config.name))
  local done, problem = pcall(function()
    local address = network(config)
    roles[role](config, shell, address)
  end)
  if done then
    status("ready")
    print("Ready. See /README.txt")
  else
    status("failed: " .. tostring(problem))
    printError("Setup failed: " .. tostring(problem))
    printError("Next: check the network, then reboot.")
  end
end

return demo
