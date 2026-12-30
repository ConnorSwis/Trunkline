-- Help, tab completion and the service list, on a computer without a network.
local service = require("trunkline.service")

local function screenOf(...)
  local old = term.current()
  local win = window.create(old, 1, 1, 26, 100, false)
  term.redirect(win)
  shell.run(...)
  term.redirect(old)
  local lines = {}
  for y = 1, 100 do
    local line = win.getLine(y):gsub("%s+$", "")
    if line ~= "" then lines[#lines + 1] = line end
  end
  return table.concat(lines, "\n")
end

test("the help index lists programs and explains them", function()
  local text = screenOf("trunkline")
  truthy(text:find("netsetup", 1, true) and text:find("trunkline <name>", 1, true), text)
  truthy(screenOf("trunkline", "trunkline.net"):find("require", 1, true), "a module's help")
  truthy(screenOf("trunkline", "nothing"):find("no help for", 1, true))
  for _, topic in ipairs({ "trunkline", "netsetup", "diagnose", "service", "browser", "webd", "dnsd" }) do
    truthy(fs.exists("rom/help/" .. topic .. ".txt"), topic)
  end
end)

local function complete(line)
  local out = {}
  for _, ending in ipairs(shell.complete(line) or {}) do out[ending] = true end
  return out
end

test("programs complete their arguments", function()
  truthy(complete("service re")["start "], "subcommand")
  truthy(complete("service enable we")["bd "] or complete("service enable we")["bd"], "service name")
  truthy(complete("trunkline diagn")["ose "] or complete("trunkline diagn")["ose"], "help topic")
  truthy(complete("dnsd dele")["gate "], "dnsd command")
end)

test("services are listed, changed and validated", function()
  eq(service.anyEnabled(), false)
  eq(service.enable("bot", "/bot.lua", { "7000" }), true)
  eq(service.load().services.bot.args[1], "7000")
  eq(service.anyEnabled(), true)
  eq(service.restart("bot"), true)
  eq(service.load().services.bot.generation, 1)
  eq(service.disable("bot"), true)
  eq(select(2, service.start("bot")), "invalid")
  eq(select(2, service.stop("nothing")), "not_found")
  eq(select(2, service.enable("../x")), "invalid")
  eq(service.status().alive, false)
end)

test("the startup file is only removed when it is ours", function()
  eq(service.installStartup(), true)
  truthy(fs.exists(service.STARTUP))
  service.removeStartup()
  truthy(not fs.exists(service.STARTUP))
  local h = fs.open(service.STARTUP, "w")
  h.write("-- mine")
  h.close()
  service.removeStartup()
  truthy(fs.exists(service.STARTUP))
  fs.delete("/startup")
end)

test("every program and module has a short help page", function()
  local missing, long = {}, {}
  local function check(topic)
    local path = "rom/help/" .. topic .. ".txt"
    if not fs.exists(path) then missing[#missing + 1] = topic return end
    local handle = fs.open(path, "r")
    local text = handle.readAll()
    handle.close()
    if #text > 2500 then long[#long + 1] = topic end
  end
  -- The mod's programs; rom/programs also holds CC's own and, here, the examples.
  for _, name in ipairs({ "browser", "cert", "certd", "diagnose", "dnsd", "domain", "eventd", "ip", "line", "lpr",
      "mail", "netsetup", "netstat", "nslookup", "phone", "ping", "pkg", "route", "service", "sim", "site",
      "traceroute", "trunkline", "webd" }) do
    truthy(fs.exists("rom/programs/" .. name .. ".lua"), name)
    check(name)
  end
  for _, file in ipairs(fs.list("rom/modules/main/trunkline")) do
    local name = file:match("^(.*)%.lua$")
    if name then check("trunkline." .. name) end
  end
  eq(table.concat(missing, " "), "")
  eq(table.concat(long, " "), "")
end)

test("no service is said as such, not as a fault of this computer's network", function()
  eq(require("trunkline.ui").hint("restricted"), "This line has no service from its provider. Ask the provider.")
end)
