-- certd: run an authority, which vouches for other people's sites (docs/TRUST.md).
local ui = require("trunkline.ui")
local argv, flags = ui.args({ ... })

local function usage()
  print("Usage:")
  print(" certd init <name>")
  print(" certd          run")
  print(" certd list")
  print(" certd approve <id>")
  print(" certd refuse <id>")
  print(" certd revoke <id>")
  print("You vouch for the names")
  print("you approve. Check them.")
end

local command = argv[1]
if flags.help or command == "help" then return usage() end
if not ui.requireNetwork() then return end

local store = require("trunkline.store")
local secure = require("trunkline.secure")
local authority = require("trunkline.authority")

local CONFIG, ROOT = "/etc/certd.cfg", "/srv/certd/www"

local function failed(code, message, hint)
  if code == "limit" then hint = ui.hint("full") end
  ui.fail(tostring(message), code, hint or "Run 'certd --help'.")
end

if command == "init" then
  local registry = require("trunkline.registry")
  local net = require("trunkline.net")
  local host = argv[2] and argv[2]:lower()
  local domain = host and secure.domainOf(host)
  if not domain or host:sub(1, 1) == "*" then return usage() end
  local address = net.localAddress()
  if not address then return failed("no_address", "no address yet", "Run netsetup first.") end
  local info, code, message
  if not registry.loadKey(domain) then
    info, code, message = registry.register(domain)
    if not info then return failed(code, message, code == "exists" and "Pick a free name." or nil) end
    print("Registered " .. domain)
  end
  info, code, message = registry.info(domain)
  if not info then return failed(code, message) end
  local records, pointed = {}, false
  for _, rr in ipairs(info.records or {}) do
    records[#records + 1] = rr
    pointed = pointed or (rr.n == host and (rr.t == "A" or rr.t == "CNAME"))
  end
  if not pointed then
    records[#records + 1] = { n = host, t = "A", ttl = 60, a = address }
    local ok
    ok, code, message = registry.setRecords(domain, records)
    if not ok then return failed(code, message) end
    print(host .. " -> " .. address)
  end
  local cert
  cert, code, message = secure.newCert(host)
  if not cert then return failed(code, message) end
  if not fs.exists(ROOT .. "/index.html") then
    store.writeAtomic(ROOT .. "/index.html", "<title>" .. host .. "</title><h1>" .. host .. "</h1>"
      .. "<p>An authority. To ask to be vouched for, run:</p><pre>cert request " .. host .. " \"Your name\"</pre>")
  end
  local ok
  ok, code, message = store.writeTable(CONFIG, { host = host })
  if not ok then return failed(code, message) end
  print("Ready. Start it with:")
  print(" service enable certd")
  return
end

local config = store.readTable(CONFIG, {})
if not config or type(config.host) ~= "string" then
  return failed("not_found", "not set up", "Run 'certd init <name>'.")
end
local ca = authority.new(config.host)

if command == "list" then
  local list = ca:list()
  if #list == 0 then print("No requests.") end
  local words = { open = "no proof yet", proved = "WAITING FOR YOU", approved = "approved",
    refused = "refused", revoked = "withdrawn" }
  for _, request in ipairs(list) do
    print(request.id .. " " .. (words[request.state] or request.state))
    print("  " .. request.name)
    print("  " .. request.domain)
  end
  return
end

if command == "approve" or command == "refuse" or command == "revoke" then
  local id = argv[2]
  if not id then return usage() end
  local ok, code, message = ca[command](ca, id)
  if not ok then return failed(code, message, "See 'certd list'.") end
  if command == "approve" then
    print("Vouched for " .. ok.domain .. " as")
    print(" " .. ok.name)
    print("for " .. authority.DAYS .. " days.")
  elseif command == "refuse" then
    print("Refused " .. id .. ".")
  else
    print("Withdrawn. Visitors see it")
    print("within 10 minutes.")
  end
  return
end

if command and command ~= "run" then return usage() end

local http = require("trunkline.http")
local net = require("trunkline.net")
secure.autoRenew()
local server = http.server({
  default = { root = ROOT, secure = true, redirect = true, host = config.host, handlers = ca:handlers() },
})
local log = require("trunkline.log").open("/srv/certd/access.log")
server.logger = function(line) log:write(line) end
local scheduler = net.scheduler(function(err) log:error(tostring(err)) end)
local handle, code, message = server:start(scheduler)
if not handle then return failed(code, message, "Is webd running here too?") end
scheduler:spawn(function()
  while true do
    sleep(3600)
    pcall(secure.autoRenew)
  end
end)
print("Authority " .. config.host)
print("Requests: certd list")
print("Hold Ctrl+T to stop.")
local ok, err = pcall(scheduler.run, scheduler)
handle.close()
if not ok and err ~= "Terminated" then failed(nil, err) end
