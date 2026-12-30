-- The settings files of /etc as the programs of the mod read and write them. What is read is noted key by key
-- through stand-ins of the tables; what is written is handed to the test as it stands on the disk.
local store = require("trunkline.store")
local ui = require("trunkline.ui")

local function list(set)
  local out = {}
  for key in pairs(set) do out[#out + 1] = tostring(key) end
  table.sort(out)
  return table.concat(out, " ")
end

local seen = {}
-- A table which notes under `name` every key somebody asks it for.
local function watched(name, data)
  seen[name] = seen[name] or {}
  return setmetatable({}, { __index = function(_, key)
    seen[name][key] = true
    return data[key]
  end })
end

local overrides = {}
local readTable = store.readTable
store.readTable = function(path, default)
  if overrides[path] then return overrides[path] end
  return readTable(path, default)
end
ui.requireNetwork = function() return true end
ui.fail = function(message) harness.put("lastFailure", tostring(message)) end

local answers = {}
local env = setmetatable({ require = require, shell = shell, package = package,
  read = function() return table.remove(answers, 1) or "" end }, { __index = _ENV })
local function program(name, ...)
  local chunk = assert(loadfile("/rom/programs/" .. name .. ".lua", "t", env))
  return pcall(chunk, ...)
end

local function put(key, value) harness.put(key, textutils.serialiseJSON(value)) end
local function file(path) return assert(textutils.unserialise(assert(store.read(path), "no " .. path))) end
local STOP = "stop here"

-- webd.cfg
do
  local http, limit = require("trunkline.http"), require("trunkline.limit")
  require("trunkline.secure").autoRenew = function() end
  local server, newLimit = http.server, limit.new
  local made, options, rates
  limit.new = function(requests, per)
    rates = { requests, per }
    return newLimit(requests, per)
  end
  http.server = function(given)
    options = given
    made = server(given)
    error(STOP, 0)
  end

  program("webd")
  put("default.webd", { port = options.port, securePort = made.securePort, log = made.port and "/srv/webd/access.log",
    root = made.default.root, secure = made.default.secure, redirect = made.default.redirect, rate = rates })

  overrides["/etc/webd.cfg"] = watched("webd", {
    default = watched("site", { root = "/www", secure = true, host = "a.mc" }),
    sites = { ["a.mc"] = watched("site", { root = "/a" }) },
    rate = watched("webd.rate", { requests = 5, per = 2 }),
  })
  program("webd")
  overrides["/etc/webd.cfg"] = nil
  http.server, limit.new = server, newLimit
end

-- dnsd.cfg
do
  local dnsserver, limit = require("trunkline.dnsserver"), require("trunkline.limit")
  local net = require("trunkline.net")
  local newLimit, start, udp, log = limit.new, dnsserver.start, net.udp, require("trunkline.log")
  local rates, started
  limit.new = function(queries, per)
    rates = { queries, per }
    error(STOP, 0)
  end
  net.udp = function() return {} end
  dnsserver.start = function(active, options)
    started = { port = options.port, resolver = active.resolver ~= nil }
    return start(active, options)
  end
  local resolver, roots = dnsserver.resolver, nil
  dnsserver.resolver = function(options)
    roots = options.roots
    return resolver(options)
  end
  local open, logged = log.open, nil
  log.open = function(path)
    logged = path
    return open(path)
  end

  program("dnsd")
  put("default.dnsd", { port = started.port, recursive = started.resolver, roots = roots, log = logged, rate = rates })

  overrides["/etc/dnsd.cfg"] = watched("dnsd", { rate = watched("dnsd.rate", { queries = 7, per = 3 }) })
  program("dnsd")
  overrides["/etc/dnsd.cfg"] = nil
  limit.new, dnsserver.start, dnsserver.resolver, net.udp, log.open = newLimit, start, resolver, udp, open
end

-- ircd.cfg: the server takes every setting of its defaults from the file.
do
  local ircserver = require("chatd.server")
  local new = ircserver.new
  local given
  ircserver.new = function(config)
    given = { name = config.name ~= nil, port = config.port, data = config.data }
    new(config)
    return nil, "stopped", STOP
  end
  program("ircd")
  put("default.ircd", given)
  local defaults = {}
  for key, value in pairs(ircserver.defaults) do defaults[key] = value end
  put("ircd.defaults", defaults)
  local named = {}
  for _, path in ipairs({ "/rom/programs/ircd.lua", "/rom/modules/main/chatd/server.lua" }) do
    local handle = assert(fs.open(path, "r"))
    local source = handle.readAll()
    handle.close()
    for key in source:gmatch("config%.(%a[%w_]*)") do named[key] = true end
  end
  harness.put("ircd.named", list(named))
  ircserver.new = new
end

-- certd.cfg
do
  local authority = require("trunkline.authority")
  local new = authority.new
  local host
  authority.new = function(name)
    host = name
    error(STOP, 0)
  end
  overrides["/etc/certd.cfg"] = watched("certd", { host = "ca.mc" })
  program("certd", "list")
  overrides["/etc/certd.cfg"] = nil
  authority.new = new
  harness.put("certd.host", host)
end

-- eventd.cfg
do
  local proxy = watched("eventd", { unlock = { back = "pw" } })
  env.textutils = setmetatable({ unserialise = function(text)
    if text == "{}" then return proxy end
    return textutils.unserialise(text)
  end }, { __index = textutils })
  store.writeAtomic("/etc/eventd.cfg", "{}")
  program("eventd", "list")
  env.textutils = nil
end

-- trunkline.cfg
do
  local registry = require("trunkline.registry")
  put("default.autoRenew", registry.autoRenewSettings())
  local unserialise = textutils.unserialise
  local proxy = watched("trunkline", { autoRenew = watched("autoRenew", {}) })
  store.writeAtomic("/etc/trunkline.cfg", "{}")
  textutils.unserialise = function(text)
    if text == "{}" then return proxy end
    return unserialise(text)
  end
  registry.autoRenewSettings()
  textutils.unserialise = unserialise
  fs.delete("/etc/trunkline.cfg")
end

-- links.cfg: pairs of a text and an address, eight at most; others are passed over.
do
  local layout = require("trunkline.layout")
  local links = { { "Map", "https://map.mc/" }, { "no address" }, { text = "Bank", url = "https://bank.mc/" } }
  for i = 1, 12 do links[#links + 1] = { "L" .. i, "https://l" .. i .. ".mc/" } end
  store.writeTable(layout.LINKS, links)
  put("links", layout.links("here.mc"))
end

-- certsign.cfg
do
  local secure = require("trunkline.secure")
  assert(secure.delegate({ host = "shop.mc", provider = "host.mc", tenant = "ann", pub = "00ff",
    expires = 1798342923, life = 86400, other = "not kept" }))
  put("wrote.certsign", file(secure.DELEGATIONS))
end

-- service.cfg
do
  local service = require("trunkline.service")
  assert(service.enable("harvest", "farm/harvest", { "north" }))
  assert(service.restart("harvest"))
  assert(service.stop("harvest"))
  put("wrote.service", file(service.CONFIG))
end

-- hooks.cfg: both ways of subscribing.
do
  local hooks = require("trunkline.hooks")
  assert(hooks.subscribe("https://base.mc/hook", "a-shared-key-of-16", { "harvest" }))
  local journal = assert(require("trunkline.events").open({ dir = hooks.DIR, subscribers = hooks.CONFIG }))
  assert(journal:subscribe("https://mill.mc/hook", "a-shared-key-of-16", { "custom.*" }))
  put("wrote.hooks", file(hooks.CONFIG))
end

-- pkg.cfg
do
  local pkg = require("trunkline.pkg")
  local manifest = { name = "farm", version = "1.0", type = "program", author = "Ann", title = "Farm helper",
    about = "Harvests.", command = "farm", role = { order = 8, label = "A farm", service = true, port = 80, settings = "/etc/farm.cfg", init = true,
      next = { "Plant." } }, desk = { id = "farm", title = "Farm", settings = "/etc/farm.cfg" },
    files = { { path = "farm.lua" } } }
  local plan = assert(pkg.plan(manifest, { "print('farm')" }))
  assert(pkg.apply("base.mc", manifest, pkg.hash("manifest"), plan, function() return false end))
  put("wrote.pkg", file(pkg.RECORD))
end

-- sim.cfg: the networks of a card written before.
do
  local sim = require("trunkline.sim")
  _G.trunkline_sim = {
    read = function() return { id = "card", number = "", blank = true } end,
    write = function() return "card" end,
  }
  assert(sim.write("top", { number = "205", account = "205", password = "p", exchange = "tel.mc",
    wifi = { { name = "Town", password = "open sesame", extra = 1 } } }))
  put("wrote.sim", file(sim.KNOWN))
  overrides[sim.KNOWN] = watched("sim", { wifi = {} })
  sim.known()
  overrides[sim.KNOWN] = nil
  _G.trunkline_sim = nil
end

-- site.cfg, and webd.cfg as `site` writes it.
do
  require("trunkline.content").call = function() return "abcdef0123" end
  fs.makeDir("/other")
  assert(program("site", "new", "home", "/www", "--title", "Ann", "--domain", "ann.mc"))
  assert(program("site", "content"))
  assert(program("site", "join", "host.mc", "secret"))
  assert(program("site", "use", "/other"))
  put("wrote.site", file("/etc/site.cfg"))
  put("wrote.webd", file("/etc/webd.cfg"))
end

-- The files of the servers: the defaults, and every key the programs name.
do
  put("default.maild", require("mailer.server").defaults())
  put("default.membersd", require("accounts.members").defaults())
  put("default.pbxd", assert(require("pbx.server").normalise({})))
  put("default.printd", assert(require("printing.server").normalise({})))
  put("default.hostd", require("hosting.hostd").DEFAULTS)
  put("default.desk", assert(require("ownerdesk.desk").config("/no-desk.cfg")))
  local modules = "/rom/modules/main/"
  for file, sources in pairs({
    maild = { "mailer/server", "maild" }, membersd = { "accounts/members", "membersd" },
    pbxd = { "pbx/server", "pbx/hook", "pbxd" }, printd = { "printing/server", "printd" },
    hostd = { "hosting/hostd", "hostd" },
    desk = { "ownerdesk/desk", "ownerdesk/deskpages", "ownerdesk/deskremote" },
  }) do
    local named = {}
    for _, name in ipairs(sources) do
      for _, path in ipairs({ modules .. name .. ".lua", "/rom/programs/" .. name .. ".lua" }) do
        if fs.exists(path) then
          local handle = assert(fs.open(path, "r"))
          local source = handle.readAll()
          handle.close()
          for key in source:gmatch("config%.(%a[%w_]*)") do named[key] = true end
        end
      end
    end
    harness.put("named." .. file, list(named))
  end
  local handle = assert(fs.open("/rom/programs/desk.lua", "r"))
  harness.put("desk.saved", tostring(handle.readAll():find("routerPassword = ", 1, true) ~= nil))
  handle.close()
end

for name, keys in pairs(seen) do harness.put("read." .. name, list(keys)) end
