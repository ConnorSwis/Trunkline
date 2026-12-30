-- desk: the owner's desk. Every service of this computer on one screen, and on https pages (docs/DESK.md).
-- Its own modules lie beside it; others come from installed packages.
package.path = "/pkg/members/?.lua;/pkg/mail/?.lua;/pkg/print/?.lua;" .. package.path
if shell then package.path = "/" .. fs.combine(shell.getRunningProgram(), "../?.lua") .. ";" .. package.path end
local ui = require("trunkline.ui")
local store = require("trunkline.store")

local argv, flags = ui.args({ ... })
local command = argv[1]

local function usage()
  print("Usage:")
  print(" desk       open desk")
  print(" desk init  set up pages")
  print(" desk on|off  web access")
  print(" desk approvals on|off")
  print(" desk owner <name>")
  print(" desk code  add computer")
  print(" desk computers")
  print(" desk drop <id>")
  print(" desk journal")
  print(" desk router <password>")
  print(" desk mount <site dir>")
  print("On another computer:")
  print(" desk join <host> <code>")
  print(" desk agent")
  print(" desk leave")
end

if flags.help or command == "help" then return usage() end
if not ui.requireNetwork() then return end

local desk = require("ownerdesk.desk")
local remote = require("ownerdesk.deskremote")

local function failed(message, code, hint) ui.fail(tostring(message), code, hint or "Run 'desk --help'.") end

local config, _, broken = desk.config()
if not config then return failed(broken, "invalid", "Fix or delete " .. desk.CONFIG) end

local function save(changes)
  local ok, code, message = desk.saveConfig(changes)
  if not ok then failed(message, code) return false end
  config = desk.config()
  return true
end

local function localOwner(name)
  local users = require("trunkline.web").users(fs.combine(config.data, "users"))
  name = (name or ui.ask("Desk username", "owner")):lower()
  if users:exists(name) then
    print(name .. " already exists.")
    return true
  end
  write("New password: ")
  local first = read("*")
  write("Again: ")
  if read("*") ~= first then return failed("passwords don't match", "invalid", "Run it again.") end
  local ok, code, message = users:register(name, ui.fromDisplay(first))
  if not ok then return failed(message, code) end
  desk.journal(config, "console", "made the desk account " .. name)
  print("Sign in as " .. name .. ".")
  return true
end

local function mount(root)
  local made, code, message = require("ownerdesk.deskpages").mount(root)
  if not made then return failed(message, code) end
  return true
end

-- A trunkline.app site keeps its own sign-in: the desk's pages cannot go into it.
local function ownSignIn(site)
  return type(site) == "table" and require("accounts.members").ownSignIn(site.root or "/www")
end

-- The host of a secure site webd already serves, and its folder; not of a site which signs people in itself.
local function secureSite(web)
  local hosts = {}
  for host, site in pairs(web.sites or {}) do
    if type(site) == "table" and site.secure and not ownSignIn(site) then hosts[#hosts + 1] = host end
  end
  table.sort(hosts)
  if hosts[1] then return hosts[1], web.sites[hosts[1]].root or "/www" end
  local default = web.default
  if type(default) == "table" and default.secure and default.host and not ownSignIn(default) then return default.host, default.root or "/www" end
end

local function init()
  local members = require("accounts.members")
  local secure = require("trunkline.secure")
  local registry = require("trunkline.registry")
  local net = require("trunkline.net")
  local dns = require("trunkline.dns")
  local web, _, problem = store.readTable("/etc/webd.cfg", {})
  if not web then return failed(problem, "invalid", "Fix /etc/webd.cfg") end
  local here = members.loadConfig()
  local host, root = secureSite(web)
  if not host then
    local theirs = here and web.sites and ownSignIn(web.sites[here.host])
    host = argv[2] or here and not theirs and here.host or ui.ask("Desk domain, e.g. desk.acme.craft")
    host = dns.parseName(host or "")
    local domain = host and secure.domainOf(host)
    if not domain then return failed("give a name like desk.acme.craft", "invalid") end
    if ownSignIn(web.sites and web.sites[host]) then
      print("Note: " .. host .. " signs members")
      print("in itself. The desk's pages need a")
      print("site of their own, such as")
      print("desk." .. domain .. ": desk init desk." .. domain)
      return
    end
    local address = net.localAddress()
    if not address then return failed("no address yet", "no_address", "Run netsetup first.") end
    if not registry.loadKey(domain) then
      local done, code, message = registry.register(domain)
      if not done then return failed(message, code, "The key of the domain must be on this computer.") end
      print("Registered " .. domain)
    end
    local info, code, message = registry.info(domain)
    if not info then return failed(message, code) end
    local records, pointed = {}, false
    for _, record in ipairs(info.records or {}) do
      records[#records + 1] = record
      pointed = pointed or (record.n == host and (record.t == "A" or record.t == "CNAME"))
    end
    if not pointed then
      records[#records + 1] = { n = host, t = "A", ttl = 60, a = address }
      local done, why, text = registry.setRecords(domain, records)
      if not done then return failed(text, why) end
      print(host .. " -> " .. address)
    end
    ---@cast host string
    if not secure.loadCert(host) then
      local cert, why, text = secure.newCert(host)
      if not cert then return failed(text, why) end
    end
    root = "/srv/desk/www"
    web.port = web.port or 80
    web.sites = web.sites or {}
    web.sites[host] = { root = root, secure = true, redirect = true }
    if not fs.exists(root) then fs.makeDir(root) end
    local ok, why, text = store.writeTable("/etc/webd.cfg", web)
    if not ok then return failed(text, why) end
  end
  if here and here.host == host then
    local made, why, text = members.mount(root)
    if not made then return failed(text, why) end
  end
  if not mount(root) then return end
  if not here and not members.client("web") then
    print("Create your desk account.")
    if not localOwner() then return end
  else
    print("Owners and staff can sign in.")
  end
  if ui.confirm("Manage from other computers and phones?", true) then
    if not save({ remote = true }) then return end
    desk.journal(config, "console", "managing from elsewhere on")
  end
  print("Desk: https://" .. host .. "/desk")
  print("Serve it with:")
  print(" service enable webd")
  print(" service restart webd")
end

---------------------------------------------------------------------------- the full-screen desk
-- A list to pick from: arrows and Enter, a click, or Q to go back. Entries without pick are only text.
local function picker(title, entries, note)
  local first = 1
  for i, entry in ipairs(entries) do
    if entry.pick then first = i break end
  end
  local selected, top = first, 1
  local function step(by)
    local at = selected + by
    while entries[at] and not entries[at].pick do at = at + by end
    if entries[at] then
      selected = at
    else
      top = math.max(1, math.min(#entries, top + by))
    end
  end
  while true do
    local width, height = term.getSize()
    local rows = height - 2 - (note and 1 or 0)
    if selected < top then top = selected end
    if selected >= top + rows then top = selected - rows + 1 end
    ui.clear()
    ui.row(1, title, colours.black, colours.lightGrey)
    if note then ui.row(2, ui.clip(note, width), colours.yellow) end
    local offset = note and 2 or 1
    for i = 0, rows - 1 do
      local entry = entries[top + i]
      if entry then
        local here = top + i == selected and entry.pick
        ui.row(offset + 1 + i, ui.clip(entry.text, width), here and colours.black or entry.colour or colours.white,
          here and colours.white or colours.black)
      end
    end
    ui.row(height, width >= 40 and "Arrows move, Enter opens, Q back" or "Enter open  Q back",
      colours.black, colours.lightGrey)
    ui.reset()
    local event, a, _, y = os.pullEvent()
    if event == "key" then
      if a == keys.up then step(-1)
      elseif a == keys.down then step(1)
      elseif a == keys.enter or a == keys.numPadEnter then
        if entries[selected] and entries[selected].pick then
          -- The Enter must not reach whatever is asked next.
          os.sleep(0)
          return entries[selected].pick
        end
      end
    elseif event == "mouse_click" then
      local at = top + y - offset - 1
      if y > offset and y < height and entries[at] and entries[at].pick then return entries[at].pick end
    elseif event == "mouse_scroll" then
      step(a)
    elseif event == "char" and a:lower() == "q" then
      ui.clear()
      return nil
    end
  end
end

-- Ask an action's fields and run it. Returns what to say.
local function run(open, id, name, action, row)
  ui.clear()
  ui.print(action.label or name, colours.yellow)
  if row then print(row) end
  local form = {}
  for _, field in ipairs(action.fields or {}) do
    local label = field.label or field.name
    if field.type == "select" then
      local default = 1
      for i, option in ipairs(field.options or {}) do
        if option == field.value then default = i end
      end
      form[field.name] = field.options[ui.choose(label, field.options, default)]
    elseif field.type == "password" then
      write(label .. ": ")
      form[field.name] = ui.fromDisplay(read("*") or "")
    else
      form[field.name] = ui.ask(label, field.value)
    end
  end
  if action.confirm and not ui.confirm(action.confirm, false) then return "Not done." end
  local done, _, problem = open:perform(id, name, form, { role = "owner", row = row })
  return done or problem
end

local function section(id)
  local note
  while true do
    local open = desk.open({ config = config })
    local view, _, problem = open:view(id, { role = "owner" })
    if not view then return problem end
    local found = open:get(id, "owner")
    local entries = {}
    local function add(text, pick, colour) entries[#entries + 1] = { text = text, pick = pick, colour = colour } end
    for _, figure in ipairs(view.figures) do add(figure.label .. ": " .. figure.value) end
    for _, text in ipairs(view.notes) do add(text, nil, colours.lightGrey) end
    for _, list in ipairs(view.lists) do
      if list.title then add(list.title, nil, colours.yellow) end
      if #list.rows == 0 and list.empty then add(" " .. list.empty, nil, colours.lightGrey) end
      for _, row in ipairs(list.rows) do
        add(" " .. row.text, #row.actions > 0 and { row = row } or nil)
        if row.note then add("   " .. row.note, nil, colours.lightGrey) end
      end
      for _, name in ipairs(list.actions) do
        add(" + " .. (found.actions[name].label or name), { action = name }, colours.lime)
      end
    end
    if note then
      ui.clear()
      print(note)
      write("Press Enter.")
      read()
      note = nil
    end
    local choice = picker(found.title, entries)
    if not choice then return end
    if choice.action then
      note = run(open, id, choice.action, found.actions[choice.action])
    else
      local row, options = choice.row, {}
      for _, name in ipairs(row.actions) do
        options[#options + 1] = { text = found.actions[name].label or name, pick = name }
      end
      local name = picker(row.text, options, row.note)
      if name then note = run(open, id, name, found.actions[name], row.id) end
    end
  end
end

local function main()
  local note
  while true do
    local open = desk.open({ config = config })
    local entries = {}
    for _, each in ipairs(open:list("owner")) do entries[#entries + 1] = { text = each.title, pick = each.id } end
    if #entries == 0 then
      entries[1] = { text = "No services configured.", colour = colours.lightGrey }
      entries[2] = { text = "Start with netsetup.", colour = colours.lightGrey }
    end
    entries[#entries + 1] = { text = "Activity", pick = "/journal", colour = colours.lightBlue }
    for _, problem in ipairs(open.problems) do entries[#entries + 1] = { text = problem, colour = colours.red } end
    local choice = picker("Desk", entries, note or (config.remote and "Also on https pages" or nil))
    note = nil
    if not choice then return end
    if choice == "/journal" then
      local lines = {}
      for _, entry in ipairs(desk.history(config, 40)) do
        lines[#lines + 1] = { text = (entry.at and os.date("!%H:%M ", entry.at) or "") .. entry.line, pick = true }
      end
      if #lines == 0 then lines[1] = { text = "Nothing yet." } end
      picker("Activity", lines)
    else
      note = section(choice)
    end
  end
end

if not command then
  local ok, problem = pcall(main)
  ui.clear()
  if not ok and problem ~= "Terminated" then return failed(problem) end
elseif command == "init" then
  init()
elseif command == "on" or command == "off" then
  if save({ remote = command == "on" }) then
    desk.journal(config, "console", "managing from elsewhere " .. command)
    print(command == "on" and "Owners and staff can sign in over HTTPS." or "Remote access disabled.")
    if command == "on" and not fs.exists("/etc/webd.cfg") then print("Set up the pages: desk init") end
  end
elseif command == "approvals" and (argv[2] == "on" or argv[2] == "off") then
  if save({ approvals = argv[2] == "on" }) then
    desk.journal(config, "console", "phone confirming " .. argv[2])
    if argv[2] == "on" then
      -- The pages in use get the files a phone needs.
      local _, root = secureSite(store.readTable("/etc/webd.cfg", {}) or {})
      if root and fs.exists(fs.combine(root, "app/desk.lua")) then mount(root) end
      print("Dangerous actions from afar are now")
      print("confirmed on your phone: open the")
      print("desk app there.")
    else
      print("Phone confirming is off.")
    end
  end
elseif command == "owner" then
  localOwner(argv[2])
elseif command == "code" then
  local code, why, message = remote.code(config, "console")
  if not code then return failed(message, why) end
  print("On the other computer, within")
  print("10 minutes:")
  print("desk join <this desk's host> " .. code)
elseif command == "computers" then
  local list = remote.computers(config)
  if not next(list) then print("No other computers. desk code") end
  for id, computer in pairs(list) do print(id .. " " .. computer.name) end
elseif command == "drop" and argv[2] then
  local ok, why, message = remote.drop(config, argv[2], "console")
  if not ok then return failed(message, why, "See 'desk computers'.") end
  print("Removed.")
elseif command == "journal" then
  local entries = desk.history(config, 20)
  if #entries == 0 then print("Nothing yet.") end
  for _, entry in ipairs(entries) do
    print((entry.at and os.date("!%d %b %H:%M ", entry.at) or "") .. entry.line)
  end
elseif command == "router" and argv[2] then
  if save({ routerPassword = argv[2] }) then print("Saved for the Plans section.") end
elseif command == "mount" and argv[2] then
  local root = "/" .. shell.resolve(argv[2])
  if mount(root) then
    print("Desk pages are in " .. root .. "/app.")
    print("The site needs https. Restart webd,")
    print("then: desk on")
  end
elseif command == "join" and argv[2] and argv[3] then
  local ok, why, message = remote.join(argv[2], table.concat(argv, "", 3))
  if not ok then return failed(message, why, "Ask for a new code: desk code") end
  print("Joined the desk. Keep this running:")
  print(" service enable desk")
  print("  /" .. shell.getRunningProgram() .. " agent")
  print("or just: desk agent")
elseif command == "agent" then
  if not remote.settings() then return failed("not joined to a desk", "not_found", "desk join <host> <code>") end
  print("Offering this computer's services to")
  print("the desk. Hold Ctrl+T to stop.")
  remote.watch(print)
elseif command == "leave" then
  remote.leave()
  print("Left the desk.")
else
  usage()
end
