-- maild: mail server for one or more domains, and its administration.
-- Its modules lie in the folder beside this program.
if shell then package.path = "/" .. fs.combine(shell.getRunningProgram(), "../?.lua") .. ";" .. package.path end
local ui = require("trunkline.ui")
local store = require("trunkline.store")

local argv, flags = ui.args({ ... }, { config = true })
local configPath = flags.config or "/etc/maild.cfg"

local function usage()
  print("maild            run")
  print(" init <domain>")
  print(" domain add|remove <d>")
  print(" adduser <name@domain>")
  print(" passwd <address>")
  print(" deluser <address>")
  print(" users")
  print(" quota <address> <n>")
  print(" alias add <a> <to..>")
  print(" alias remove <a>")
  print(" alias list")
  print(" queue [drop <id>]")
  print(" flush    retry now")
  print(" check    test DNS")
  print(" members join <d> <code>")
  print("--config <file>")
end

if flags.help then
  usage()
  return
end

local command = argv[1]
if command == "members" then
  local client = require("trunkline.accounts").command("mail", "maild", argv)
  if client then
    -- The members' addresses are at their domain, so this server takes its mail.
    local settings = store.readTable(configPath, {}) or {}
    local domains = settings.domains or {}
    local known = false
    for _, own in ipairs(domains) do known = known or own == client.domain end
    if not known then
      domains[#domains + 1] = client.domain
      settings.domains = domains
      store.writeTable(configPath, settings)
      print("Serving " .. client.domain .. ". Point its")
      print("MX record here: domain add")
      print(" " .. client.domain .. " @ MX 10 @")
    end
  end
  return
end
-- Only the settings someone chose are kept in the file; everything else follows the defaults.
local raw, _, problem = store.readTable(configPath, {})
if not raw then
  ui.fail(tostring(problem), "invalid", "Fix or delete " .. configPath)
  return
end
if not ui.requireNetwork() then return end

local mail = require("trunkline.mail")
local mailserver = require("mailer.server")
local dns = require("trunkline.dns")

-- The running server asks every second: parsed only when the text has changed.
local seen, cached
local function load()
  local text = store.read(configPath) or ""
  if cached and text == seen then return cached end
  local config, code, message = mailserver.loadConfig(configPath)
  if config then seen, cached = text, config else cached = nil end
  return config, code, message
end

local config, code, message = load()
if not config then
  ui.fail(tostring(message), code, "Fix or delete " .. configPath)
  return
end

local function save()
  local ok, saveCode, saveMessage = store.writeTable(configPath, raw)
  if not ok then ui.fail("cannot write " .. configPath .. ": " .. tostring(saveMessage), saveCode) end
  return ok
end

local function done(ok, failCode, failMessage, text)
  if ok then
    print(text)
  else
    ui.fail(tostring(failMessage), failCode, "Run 'maild --help'.")
  end
end

local function domainName(text)
  local name = text and dns.parseName(text)
  if not name or not name:find(".", 1, true) then
    ui.fail("'" .. tostring(text) .. "' is not a domain", "invalid", "Use a name like acme.craft.")
    return nil
  end
  return name
end

-- A bare name means the only domain.
local function address(text)
  if text and not text:find("@", 1, true) and #config.domains == 1 then text = text .. "@" .. config.domains[1] end
  local full = text and mail.parseAddress(text)
  if not full then
    ui.fail("give an address like name@domain", "invalid", "Run 'maild --help'.")
    return nil
  end
  return full
end

local function password(given)
  if given then return ui.fromDisplay(given) end
  write("Password: ")
  local first = read("*")
  write("Again: ")
  if read("*") ~= first then
    ui.fail("the passwords differ", "invalid", "Run the command again.")
    return nil
  end
  return ui.fromDisplay(first)
end

local function addDomain(name)
  if mailserver.isLocal(config, name) then
    print(name .. " is already served.")
    return
  end
  local domains = {}
  for i, own in ipairs(config.domains) do domains[i] = own end
  domains[#domains + 1] = name
  raw.domains = domains
  if not save() then return end
  print("Serving " .. name)
  print("Next: maild adduser name@" .. name)
  print("DNS: domain set " .. name)
  print("  mail A <this address>")
  print("     domain set " .. name)
  print("  @ MX mail")
end

local function checkDns()
  local own = {}
  for _, info in pairs(trunkline.interfaces()) do
    if info.address then own[info.address] = true end
  end
  local good = true
  for _, domain in ipairs(config.domains) do
    local hosts, mxCode, mxMessage = mail.servers(domain)
    local found = false
    local seen = mxMessage
    if hosts then
      for _, host in ipairs(hosts) do
        local resolved = dns.resolveHost(host)
        if resolved then
          seen = host .. " is " .. resolved .. ", not this computer"
          found = found or own[resolved] == true
        else
          seen = host .. " has no address"
        end
      end
    end
    if found then
      print("ok   " .. domain)
    else
      good = false
      printError("BAD  " .. domain .. ": " .. tostring(seen or mxCode))
      print("Next: point its MX record at this computer.")
    end
  end
  return good
end

if command == "init" or (command == "domain" and argv[2] == "add") then
  local name = domainName(command == "init" and argv[2] or argv[3])
  if name then addDomain(name) end
elseif command == "domain" and argv[2] == "remove" then
  local name = domainName(argv[3])
  if not name then return end
  local domains = {}
  for _, own in ipairs(config.domains) do
    if own ~= name then domains[#domains + 1] = own end
  end
  if #domains == #config.domains then
    ui.fail(name .. " is not served here", "not_found", "Run 'maild domain list'.")
    return
  end
  raw.domains = domains
  if save() then print("Removed " .. name .. ". Its mailboxes are kept on disk.") end
elseif command == "domain" then
  if #config.domains == 0 then print("No domains. maild init <domain>") end
  for _, own in ipairs(config.domains) do print(own) end
elseif command == "adduser" or command == "passwd" then
  local full = address(argv[2])
  if not full then return end
  local secret = password(argv[3])
  if not secret then return end
  local work = command == "adduser" and mailserver.addUser or mailserver.setPassword
  local ok, failCode, failMessage = work(config, full, secret)
  done(ok, failCode, failMessage, (command == "adduser" and "Added " or "New password for ") .. full)
elseif command == "deluser" then
  local full = address(argv[2])
  if not full then return end
  local ok, failCode, failMessage = mailserver.removeUser(config, full)
  done(ok, failCode, failMessage, "Deleted " .. full .. " and its mail.")
elseif command == "users" then
  local users = mailserver.users(config)
  if #users == 0 then print("No users. maild adduser <address>") end
  for _, user in ipairs(users) do
    local used, count = mailserver.usage(config, user)
    print(user)
    print(("  %d msg, %d/%d KiB"):format(count, math.ceil(used / 1024),
      math.floor(mailserver.quota(config, user) / 1024)))
  end
elseif command == "quota" then
  local full = address(argv[2])
  if not full then return end
  local bytes = tonumber(argv[3])
  if not bytes and argv[3] ~= "default" then
    ui.fail("give a number of bytes, or 'default'", "invalid", "maild quota <address> 65536")
    return
  end
  local ok, failCode, failMessage = mailserver.setQuota(config, full, bytes)
  done(ok, failCode, failMessage, "Quota of " .. full .. " set.")
elseif command == "alias" and argv[2] == "add" then
  local alias = address(argv[3])
  if not alias then return end
  local _, _, domain = mail.parseAddress(alias)
  if not mailserver.isLocal(config, domain) then
    ui.fail(domain .. " is not served here", "not_found", "maild domain add " .. domain)
    return
  end
  local targets = {}
  for i = 4, #argv do
    local target = address(argv[i])
    if not target then return end
    if not mailserver.account(config, target) and not config.aliases[target] then
      ui.fail(target .. " is not a local user or alias", "not_found", "Aliases only deliver to this server.")
      return
    end
    targets[#targets + 1] = target
  end
  if #targets == 0 then
    ui.fail("name at least one target", "invalid", "maild alias add <alias> <user>")
    return
  end
  local aliases = config.aliases
  aliases[alias] = targets
  raw.aliases = aliases
  if save() then print(alias .. " -> " .. table.concat(targets, " ")) end
elseif command == "alias" and argv[2] == "remove" then
  local alias = address(argv[3])
  if not alias then return end
  if not config.aliases[alias] then
    ui.fail("no alias " .. alias, "not_found", "Run 'maild alias list'.")
    return
  end
  config.aliases[alias] = nil
  raw.aliases = config.aliases
  if save() then print("Removed " .. alias) end
elseif command == "alias" then
  local names = {}
  for name in pairs(config.aliases) do names[#names + 1] = name end
  table.sort(names)
  if #names == 0 then print("No aliases.") end
  for _, name in ipairs(names) do print(name .. " -> " .. table.concat(config.aliases[name], " ")) end
elseif command == "queue" and argv[2] == "drop" then
  local ok, failCode, failMessage = mailserver.dequeue(config, argv[3])
  done(ok, failCode, failMessage, "Dropped.")
elseif command == "queue" then
  local queue = mailserver.queue(config)
  if #queue == 0 then print("Nothing waiting.") end
  for _, entry in ipairs(queue) do
    print(entry.id)
    print(" " .. entry.from .. " -> " .. table.concat(entry.to, " "))
    local wait = math.max(0, entry.next - math.floor(os.epoch("utc") / 1000))
    print((" tries %d, next in %ds"):format(entry.attempts, wait))
    if entry.error then print(" " .. ui.toDisplay(entry.error)) end
  end
elseif command == "flush" then
  print(("%d message(s) due now."):format(mailserver.flush(config)))
elseif command == "check" then
  if #config.domains == 0 then
    ui.fail("no domains yet", "not_found", "maild init <domain>")
    return
  end
  checkDns()
elseif command then
  ui.fail("unknown command " .. command, "invalid", "Run 'maild --help'.")
else
  if #config.domains == 0 then
    ui.fail("no domains to serve", "not_found", "maild init <domain>")
    return
  end
  local net = require("trunkline.net")
  local log = require("trunkline.log").open(config.log, { maxBytes = 8192 })
  local scheduler = net.scheduler(function(err) log:error(tostring(err)) end)
  local handle, startCode, startMessage = mailserver.start({
    scheduler = scheduler, config = load, log = function(line) log:info(line) end,
    members = require("trunkline.accounts").client("mail"),
  })
  if not handle then
    ui.fail("cannot start: " .. tostring(startMessage), startCode)
    return
  end
  print("maild on port " .. config.port)
  print("Domains: " .. table.concat(config.domains, " "))
  if not net.localAddress() then print("Warning: no address yet. Run 'ip'.") end
  print("Log: " .. config.log)
  print("Hold Ctrl+T to stop.")
  local ok, err = pcall(scheduler.run, scheduler)
  handle.close()
  if not ok and err ~= "Terminated" then ui.fail(tostring(err), nil, "Check " .. config.log) end
end
