-- printd: print server for the CC printers on this computer. Settings in /etc/printd.cfg, the queue in
-- /srv/printd.
-- Its modules lie in the folder beside this program.
if shell then package.path = "/" .. fs.combine(shell.getRunningProgram(), "../?.lua") .. ";" .. package.path end
local ui = require("trunkline.ui")
local store = require("trunkline.store")

local argv, flags = ui.args({ ... }, { config = true, data = true })
local configPath = flags.config or "/etc/printd.cfg"
local dataDir = flags.data or "/srv/printd"

local usage = {
  "printd              run",
  "printd name <words>",
  "printd allow <net..>",
  "  e.g. 10.0.1.0/24",
  "printd allow local|all|",
  "  accounts",
  "printd adduser <name>",
  "printd deluser <name>",
  "printd domain <domain>",
  "printd price <n>|off",
  "printd jobs",
  "printd release <id>",
  "printd cancel <id>",
  "printd receipts",
  "printd list",
  "printd members join <d> <code>",
}

if flags.help then
  textutils.pagedPrint(table.concat(usage, "\n"))
  return
end

if not ui.requireNetwork() then return end
if argv[1] == "members" then
  require("trunkline.accounts").command("print", "printd", argv)
  return
end
local printserver = require("printing.server")

local function load()
  local data = store.read(configPath)
  if not data then return printserver.normalise({}), "" end
  local config, message = printserver.normalise(textutils.unserialise(data))
  if not config then return nil, data, message end
  return config, data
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

-- One settings command. Returns the lines to show, or nil, message; second value true when nothing changed.
local function administer(config, args)
  local command, value = args[1], args[2]
  if command == "name" then
    config.name = table.concat(args, " ", 2)
    return { "Name: " .. config.name }
  elseif command == "allow" then
    if value == "all" then config.access = "open"
    elseif value == "accounts" then config.access = "accounts"
    elseif value == "local" then config.access, config.networks = "networks", {}
    elseif value then
      config.access, config.networks = "networks", {}
      for i = 2, #args do config.networks[#config.networks + 1] = args[i] end
    else
      return nil, "say: printd allow local|all|accounts|<network..>"
    end
    return { "Access: " .. config.access .. " " .. table.concat(config.networks, " ") }
  elseif command == "adduser" then
    if not value or #value > 32 or not value:match("^[%w_%-%.]+$") then return nil, "a name of letters and digits" end
    local password = askPassword("Password for " .. value .. ": ")
    if not password or #password < 4 or #password > 128 then return nil, "use a password of 4..128 characters" end
    local record, _, message = require("trunkline.auth").register(password)
    if not record then return nil, tostring(message) end
    -- A new password keeps the account's id. A name added anew gets one now, so that what belonged to an earlier
    -- holder never passes to it, also when printd was not running between the removal and this.
    local old = config.accounts[value]
    if old then record.uid = old.uid else record.uid = require("trunkline.id").new() end
    config.accounts[value] = record
    return { "Account " .. value .. " saved" }
  elseif command == "deluser" then
    if not config.accounts[value or ""] then return nil, "no such account" end
    config.accounts[value] = nil
    return { "Removed " .. value, "Their waiting jobs fail." }
  elseif command == "domain" then
    config.domain = (value or ""):lower()
    return { "Domain: " .. config.domain }
  elseif command == "price" then
    config.price = value == "off" and 0 or tonumber(value)
    if not config.price then return nil, "say: printd price <number>|off" end
    if config.price > 0 then
      return { config.price .. " per page; jobs wait for printd release <id>" }
    end
    return { "Printing is free" }
  elseif command == "jobs" then
    local lines = {}
    local dir = fs.combine(dataDir, "jobs")
    for _, name in ipairs(fs.isDir(dir) and fs.list(dir) or {}) do
      local job = name:match("^%x+$") and store.readTable(fs.combine(dir, name))
      if job then
        lines[#lines + 1] = name .. " " .. tostring(job.state) .. (job.awaitPayment and " (unpaid) " or " ")
          .. tostring(job.account or job.address) .. " " .. tostring(job.title)
      end
    end
    if #lines == 0 then lines = { "Nothing waiting." } end
    return lines, true
  elseif command == "release" or command == "cancel" then
    if not value or not fs.exists(fs.combine(dataDir, "jobs", value)) then return nil, "no such job" end
    local ok, _, message = printserver.command(dataDir, command, value)
    if not ok then return nil, message end
    return { "Asked the print server to " .. command .. " " .. value }, true
  elseif command == "receipts" then
    local lines = {}
    local list = store.readTable(fs.combine(dataDir, "receipts"), {}) or {}
    for i = #list, 1, -1 do
      local r = list[i]
      lines[#lines + 1] = r.id .. " " .. r.state .. " " .. r.printed .. "/" .. r.pages
        .. " " .. tostring(r.account or r.address)
        .. (r.price and (" charged " .. r.charged) or "") .. (r.unsure and " (a page unsure)" or "")
    end
    if #lines == 0 then lines = { "No receipts yet." } end
    return lines, true
  elseif command == "list" then
    local lines = { "Name: " .. config.name, "Access: " .. config.access .. " " .. table.concat(config.networks, " "),
      "Price: " .. (config.price > 0 and (config.price .. " a page, released by hand") or "free") }
    for name in pairs(config.accounts) do lines[#lines + 1] = "account " .. name end
    return lines, true
  end
  return nil, "unknown command " .. tostring(command)
end

local command = argv[1]
if command then
  local config, _, problem = load()
  if not config then return ui.fail(configPath .. ": " .. tostring(problem), "invalid", "Fix or delete it.") end
  local lines, unchanged = administer(config, argv)
  if not lines then return ui.fail(tostring(unchanged), "invalid", "printd --help") end
  if not unchanged then
    local ok, message = printserver.normalise(config)
    if not ok then return ui.fail(tostring(message), "invalid", "printd --help") end
    local written, code, why = store.writeTable(configPath, config)
    if not written then return ui.fail("cannot write " .. configPath .. ": " .. tostring(why), code) end
  end
  textutils.pagedPrint(table.concat(lines, "\n"))
  return
end

local config, loaded, problem = load()
if not config then return ui.fail(configPath .. ": " .. tostring(problem), "invalid", "Fix or delete " .. configPath) end

local net = require("trunkline.net")

local events
do
  local ok, module = pcall(require, "trunkline.events")
  if ok and module.open then events = module.open({ dir = "/srv/events" }) end
end

local server, code, message = printserver.new(config, {
  data = dataDir, events = events,
  members = require("trunkline.accounts").client("print") })
if not server then return ui.fail("cannot start: " .. tostring(message), code, "Check " .. configPath) end

local notice, shown, handle

local function draw()
  local width, height = term.getSize()
  local address = net.localAddress()
  local supplies = server.supplies
  local rows = {}
  for _, job in ipairs(server:queue()) do
    if #rows >= height - 6 then break end
    local state = job.reason or job.state
    if job.awaitPayment then state = "unpaid " .. job.id end
    rows[#rows + 1] = ui.clip(job.title, math.max(8, width - #state - 1)) .. " " .. state
  end
  local paper = supplies.printers == 0 and "No printer attached!"
    or ("Paper " .. supplies.paper .. "  Ink " .. supplies.ink)
  -- Only draw when something differs.
  local now = table.concat({ config.name, tostring(address), paper, tostring(notice), width, height,
    table.concat(rows, "\n") }, "\n")
  if now == shown then return end
  shown = now
  ui.clear()
  ui.row(1, "printd " .. server.config.name, colours.black, colours.lightGrey)
  ui.row(2, address and ("Address " .. address .. ":" .. config.port) or "No address! Run 'ip'.",
    address and colours.lime or colours.red)
  ui.row(3, paper)
  for i, row in ipairs(rows) do ui.row(4 + i, row) end
  if #rows == 0 then ui.row(5, "Nothing waiting.") end
  if notice then ui.row(height - 1, notice, colours.yellow) end
  ui.row(height, "Q quit", colours.black, colours.lightGrey)
  ui.reset()
end

handle, code, message = printserver.serve(server, {
  tick = function()
    local data = store.read(configPath) or ""
    if data == loaded then return end
    loaded = data
    local fresh, _, why = load()
    -- A port needs a restart to take full effect.
    if fresh then server:apply(fresh) else notice = "Bad settings; kept old: " .. tostring(why) end
  end,
  drawn = draw,
})
if not handle then
  return ui.fail("cannot use port " .. config.port .. ": " .. tostring(message), code, "Stop the other printd.")
end

if events then
  handle.scheduler:spawn(function()
    while true do
      os.sleep(5)
      local ok, err = pcall(events.deliver, events)
      if not ok and err == "Terminated" then error(err, 0) end
    end
  end)
end

handle.scheduler:spawn(function()
  while true do
    local _, char = os.pullEvent("char")
    if char:lower() == "q" then
      handle.scheduler:stop()
      return
    end
  end
end)

draw()
local ok, err = pcall(handle.run)
handle.close()
ui.clear()
if not ok and err ~= "Terminated" then return ui.fail(tostring(err), nil, "Check " .. dataDir .. "/printd.log") end
print("printd stopped.")
