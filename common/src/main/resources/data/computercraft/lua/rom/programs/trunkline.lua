-- trunkline: the index of Trunkline's programs and help.
local ui = require("trunkline.ui")

local argv = ui.args({ ... })

local programs = {
  { "netsetup", "set up this computer" },
  { "diagnose", "say what is wrong" },
  { "browser", "visit websites" },
  { "webd", "web server" },
  { "site", "make a website" },
  { "pkg", "manage packages" },
  { "service", "run at startup" },
  { "domain", "manage domains" },
  { "dnsd", "name server" },
  { "mail", "account for codes" },
  { "phone", "phone" },
  { "line", "your line and provider" },
  { "eventd", "pass events on" },
  { "lpr", "print a file" },
  { "ip", "addresses" },
  { "ping", "test a connection" },
  { "traceroute", "trace a route" },
  { "nslookup", "look up names" },
  { "route", "routing table" },
  { "netstat", "open sockets" },
}

-- What installed packages add.
for _, entry in ipairs(require("trunkline.packages").programs()) do programs[#programs + 1] = entry end

local topic = argv[1]
if topic and topic ~= "all" and topic ~= "help" and topic ~= "--help" then
  local path = "rom/help/" .. topic .. ".txt"
  local name = path:match("^rom/help/[%w_%-%.]+%.txt$") and fs.exists(path)
  if name then
    local handle = fs.open(path, "r")
    local text = handle.readAll()
    handle.close()
    textutils.pagedPrint(text)
  elseif shell.resolveProgram(topic) then
    shell.run(topic, "--help")
  else
    ui.fail("no help for " .. topic, "not_found", "Run 'trunkline' for the list.")
  end
  return
end

ui.print("Trunkline", colours.yellow)
-- The few commands which matter; "trunkline all" has the rest.
local main = { netsetup = true, webd = true, site = true, browser = true, phone = true, diagnose = true }
local lines = {}
for _, entry in ipairs(programs) do
  if (topic == "all" or main[entry[1]]) and shell.resolveProgram(entry[1]) then
    lines[#lines + 1] = ("%-10s %s"):format(entry[1]:sub(1, 10), entry[2])
  end
end
textutils.pagedPrint(table.concat(lines, "\n"))
if topic ~= "all" then print("trunkline all     programs") end
print("trunkline <name>  help")
