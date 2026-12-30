-- membersd: one account for a whole domain (docs/MEMBERS.md).
-- Its modules lie in the folder beside this program.
if shell then package.path = "/" .. fs.combine(shell.getRunningProgram(), "../?.lua") .. ";" .. package.path end
local ui = require("trunkline.ui")
local store = require("trunkline.store")

local argv, flags = ui.args({ ... }, { config = true })
local configPath = flags.config or "/etc/membersd.cfg"
local command = argv[1]

local function usage()
  print("Usage:")
  print("membersd init [domain]")
  print(" use            accounts here")
  print("membersd        run")
  print(" add [name]")
  print(" invite [name]")
  print(" list | people")
  print(" suspend|resume <name>")
  print(" remove <name>")
  print(" passwd <name>")
  print(" roles <name> [role..]")
  print(" code <service>")
  print(" local <service>")
  print(" keys|drop <id>|journal")
  print(" open|confirm on|off")
  print(" secondstep off|mail|phone")
  print(" mount <site dir>")
  print("Services: mail phone")
  print("  chat print web")
end

if flags.help or command == "help" then return usage() end
-- Where this package lies, for the other programs of this computer (trunkline.accounts).
local here = shell and "/" .. fs.combine(shell.getRunningProgram(), "../?.lua") or nil
if command == "use" then
  assert(require("trunkline.accounts").configure("accounts.members", here or "/pkg/members/?.lua"))
  print("This computer's programs now")
  print("use these accounts. Then:")
  print("<program> members join <d> <code>")
  return
end
if not ui.requireNetwork() then return end

local members = require("accounts.members")
local secure = require("trunkline.secure")
local net = require("trunkline.net")

local function failed(code, message, hint)
  ui.fail(tostring(message), code, hint or "Run 'membersd --help'.")
end

local raw, _, broken = store.readTable(configPath, {})
if not raw then return failed("invalid", broken, "Fix or delete " .. configPath) end

local function saveRaw()
  local ok, code, message = store.writeTable(configPath, raw)
  if not ok then failed(code, message) end
  return ok
end

local function askPassword(prompt)
  write((prompt or "Password") .. ": ")
  local first = read("*")
  write("Again: ")
  if read("*") ~= first then
    failed("invalid", "the passwords differ", "Run the command again.")
    return nil
  end
  return ui.fromDisplay(first)
end

local function addMember(db, name, firstPrompt)
  name = name or ui.ask(firstPrompt or "Name (small letters)")
  if name == "" then return end
  local ok, code, message = db:free(name)
  if not ok then return failed(code, message, "Pick another name.") end
  local first = #db:list() == 0
  local display = ui.ask("Shown as", name)
  ---@type string|false
  local number = false
  if ui.confirm("Give a phone number?", true) then number = "" end
  local password = askPassword()
  if not password then return end
  local person
  person, code, message = db:add({ name = name, display = display, number = number, password = password })
  if not person then return failed(code, message) end
  print("Added " .. name .. "@" .. db.config.domain)
  if first then print("This is the owner.") end
  if person.number then print("Phone number: " .. person.number) end
  return person
end

-- A secure webd site of this computer whose name is part of the domain, if there is one.
local function webSite(domain)
  local web = store.readTable("/etc/webd.cfg", {})
  if not web then return nil end
  local site = web.sites and web.sites[domain]
  if type(site) == "table" and site.secure then return domain, site.root or "/www" end
end

local function usesWebd()
  if fs.exists("/etc/webd.cfg") then return true end
  local entry = require("trunkline.service").load()
  return entry and entry.services.webd ~= nil and entry.services.webd.enabled
end

if command == "init" or command == nil or command == "run" or command == "local" then
  require("trunkline.accounts").configure("accounts.members", here or "/pkg/members/?.lua")
end

if command == "init" then
  local registry = require("trunkline.registry")
  local dns = require("trunkline.dns")
  ---@type string?
  local domain = argv[2] or raw.domain or ui.ask("Your domain, like acme.craft")
  domain = dns.parseName(domain or "")
  if not domain or secure.domainOf(domain) ~= domain then
    return failed("invalid", "give a domain like acme.craft")
  end
  local address = net.localAddress()
  if not address then return failed("no_address", "no address yet", "Run netsetup first.") end
  if not registry.loadKey(domain) then
    local done, code, message = registry.register(domain)
    if not done then return failed(code, message, "The key of the domain must be on this computer.") end
    print("Registered " .. domain)
  end
  local info, code, message = registry.info(domain)
  if not info then return failed(code, message) end
  -- A trunkline.app site of the domain keeps its own sign-in: the pages then get a host of their own.
  local _, domainRoot = webSite(domain)
  local own = domainRoot and members.ownSignIn(domainRoot)
  local host = raw.domain == domain and raw.host or (domainRoot and not own and domain) or ("members." .. domain)
  if own and host == domain then host = "members." .. domain end
  if domainRoot and not own and not webSite(host) then host = domain end
  local _, root = webSite(host)
  local records, pointed = {}, false
  for _, rr in ipairs(info.records or {}) do
    records[#records + 1] = rr
    pointed = pointed or (rr.n == host and (rr.t == "A" or rr.t == "CNAME"))
  end
  if not pointed then
    records[#records + 1] = { n = host, t = "A", ttl = 60, a = address }
    local done
    done, code, message = registry.setRecords(domain, records)
    if not done then return failed(code, message) end
    print(host .. " -> " .. address)
  end
  if not secure.loadCert(host) then
    local cert
    cert, code, message = secure.newCert(host)
    if not cert then return failed(code, message) end
  end
  raw.domain, raw.host = domain, host
  if not saveRaw() then return end
  local config, code, message = members.loadConfig(configPath)
  if not config then return failed(code, message, "Fix " .. configPath) end
  if root and not members.ownSignIn(root) then
    local made, why, problem = members.mount(root)
    if made then
      print("Sign-in pages: https://" .. host .. "/account")
      -- A web server reads its applications when it starts.
      local web = require("trunkline.service").status().services.webd
      if web and web.state == "running" and not flags["no-hint"] then
        print("webd is running. To serve them:")
        print("service restart webd")
      end
    else
      failed(why, problem)
    end
  elseif own then
    print("Note: https://" .. domain)
    print("signs members in at its own /signin.")
    print("For /join and /account give webd a")
    print("secure site " .. host .. ",")
    print("then run membersd init again.")
  elseif usesWebd() then
    print("For sign-in pages here, give webd a padlock for")
    print(domain .. ", then run membersd init again.")
  end
  local db = members.open(config)
  if #db:list() == 0 then
    print("First, your own account.")
    addMember(db, nil, "Your name (blank: later)")
  end
  print("Start it with:")
  print(" service enable membersd")
  print("   " .. (shell and "/" .. shell.getRunningProgram() or "membersd"))
  print("Services join with a code:")
  print(" membersd code mail")
  return
end

local config, code, message = members.loadConfig(configPath)
if not config then return failed(code, message, "Run 'membersd init <domain>'.") end
local db = members.open(config)

local function invite(name)
  local text, why, problem = db:invite({ name = name })
  if not text then return failed(why, problem) end
  print("Invitation code: " .. text)
  print("Good once, for 7 days.")
  local link = members.joinLink(config, text)
  if link then
    print("They open:")
    print(link)
    return
  end
  local host = config.host == config.domain and ("members." .. config.domain) or config.host
  print("No page takes it: there is no")
  print("join page on " .. config.host .. ".")
  print("Instead: membersd add <name>")
  print("Or give webd a secure site")
  print(host .. ", then run")
  print("membersd init again.")
end

local function removeMember(name)
  local person, why, problem = db:get(name)
  if not person then return failed(why, problem, "See 'membersd list'.") end
  local keep = ui.confirm("Keep their mail 7 days?", true)
  local ok
  ok, why, problem = db:remove(name, keep and "keep" or "delete")
  if not ok then return failed(why, problem) end
  print("Removed " .. name .. ".")
end

---------------------------------------------------------------------------- the people, full screen
local function people(nextEvent)
  local selected, top, note = 1, 1, nil
  local function ask(work)
    ui.clear()
    local ok, err = pcall(work)
    if not ok then
      if err == "Terminated" then error(err, 0) end
      printError(tostring(err))
    end
    print("Press Enter.")
    read()
  end
  while true do
    local list = db:list()
    local width, height = term.getSize()
    local rows = height - 3
    selected = math.max(1, math.min(selected, #list))
    if selected < top then top = selected end
    if selected >= top + rows then top = selected - rows + 1 end
    ui.clear()
    ui.row(1, "Members of " .. config.domain, colours.black, colours.lightGrey)
    for i = 0, rows - 1 do
      local person = list[top + i]
      if person then
        local state = person.state ~= "active" and person.state or person.roles[1]
        local line = person.name .. (" "):rep(math.max(1, 17 - #person.name)) .. state
        if width >= 40 and person.number then
          line = line .. (" "):rep(math.max(1, 28 - #line)) .. person.number
        end
        local here = top + i == selected
        ui.row(i + 2, line, here and colours.black or colours.white, here and colours.white or colours.black)
      end
    end
    if #list == 0 then ui.row(3, "Nobody yet. Press A.") end
    if note then ui.row(height - 1, note, colours.yellow) end
    ui.row(height, width >= 40 and "A add I invite S suspend D remove R roles Q back"
      or "A I S D R  Q back", colours.black, colours.lightGrey)
    ui.reset()
    local event, key = nextEvent()
    local person = list[selected]
    note = nil
    if event == "key" then
      if key == keys.up then selected = selected - 1
      elseif key == keys.down then selected = selected + 1 end
    elseif event == "char" then
      key = key:lower()
      if key == "q" then
        ui.clear()
        return
      elseif key == "a" then
        ask(function() addMember(db) end)
      elseif key == "i" then
        ask(function() invite() end)
      elseif key == "s" and person then
        local work = person.state == "suspended" and db.resume or db.suspend
        local done, _, problem = work(db, person.name)
        note = done and (person.name .. (done.state == "suspended" and " suspended" or " resumed")) or problem
      elseif key == "d" and person then
        ask(function() removeMember(person.name) end)
      elseif key == "r" and person then
        ask(function()
          print("Roles now: " .. table.concat(person.roles, " "))
          local words = {}
          for word in ui.ask("New (owner staff member ..)"):gmatch("%S+") do words[#words + 1] = word end
          if #words == 0 then return end
          local done, why, problem = db:setRoles(person.name, words)
          if not done then failed(why, problem) else print("Saved.") end
        end)
      end
    end
  end
end

if command == "add" then
  addMember(db, argv[2])
elseif command == "invite" then
  invite(argv[2])
elseif command == "list" then
  local list = db:list()
  if #list == 0 then print("Nobody yet. membersd add") end
  for _, person in ipairs(list) do
    print(person.name .. " " .. table.concat(person.roles, ",")
      .. (person.state ~= "active" and (" " .. person.state) or "")
      .. (person.number and (" " .. person.number) or ""))
  end
elseif command == "people" then
  people(os.pullEvent)
elseif (command == "suspend" or command == "resume") and argv[2] then
  local done, why, problem = db[command](db, argv[2])
  if not done then return failed(why, problem, "See 'membersd list'.") end
  print(argv[2] .. " is " .. done.state .. ".")
  if command == "suspend" then print("Signed out within a minute.") end
elseif command == "remove" and argv[2] then
  removeMember(argv[2])
elseif command == "passwd" and argv[2] then
  local password = askPassword("New password")
  if not password then return end
  local done, why, problem = db:setPassword(argv[2], password, "console")
  if not done then return failed(why, problem) end
  print("New password for " .. argv[2] .. ".")
elseif command == "roles" and argv[2] then
  if not argv[3] then
    local person, why, problem = db:get(argv[2])
    if not person then return failed(why, problem) end
    print(table.concat(person.roles, " "))
    return
  end
  local done, why, problem = db:setRoles(argv[2], { table.unpack(argv, 3) })
  if not done then return failed(why, problem) end
  print("Saved.")
elseif command == "code" and argv[2] then
  local text, why, problem = db:joinCode(argv[2])
  if not text then return failed(why, problem) end
  local programs = { mail = "maild", phone = "<your phone company>", chat = "ircd", print = "printd", web = "webd" }
  print("On the other computer, within")
  print("10 minutes:")
  print(programs[argv[2]] .. " members join " .. config.domain .. " " .. text)
elseif command == "local" and argv[2] then
  local client, why, problem = members.joinLocal(argv[2], config)
  if not client then return failed(why, problem) end
  print("This computer's " .. argv[2] .. " service")
  print("uses the members. Restart it.")
elseif command == "keys" then
  local keys_ = db:keys()
  if not next(keys_) then print("No service has joined.") end
  for id, key in pairs(keys_) do print(id .. " " .. key.service .. " " .. tostring(key.from)) end
elseif command == "drop" and argv[2] then
  local done, why, problem = db:dropKey(argv[2])
  if not done then return failed(why, problem, "See 'membersd keys'.") end
  print("That service may not ask any more.")
elseif command == "open" and (argv[2] == "on" or argv[2] == "off") then
  raw.open = argv[2] == "on"
  if saveRaw() then print(raw.open and "Anyone may make an account." or "By invitation only.") end
elseif (command == "secondstep" and (argv[2] == "off" or argv[2] == "mail" or argv[2] == "phone"))
    or (command == "confirm" and (argv[2] == "on" or argv[2] == "off")) then
  if command == "secondstep" then raw.secondStep = argv[2] else raw.confirm = argv[2] == "on" end
  if not saveRaw() then return end
  print("Saved.")
  -- The codes are sent from this computer, so it needs something to send them with.
  if argv[2] ~= "off" then
    if not require("trunkline.mail").loadAccount() then
      print("Mail codes: run 'mail login'")
      print("on this computer.")
    end
    local own = require("trunkline.phone").load()
    if not (own and own.settings) then
      print("Phone codes: set up 'phone' here.")
    end
  end
elseif command == "journal" then
  for _, line in ipairs(db:history(20)) do
    local at, rest = line:match("^(%d+) (.*)$")
    print(at and (os.date("!%d %b %H:%M", tonumber(at)) .. " " .. rest) or line)
  end
elseif command == "mount" and argv[2] then
  local root = "/" .. shell.resolve(argv[2])
  local made, why, problem = members.mount(root)
  if not made then return failed(why, problem) end
  print("Pages are in " .. root .. "/app.")
  print("Needs https for " .. config.host .. ".")
  print("Restart webd.")
elseif command and command ~= "run" then
  return usage()
else
  local log = require("trunkline.log").open(fs.combine(config.data, "membersd.log"), { maxBytes = 8192 })
  local scheduler = net.scheduler(function(err) log:error(tostring(err)) end)
  local server, why, problem = members.serve(db, scheduler, function(line) log:write(line) end)
  if not server then
    return failed(why, problem, why == "not_found" and ("Run 'cert " .. config.host .. "'.") or nil)
  end
  secure.autoRenew()
  -- Alone on the computer, the sign-in and invitation pages are served here. Beside webd they are mounted there.
  local pages
  if not usesWebd() then
    local handlers = {}
    local http = require("trunkline.http")
    local memberpages = require("accounts.memberpages")
    for _, name in ipairs({ "signin", "join", "account" }) do handlers["/" .. name] = memberpages[name] end
    handlers["/"] = function(_, response) response:redirect("/account") end
    local ok, result = pcall(function()
      local site = http.server({ default = { root = fs.combine(config.data, "www"), host = config.host,
        secure = true, redirect = true, handlers = handlers } })
      return site:start(scheduler)
    end)
    pages = ok and result or nil
  end
  scheduler:spawn(function()
    while true do
      sleep(3600)
      pcall(secure.autoRenew)
    end
  end)
  local function draw()
    local active = 0
    for _, person in ipairs(db:list()) do
      if person.state == "active" then active = active + 1 end
    end
    ui.clear()
    local width, height = term.getSize()
    ui.row(1, "membersd " .. config.domain, colours.black, colours.lightGrey)
    ui.row(3, "Members  " .. active .. " active")
    local count = 0
    for _ in pairs(db:keys()) do count = count + 1 end
    ui.row(4, "Services " .. count .. " joined")
    ui.row(5, "Address  " .. config.host)
    ui.row(6, pages and "Pages    https, here" or "Pages    in webd (mount)")
    ui.row(height, width >= 40 and "P people  Q quit" or "P people Q quit", colours.black, colours.lightGrey)
    ui.reset()
  end
  scheduler:spawn(function()
    draw()
    while true do
      local _, char = os.pullEvent("char")
      char = char:lower()
      if char == "q" then
        scheduler:stop()
        return
      elseif char == "p" then
        people(os.pullEvent)
        draw()
      end
    end
  end)
  local ok, err = pcall(scheduler.run, scheduler)
  server.close()
  if pages then pages.close() end
  ui.clear()
  if not ok and err ~= "Terminated" then return failed(nil, err) end
  print("membersd stopped.")
end
