-- searchd: a search engine for the sites you choose.
-- Its modules lie in the folder beside this program.
if shell then package.path = "/" .. fs.combine(shell.getRunningProgram(), "../?.lua") .. ";" .. package.path end
local ui = require("trunkline.ui")

local argv, flags = ui.args({ ... })
local command, target = argv[1] or "run", argv[2]

local function usage()
  print("Usage: searchd [cmd]")
  print(" init")
  print(" run")
  print(" add <site>")
  print(" remove <site>")
  print(" list")
  print(" approve <site>")
  print(" find <words>")
end

if flags.help or command == "help" then return usage() end

local searchd = require("searching.searchd")
local config, code, message = searchd.config()
if not config then return ui.fail(tostring(message), code, "Fix or delete " .. searchd.CONFIG) end

local function save() assert(searchd.saveConfig(config)) end

if command == "init" then
  print("A search engine reads the")
  print("sites you list.")
  local default = config.host
  ---@type string?
  local host = ui.ask("Its name (domain)", default)
  host = searchd.host(host)
  if not host then return ui.fail("that is not a name", "invalid", "Like find.craft (see 'help domain').") end
  config.host = host
  config.title = ui.ask("Title", config.title or "Search")
  config.open = ui.confirm("Let anyone add sites", config.open)
  local first = ui.ask("Sites to read (spaces)", table.concat(config.sites, " "))
  for name in first:gmatch("%S+") do searchd.add(config, name) end
  save()
  print("Next: cert " .. host .. " (padlock),")
  print("then 'searchd'.")
  print("Keep it on: service enable")
  print(" searchd /" .. shell.getRunningProgram())
  return
end

if command == "add" or command == "approve" then
  local host
  host, code, message = searchd.add(config, target or "")
  if not host then return ui.fail(tostring(message), code, "Like 'searchd add acme.craft'.") end
  save()
  print("Added " .. host .. ".")
  return
end

if command == "remove" or command == "refuse" then
  if not target or not searchd.removeSite(config, target:lower()) then
    return ui.fail("not on the list", "not_found", "Run 'searchd list'.")
  end
  save()
  print("Removed " .. target .. ".")
  return
end

if command == "list" then
  local index = searchd.index()
  if #config.sites == 0 then print("No sites. 'searchd add x'") end
  for _, host in ipairs(config.sites) do
    print(host .. ": " .. (index.sites[host] and (#index.sites[host].pages .. " pages") or "not read yet"))
  end
  for _, host in ipairs(config.pending) do
    ui.print(host .. " waits: approve?", colours.orange)
  end
  return
end

if command == "find" then
  local found = searchd.search(searchd.index(), table.concat(argv, " ", 2))
  if #found == 0 then print("Nothing found.") end
  for i = 1, math.min(8, #found) do print((found[i].page.url:gsub("^%a+://", ""))) end
  return
end

if command ~= "run" then return usage() end
if not ui.requireNetwork() then return end

local http = require("trunkline.http")
local net = require("trunkline.net")
local secure = require("trunkline.secure")
local state = { index = searchd.index(), config = config }
fs.makeDir("/srv/searchd/www")
local padlock = config.host and secure.loadCert(config.host) and true or false
local made, server = pcall(http.server, {
  port = config.port,
  default = { root = "/srv/searchd/www", handlers = searchd.handlers(state), secure = padlock,
    redirect = padlock, host = config.host },
})
if not made then return ui.fail(tostring(server), "invalid", "Fix " .. searchd.CONFIG) end
local scheduler = net.scheduler(function(err) printError(tostring(err)) end)
local handle
handle, code, message = server:start(scheduler)
if not handle then return ui.fail("cannot listen: " .. tostring(message), code) end
secure.autoRenew()
scheduler:spawn(function() searchd.work(state, print) end)
scheduler:spawn(function()
  while true do
    sleep(3600)
    pcall(secure.autoRenew)
  end
end)
print("Search engine running" .. (config.host and (": " .. (padlock and "https://" or "") .. config.host) or ""))
if #config.sites == 0 then print("Add sites: searchd add x.craft") end
print("Hold Ctrl+T to stop.")
local ok, err = pcall(scheduler.run, scheduler)
handle.close()
if not ok and err ~= "Terminated" then ui.fail(tostring(err)) end
