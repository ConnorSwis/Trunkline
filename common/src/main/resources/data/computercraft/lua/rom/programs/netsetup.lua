-- netsetup: put this computer on the network, in a few questions: which network, its address and a name. It installs
-- no servers: those are programs you write or install. An installed package may add one step of its own
-- (trunkline.packages).
local ui = require("trunkline.ui")
local net = require("trunkline.net")
local service = require("trunkline.service")
local diagnose = require("trunkline.diagnose")

local argv, flags = ui.args({ ... })
if flags.help or argv[1] then
  print("Usage: netsetup")
  print("Set up your network,")
  print("address and domain")
  print("name.")
  print("Press Enter for defaults.")
  print("You can rerun netsetup.")
  return
end
if not ui.requireNetwork() then return end

local function step(text) ui.print(text, colours.yellow) end

local function problem(code, message, hint)
  ui.fail(tostring(message), code, hint or select(2, diagnose.explain(code)))
  print("Guide: help trunkline-start")
end

---------------------------------------------------------------------------- join
step("1. Network")
local names = {}
for name in pairs(trunkline.interfaces()) do names[#names + 1] = name end
table.sort(names)
if #names == 0 then
  ui.fail("no network interface", "no_address",
    "Connect a Network Interface or install a Wireless Network Card, then rerun netsetup.")
  print("Guide: help trunkline-start")
  return
end
local name = names[1]
if #names > 1 then name = names[ui.choose("Which interface?", names)] end

if trunkline.interfaces()[name].kind == "wireless" and trunkline.networks then
  local found = trunkline.networks(name) or {}
  if #found == 0 then
    print("No networks in range.")
  else
    local labels = {}
    for i, network in ipairs(found) do
      labels[i] = network.ssid .. (network.locked and " (key)" or "") .. (network.joined and " *" or "")
    end
    local network = found[ui.choose("Which network?", labels)]
    local key
    if network.locked then
      write("Key: ")
      key = ui.fromDisplay(read("*"))
    end
    local ok, code, message = trunkline.join(name, network.ssid, key)
    if not ok then return problem(code, message) end
  end
end

local function waitAddress(seconds)
  return net.wait(function()
    local info = trunkline.interfaces()[name]
    if info and info.up and info.address then return true, info end
    return false
  end, seconds)
end

local info = trunkline.interfaces()[name]
if info.mode == "dhcp" and not info.address then
  print("Waiting for an address...")
  trunkline.renew(name)
  info = waitAddress(8) or trunkline.interfaces()[name]
end
if info.address then
  print(name .. ": " .. info.address .. "/" .. info.prefix)
else
  print("No address from DHCP.")
end

---------------------------------------------------------------------------- address
step("2. Address")
if ui.confirm("Set a fixed address?", not info.address) then
  print("Like 10.0.1.20/24; the /24 is the")
  print("prefix: how big the network is.")
  while true do
    local address = ui.ask("Address/len", info.address and (info.address .. "/" .. info.prefix))
    local gateway = ui.ask("Gateway (optional)", info.gateway)
    local dnsServer = ui.ask("DNS server", info.dns[1] or "10.255.0.53")
    local ok, code, message = trunkline.configure(name, {
      mode = "static", address = address, gateway = gateway ~= "" and gateway or nil,
      dns = dnsServer ~= "" and { dnsServer } or nil,
    })
    if ok then break end
    problem(code, message, "Use an address like 10.0.1.20/24.")
  end
end
info = waitAddress(5) or trunkline.interfaces()[name]
if not info.address then
  ui.fail("still no address", "no_address", "Check the router connection and rerun netsetup.")
  print("Guide: help trunkline-start")
  return
end
local address = info.address

-- Behind a home router this address works at home only; outside, the router's own address stands for all of the
-- home. Says which of the two this computer has.
local function outside()
  local ok, provision = pcall(trunkline.provision)
  local line = ok and type(provision) == "table" and type(provision.line) == "table" and provision.line or nil
  local router = peripheral and peripheral.find("trunkline_router")
  local nat
  if router and router.info then
    local info = router.info()
    if info and info.nat then nat = { role = info.role, wan = info.nat.wan } end
  end
  -- A router which has an owner tells what it is only to computers its owner has allowed.
  if not line and router and router.requestAccess and router.info and not (router.info() or {}).nat
    and address:match("^192%.168%.") then
    router.requestAccess(os.getComputerLabel() or "website", { "settings" })
    print("Asked the router beside this computer for access. On its")
    print("screen, Computers: Allow. Then run netsetup again.")
  end
  local home = type(nat) == "table" and nat.role == "home"
  if not line and not (home and address:match("^192%.168%.")) then return nil end
  return { wan = line and line.wan or home and nat.wan or nil, router = home and router or nil }
end
local behind = outside()
if behind then
  print("Home router: " .. address)
  print("works at home only.")
  print(behind.wan and ("Outside address: " .. behind.wan) or "No line to the outside yet.")
elseif address:match("^192%.168%.") then
  print(address .. " is a local address.")
end

-- Port 443 to this computer, on the router beside it. True when done; otherwise what to do is printed.
local function forwardHttps()
  local rule = { proto = "stream", first = 443, last = 443, to = address, toPort = 443, name = "website" }
  local router = behind.router
  if router and router.setRules then
    local list = {}
    -- Not read is not empty: the other forwards must not be replaced by this one alone.
    local rules = router.rules()
    for _, each in ipairs((rules or {}).forwards or {}) do
      if not (each.proto == "stream" and each.first <= 443 and each.last >= 443) then list[#list + 1] = each
      elseif each.to ~= address then print("Replacing 443 -> " .. tostring(each.to)) end
    end
    list[#list + 1] = rule
    local ok, code, message = false, "denied", "not allowed to read its forwards"
    if rules then ok, code, message = router.setRules({ forwards = list }) end
    if ok then
      print("Port 443 now comes here.")
      return true
    end
    ui.print("The router said no: " .. tostring(message or code), colours.orange)
    if code == "denied" and router.requestAccess then
      router.requestAccess(os.getComputerLabel() or "website", { "settings" })
      print("Asked. On the router's screen,")
      print("Computers: Allow. Then rerun")
      print("netsetup.")
      return false
    end
  end
  print("On the router, forward:")
  print(" stream 443 -> " .. address .. ":443")
  return false
end

---------------------------------------------------------------------------- domain
step("3. Domain name")
print("e.g. acme.craft")
local registry = require("trunkline.registry")
local dns = require("trunkline.dns")

-- Set when the registry could not be used and the user carried on without a name.
local unregistered

-- After a failed registry call: true to try again, false to carry on without a name.
local function retry(name, code, message)
  problem(code, message, "Check the connection to the Registry Node.")
  print("No name was registered.")
  if ui.confirm("Try again?", true) then return true end
  unregistered = name
  return false
end

local function chooseDomain()
  while true do
    local text = ui.ask("Name (blank to skip)")
    if text == "" then return nil end
    local domain = dns.parseName(text)
    if not domain or not domain:find(".", 1, true) then
      print("Use a name like acme.craft.")
    else
      local owned = registry.loadKey(domain) ~= nil
      local reply, code, message
      if owned then
        reply, code, message = registry.info(domain)
        if reply then return domain, reply end
      else
        reply, code, message = registry.check(domain)
      end
      if reply and not reply.available then
        print(domain .. " is taken. Try another.")
      else
        if reply or (owned and code == "not_found") then
          reply, code, message = registry.register(domain)
        end
        if reply then
          print("Registered " .. domain)
          if not owned then print("Key: /" .. registry.keyPath(domain)) end
          return domain, {}
        end
        if not retry(domain, code, message) then return nil end
      end
    end
  end
end

local domain, current = chooseDomain()

-- What the name should point at: this computer, or for a website behind a home router the router's outside address,
-- and then only after a yes to it and to the port forward.
local published = address
if domain and behind then
  published = nil
  if behind.wan then
    print("To be reached from outside:")
    print(" DNS " .. domain .. " A " .. behind.wan)
    print(" Forward port 443 here")
    print("443 is https: run 'cert " .. domain .. "'")
    print("and set secure = true in webd.cfg.")
    print("The outside address may change;")
    print("then run netsetup again.")
    if ui.confirm("Do both now?", false) then
      published = behind.wan
      forwardHttps()
    end
  end
  -- With no line to the outside, the address at home is the only one there is.
  if not behind.wan then
    print("No outside address. The name")
    print("can point here, for use at")
    print("home only.")
    -- An address which is published already is not replaced by pressing Enter.
    local unset = true
    for _, rr in ipairs(current.records or {}) do
      if rr.n == domain and rr.t == "A" and rr.a ~= address then unset = false end
    end
    if ui.confirm("Point it here?", unset) then published = address end
  end
  if not published then
    print("The name is left as it is.")
    print("Rerun netsetup to publish it,")
    print("or type:")
    print(" domain set " .. domain .. " @ A")
    print("  " .. (behind.wan or address))
  end
end

if domain and published then
  -- Only the address record of the name is replaced; everything else stays.
  local records = {}
  for _, rr in ipairs(current.records or {}) do
    if not (rr.n == domain and rr.t == "A") then records[#records + 1] = rr end
  end
  records[#records + 1] = { n = domain, t = "A", ttl = 60, a = published }
  local reply, code, message = registry.setRecords(domain, records)
  if not reply then return problem(code, message) end
  print(domain .. " -> " .. published)
  local held = registry.info(domain)
  if held and held.lease == 0 then
    print("No expiry date.")
  elseif held then
    -- Rounded up: a lease granted a moment ago is already a second short of its days.
    print(("Domain expires in %d days. It renews on startup and while services run.")
      :format(math.ceil(held.expiresIn / 86400)))
  end
  if info.mode == "dhcp" and published == address then
    print("If the address changes, run")
    print("netsetup again.")
  end
end

---------------------------------------------------------------------------- what installed packages add
local roles = require("trunkline.packages").roles()
local role
if #roles > 0 then
  step("4. Installed programs")
  local labels = { "Nothing more" }
  for i, each in ipairs(roles) do labels[i + 1] = each.label end
  role = roles[ui.choose("Set up one?", labels) - 1]
end

-- How this computer ends: what is here and where to go on.
local function finish()
  if unregistered then
    ui.print("No name was registered. " .. unregistered .. " is unavailable.", colours.orange)
    print("Connect a Registry Node and rerun netsetup.")
  end
  print("Help: trunkline")
end

if not role then
  print("This computer is online.")
  print("Try: browser, diagnose")
  print("A website: webd init, webd")
  if domain then print("Padlock: cert " .. domain) end
  return finish()
end

if role.program and not shell.resolveProgram(role.program) then
  ui.fail("this computer has no " .. role.program .. " program", "not_found",
    "Install its package again (pkg), then run netsetup.")
  return
end
-- Two servers cannot answer on one port.
if role.program and role.port then
  local services = service.load().services
  -- The mod's own web server counts too.
  for _, other in ipairs({ { program = "webd", port = 80 }, table.unpack(roles) }) do
    local set = other.program and other.program ~= role.program and other.port == role.port
      and services[other.program]
    if set and set.enabled then
      ui.fail("this computer already runs " .. other.program .. " on the same port", "in_use",
        "Use another computer, or 'service disable " .. other.program .. "' and run netsetup again.")
      return
    end
  end
end
if role.start and not domain then
  print("This needs a domain. Rerun netsetup to register one.")
  return
end

-- A package's service which writes its own settings file first.
if role.init and not fs.exists(role.settings) then
  shell.run(role.program, "init")
end

---------------------------------------------------------------------------- services
-- How the supervisor's start of a service went: true once it has kept running for a moment, false and the reason
-- when it stopped, nil when no supervisor says. before: what it reported ahead of this start.
local function started(name, before)
  local deadline, since = os.clock() + 15, nil
  while os.clock() < deadline do
    sleep(0.2)
    local each = service.status().services[name]
    if each and each.state == "waiting" and each.restarts > (before and before.restarts or 0) then
      return false, each.detail
    end
    if each and each.state == "running" then
      since = since or os.clock()
      if os.clock() - since >= 3 then return true end
    else
      since = nil
    end
  end
  return nil
end

if role.start then
  local run = "shell.run(\"" .. role.start .. "\")"
  local store = require("trunkline.store")
  if not fs.exists("/startup.lua") then
    local ok, code, message = store.writeAtomic("/startup.lua", run .. "\n")
    if not ok then return problem(code, message) end
    print("Saved to /startup.lua.")
  elseif not (store.read("/startup.lua") or ""):find(role.start:sub(2), 1, true) then
    print("Add to /startup.lua:")
    print(" " .. run)
  end
  if service.load().services.webd then
    service.disable("webd")
    print("Stopped webd. This program serves its own pages.")
  end
  ui.print("Next:", colours.yellow)
  for _, line in ipairs(role.next) do print(line) end
  print("Then run: " .. role.name .. " (or reboot).")
  print("Site: https://" .. domain)
else
  -- A server already running reads its configuration again only when restarted.
  local before = service.status().services[role.program]
  local ok, code, message = service.enable(role.program, role.program, {})
  if not ok then return problem(code, message) end
  if not multishell then
    ok, code, message = service.installStartup()
    if not ok then return problem(code, message) end
    print("Ready. Reboot to start it,")
    print("or run 'service run'.")
  else
    if not service.status().alive then
      local tab = shell.openTab("/rom/programs/service.lua", "run")
      if tab then multishell.setTitle(tab, "services") end
    end
    -- One waiting to be tried again is started now, so that what was just set up is what is judged.
    if before and before.state == "waiting" then service.restart(role.program) end
    local good, why = started(role.program, before)
    if good then
      print("Started " .. role.program .. ".")
      print("Check: service status")
    elseif good == false then
      ui.print(role.program .. " did not start:", colours.orange)
      print(why)
      print("Log: service logs " .. role.program)
    else
      print("Cannot tell if " .. role.program .. " runs.")
      print("Check: service status")
    end
  end
  for _, line in ipairs(role.next or {}) do print(line) end
end
finish()
