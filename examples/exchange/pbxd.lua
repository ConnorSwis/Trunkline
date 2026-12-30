-- pbxd: telephone exchange. Settings in /etc/pbxd.cfg; registrations, self-registered numbers, waiting
-- messages and logs in /srv/pbxd.
-- The exchange's modules lie in pbx/, beside this program (README.md).
if shell then package.path = "/" .. fs.combine(shell.getRunningProgram(), "../?.lua") .. ";" .. package.path end
local ui = require("trunkline.ui")
local store = require("trunkline.store")

local argv, flags = ui.args({ ... }, { config = true, data = true, signup = true, cert = true })
local configPath = flags.config or "/etc/pbxd.cfg"
local dataDir = flags.data or "/srv/pbxd"

local usage = {
  "pbxd            run",
  "pbxd init <domain>",
  "  [--signup on|off]",
  "  [--cert on|off]",
  "pbxd cert",
  "pbxd signup [on|off]",
  "pbxd signup range <a> <b>",
  "pbxd signup limit <n>",
  "pbxd signups",
  "pbxd signups clear",
  "  unused|all",
  "pbxd code <number>",
  "pbxd replace <number>",
  "pbxd messages",
  "pbxd messages clear",
  "  <number>|all",
  "pbxd messages delete <id>",
  "pbxd add <number> [acct]",
  "pbxd passwd <acct>",
  "pbxd remove <number>",
  "pbxd name <num> <name>",
  "pbxd group <num> <member..>",
  "pbxd mode <group>",
  "  order|rotate",
  "pbxd ring <secs> [group]",
  "pbxd forward <num>",
  "  <target> [fallback]",
  "pbxd forward <num> off",
  "pbxd forwards allow|deny",
  "pbxd queue <num> <name>",
  "  <member..> | off",
  "pbxd queue <num> wait <s>",
  "pbxd menu <num> text <..>",
  "pbxd menu <num> <0-9>",
  "  <target> [label] | off",
  "pbxd menu <num> off",
  "pbxd pickup on|off",
  "pbxd trunk <prefix>",
  "  <domain> [keep] | off",
  "pbxd alias <domain> [off]",
  "pbxd suspend <number>",
  "pbxd resume <number>",
  "pbxd counts [number]",
  "pbxd list",
  "pbxd log",
  "pbxd members join <d> <code>",
}

if flags.help then
  textutils.pagedPrint(table.concat(usage, "\n"))
  return
end

if not ui.requireNetwork() then return end
local pbx = require("pbx.server")

local function load()
  local data = store.read(configPath)
  if not data then return pbx.normalise({ domain = pbx.defaultDomain() }), "" end
  local value = textutils.unserialise(data)
  local config, message = pbx.normalise(value)
  if not config then return nil, data, message end
  return config, data
end

local function save(config)
  -- Empty tables and repeated values are fine for textutils: there are no shared tables here.
  local ok, code, message = store.writeTable(configPath, config)
  if not ok then return nil, code, "cannot write " .. configPath .. ": " .. tostring(message) end
  return true
end

local function askPassword(prompt)
  write(prompt)
  local first = read("*")
  if not first or first == "" then return nil end
  write("Again: ")
  if read("*") ~= first then
    printError("The passwords differ.")
    return nil
  end
  return first
end

-- Run one admin command against the saved settings; prints the result.
local function administer(args)
  local config, _, problem = load()
  if not config then
    ui.fail(configPath .. ": " .. tostring(problem), "invalid", "Fix or delete " .. configPath)
    return false
  end
  local lines, message = pbx.admin(config, args, askPassword, { data = dataDir })
  if not lines then
    ui.fail(tostring(message), "invalid", "pbxd --help")
    return false
  end
  local reading = args[1] == "list" or args[1] == "counts" or (args[1] == "signups" and not args[2]) or args[1] == "messages"
    or (args[1] == "signup" and not args[2])
  if not reading then
    local ok, code, saveMessage = save(config)
    if not ok then
      ui.fail(tostring(saveMessage), code)
      return false
    end
  end
  textutils.pagedPrint(table.concat(lines, "\n"))
  return true
end

local function showLog()
  local data = store.read(fs.combine(dataDir, "calls.log"))
  if not data then print("No calls logged yet.") return end
  textutils.pagedPrint((data:gsub("\n$", "")))
end

-- Ask for a whole number, offering the current one, until it is in range.
local function askNumber(question, default, low, high)
  while true do
    local value = tonumber(ui.ask(question, ("%d"):format(default)))
    if value and value % 1 == 0 and value >= low and value <= high then return value end
    print(("Type a number from %d to %d."):format(low, high))
  end
end

-- Whether phones may get a number by themselves, and which numbers.
local function askSignup(signup, fresh)
  if flags.signup then
    signup.enabled = flags.signup == "on"
    return
  end
  print("Phones can get a number by themselves (sign-up).")
  signup.enabled = ui.confirm("Allow sign-up?", fresh or signup.enabled)
  if not signup.enabled then return end
  signup.first = askNumber("First number", signup.first, 0, 99999999)
  signup.last = askNumber("Last number", math.max(signup.last, signup.first), signup.first, 99999999)
  signup.perAddress = askNumber("Numbers per computer", signup.perAddress, 1, 16)
end

-- Make the certificate which lets phones check who is calling.
local function makeCertificate(domain)
  local cert, code, message = require("trunkline.secure").newCert(domain)
  if not cert then
    ui.fail("no certificate: " .. tostring(message), code, "It needs the key of " .. domain .. " here.")
    return false
  end
  print("Certificate made: calls and texts")
  print("of " .. domain .. " now show as verified.")
  return true
end

local command = argv[1]
if command == "members" then
  require("trunkline.accounts").command("phone", "pbxd", argv)
  return
elseif command == "cert" then
  local config, _, problem = load()
  if not config then return ui.fail(tostring(problem), "invalid", "Fix or delete " .. configPath) end
  if config.domain == "" then return ui.fail("no domain yet", "invalid", "pbxd init <domain>") end
  makeCertificate(config.domain)
  return
elseif command == "init" then
  local domain = (argv[2] or ""):lower()
  if domain ~= "" and not pbx.isDomain(domain) then
    return ui.fail("'" .. domain .. "' is not a domain name", "invalid", "pbxd init acme.craft")
  end
  if flags.signup and flags.signup ~= "on" and flags.signup ~= "off" then
    return ui.fail("--signup is on or off", "invalid", "pbxd init acme.craft --signup on")
  end
  local fresh = not fs.exists(configPath)
  local config, _, problem = load()
  if not config then return ui.fail(tostring(problem), "invalid", "Fix or delete " .. configPath) end
  config.domain = domain
  askSignup(config.signup, fresh)
  local ok, code, message = save(config)
  if not ok then return ui.fail(tostring(message), code) end
  print("Wrote " .. configPath)
  if domain ~= "" and flags.cert ~= "off" and pbx.canCertify(domain)
      and (flags.cert == "on" or ui.confirm("Show callers as verified?", true)) then
    makeCertificate(domain)
  end
  if config.signup.enabled then
    print(("Sign-up open: %d to %d."):format(config.signup.first, config.signup.last))
  end
  print("Next: pbxd add 100")
  if domain ~= "" then
    print("Point the name here:")
    print(" domain set " .. domain .. " @ A <address>")
    print("Or, with a name server of your own:")
    print(" dnsd add " .. domain .. " _phone._datagram SRV 0 0 " .. config.port .. " <host name of this computer>")
  end
  return
elseif command == "log" then
  return showLog()
elseif command then
  administer(argv)
  return
end

local config, loaded, problem = load()
if not config then return ui.fail(configPath .. ": " .. tostring(problem), "invalid", "Fix or delete " .. configPath) end

local net = require("trunkline.net")
local json = require("trunkline.json")
local log = require("trunkline.log")

local socket, code, message = net.udp(config.port)
if not socket then
  return ui.fail("cannot use port " .. config.port .. ": " .. tostring(message), code,
    code == "in_use" and "Stop the other program on that port, such as a second pbxd." or nil)
end

local server
local scheduler
local members = require("trunkline.accounts").client("phone")

-- Checks a member's sign-in at the members server, without holding up the other phones.
local verifier = members and function(account, serverName, nonce, proof, done)
  scheduler:spawn(function()
    local person, code = members:verify(account, serverName, nonce, proof)
    done(person ~= nil, code)
  end)
end

-- Where another domain's exchange is, found the way phones find it. Runs beside the other work.
local function resolve(domain, done)
  scheduler:spawn(function()
    local dns = require("trunkline.dns")
    local found = {}
    local records = dns.srv("_phone._datagram", domain, { timeout = 4 })
    records = records or { { d = domain, port = pbx.PORT } }
    for i = 1, math.min(#records, 4) do
      local address = net.resolve(records[i].d, { timeout = 4 })
      if address then found[#found + 1] = { address = address, port = records[i].port } end
    end
    done(found)
  end)
end

-- What happened (texts, and calls when records are kept) goes to whoever subscribed to it.
local events = require("trunkline.events").open()
-- Call records, unless the settings say "records = false".
local records
if config.records ~= false then
  records, code, message = require("pbx.cdr").open(fs.combine(dataDir, "records"), { events = events })
  if not records then
    socket:close()
    return ui.fail("cannot load the call records: " .. tostring(message), code, "Repair or delete them.")
  end
end

server, code, message = pbx.new(config, {
  records = records,
  events = events,
  data = dataDir,
  resolve = resolve,
  verifyMember = verifier,
  sign = pbx.signer(function() return config.domain end),
  send = function(address, port, text) socket:send(address, port, text) end,
  introduce = function(address, port, text) socket:send(address, port, text) end,
})
if not server then
  socket:close()
  return ui.fail("cannot load " .. dataDir .. ": " .. tostring(message), code, "Repair or delete it.")
end

local errors = log.open(fs.combine(dataDir, "pbxd.log"), { maxBytes = 8192 })
scheduler = net.scheduler(function(err) errors:error(tostring(err)) end)

local view, prompting, notice = "status", false, nil

local function draw()
  if prompting then return end
  local width, height = term.getSize()
  ui.clear()
  ui.row(1, "pbxd " .. (config.domain ~= "" and config.domain or "(no domain)"), colours.black, colours.lightGrey)
  local address = net.localAddress()
  ui.row(2, address and ("Address " .. address .. ":" .. config.port) or "No address! Run 'ip'.",
    address and colours.lime or colours.red)
  local rows = {}
  local stats = server:stats()
  if view == "status" then
    rows = {
      "Numbers     " .. stats.numbers,
      "Registered  " .. stats.registered,
      "Calls       " .. stats.calls,
      "Refused     " .. stats.refused,
      "Bad logins  " .. stats.failedLogins,
    }
    if stats.hook then table.insert(rows, 1, stats.hook) end
    rows[#rows + 1] = "Waiting     " .. stats.waiting .. " texts"
    if stats.holding > 0 then rows[#rows + 1] = "On hold     " .. stats.holding .. " callers" end
    rows[#rows + 1] = "Callers     " .. (pbx.certificate(config.domain) and "verified" or "unverified")
    local signup = server.config.signup
    rows[#rows + 1] = "Sign-up     " .. (signup.enabled and ("%d-%d"):format(signup.first, signup.last) or "closed")
    if stats.dropped > 0 then rows[#rows + 1] = "Rate drops  " .. stats.dropped end
    if stats.numbers == 0 and not signup.enabled then
      rows[#rows + 1] = "Add one: press : then"
      rows[#rows + 1] = "add 100"
    end
    if config.domain == "" then rows[#rows + 1] = "No domain: pbxd init" end
  elseif view == "phones" then
    for _, number in ipairs(pbx.sortedKeys(server.config.numbers)) do
      local contacts = server:contacts(number)
      rows[#rows + 1] = number .. (contacts[1] and (" " .. contacts[1].address) or " offline")
    end
    if #rows == 0 then rows = { "No numbers yet.", "Press : then", "add 100" } end
  else
    for _, call in ipairs(server.recent) do
      rows[#rows + 1] = call.from .. " > " .. call.to
      rows[#rows + 1] = "  " .. call.result
    end
    if #rows == 0 then rows = { "No calls since start." } end
  end
  for i = 1, math.min(#rows, height - 5) do ui.row(i + 3, rows[i]) end
  if notice then ui.row(height - 1, notice, colours.yellow) end
  ui.row(height, width >= 40 and "S status  P phones  C calls  : command  Q quit"
    or "S P C  : command  Q quit", colours.black, colours.lightGrey)
  ui.reset()
end

local function reload()
  -- Parsed only when the text has changed.
  if (store.read(configPath) or "") == loaded then return end
  local fresh, data, why = load()
  if data == loaded then return end
  loaded = data
  if not fresh then
    notice = "Bad settings; kept old"
    errors:error("settings not reloaded: " .. tostring(why))
    return
  end
  if fresh.port ~= config.port then notice = "Restart to change port" end
  config = fresh
  server:apply(fresh)
end

scheduler:spawn(function()
  while true do
    local address, port, data = socket:receive()
    if address then
      local ok, err = pcall(server.datagram, server, address, port, data)
      if not ok then errors:error(tostring(err)) end
    elseif port ~= "timeout" then
      errors:error("receive failed: " .. tostring(port))
      notice = "Network socket closed"
      scheduler:stop()
      return
    end
  end
end)

if members then
  server:setMembers(members.people)
  scheduler:spawn(function()
    members:watch(function()
      -- A phone's sign-in starts with the salt of the password, asked once per password.
      for name, person in pairs(members.people) do
        if person.on and person.number and not person.salt then
          local asked = members:challenge(name)
          if asked then
            person.salt, person.iterations = asked.salt, asked.iterations
            members:save()
          end
        end
      end
      server:setMembers(members.people)
    end)
  end)
end

scheduler:spawn(function()
  local beats = 0
  while true do
    os.sleep(0.5)
    beats = beats + 1
    -- One failure must not end housekeeping for good.
    local ok, err = pcall(function()
      if beats % 2 == 0 then reload() end
      server:tick()
      if beats % 2 == 0 then draw() end
    end)
    if not ok then
      if err == "Terminated" then error(err, 0) end
      errors:error(tostring(err))
    end
  end
end)

-- The hook's used() may wait, for a peripheral for one: it is given the events it waits for.
scheduler:spawn(function()
  while true do
    local event = table.pack(os.pullEvent())
    local ok, err = pcall(server.hook.event, server.hook, table.unpack(event, 1, event.n)) ---@diagnostic disable-line: invisible
    if not ok then errors:error(tostring(err)) end
  end
end)

if events then
  scheduler:spawn(function()
    while true do
      os.sleep(5)
      -- Reads nothing while nothing changed and nothing is due.
      local ok, err = pcall(events.deliver, events)
      if not ok then
        if err == "Terminated" then error(err, 0) end
        errors:error(tostring(err))
      end
    end
  end)
end

-- The directory, one request per stream connection on the same port number.
local directory, directoryCode = net.serve(config.port, function(conn)
  local line = conn:readLine(5, 1024)
  local request = line and json.decode(line, 1024)
  if not request then return end
  if request.op == "directory" then
    local entries = server:directory()
    conn:send(json.encode({ ok = true, entries = json.array(entries) }) .. "\n")
  else
    conn:send(json.encode({ ok = false, code = "invalid" }) .. "\n")
  end
end, { scheduler = scheduler, maxClients = 4, idleTimeout = 5 })
if not directory then errors:warn("no directory service: " .. tostring(directoryCode)) end

scheduler:spawn(function()
  while true do
    local event, key = os.pullEvent()
    if event == "char" then
      key = key:lower()
      if key == "s" then view, notice = "status", nil
      elseif key == "p" then view = "phones"
      elseif key == "c" then view = "calls"
      elseif key == "q" then
        scheduler:stop()
        return
      elseif key == ":" then
        prompting = true
        ui.clear()
        print("Command (add 100, list..)")
        write("pbxd ")
        local args = {}
        for word in (read() or ""):gmatch("%S+") do args[#args + 1] = word end
        if #args > 0 then
          administer(args)
          reload()
          print("Press Enter.")
          read()
        end
        prompting = false
      end
      draw()
    elseif event == "term_resize" then
      draw()
    end
  end
end)

draw()
local ok, err = pcall(scheduler.run, scheduler)
if directory then directory.close() end
server:flush()
socket:close()
ui.clear()
if not ok and err ~= "Terminated" then return ui.fail(tostring(err), nil, "Check " .. dataDir .. "/pbxd.log") end
print("pbxd stopped.")
