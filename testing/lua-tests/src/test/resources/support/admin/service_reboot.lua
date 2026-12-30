-- Services on an advanced computer: enabled, rebooted, then managed. Progress is reported to the harness.
assert(trunkline.configure("eth0", { mode = "static", address = SELF .. "/24", gateway = GW_EAST,
  dns = { RESOLVER } }))
local service = require("trunkline.service")

local function state(name)
  local each = service.status().services[name]
  return each and each.state
end

local function listening(port)
  for _, socket in ipairs(trunkline.sockets()) do
    if socket.state == "listening" and socket.localPort == port then return true end
  end
  return false
end

if not fs.exists("/booted") then
  shell.run("webd", "init")
  contains(output("service", "enable", "webd"), "Started in a new tab")
  waitUntil("webd to run", function() return state("webd") == "running" and listening(80) end)
  local h = fs.open("/booted", "w")
  h.write("1")
  h.close()
  os.reboot()
end

local cases = {}
local function case(name, body)
  local ok, err = pcall(body)
  cases[#cases + 1] = name
  harness.put(("case%03d"):format(#cases), name)
  if not ok then harness.put(("fail%03d"):format(#cases), tostring(err)) end
end

case("enabled services run again after a reboot, with no startup file of the user's touched", function()
  waitUntil("webd to run", function() return state("webd") == "running" and listening(80) end)
  eq(fs.exists("/startup"), false)
  contains(output("service", "status"), "webd: running")
end)

case("stop, start and restart", function()
  contains(output("service", "stop", "webd"), "OK")
  waitUntil("webd to stop", function() return state("webd") == "stopped" and not listening(80) end)
  contains(output("service", "start", "webd"), "OK")
  waitUntil("webd to start", function() return state("webd") == "running" and listening(80) end)
  contains(output("service", "restart", "webd"), "OK")
  sleep(2)
  waitUntil("webd after restart", function() return state("webd") == "running" and listening(80) end)
  local _, starts = output("service", "logs", "webd", "50"):gsub("starting webd", "")
  truthy(starts >= 3, "starts: " .. starts)
end)

case("a failing service is restarted with growing delays and leaves no socket behind", function()
  local h = fs.open("/crash.lua", "w")
  h.write('assert(trunkline.listen(1234)) sleep(0.5) error("deliberate crash")')
  h.close()
  contains(output("service", "enable", "crash", "/crash.lua"), "Enabled")
  waitUntil("two restarts", function()
    local each = service.status().services.crash
    return each and each.restarts >= 3
  end)
  local log = output("service", "logs", "crash", "60")
  contains(log, "deliberate crash")
  contains(log, "restarting in 1s")
  contains(log, "restarting in 2s")
  contains(log, "restarting in 4s")
  truthy(not log:find("in_use", 1, true), log)
  contains(output("service", "disable", "crash"), "OK")
  waitUntil("crash to go", function() return state("crash") == nil and not listening(1234) end)
  truthy(listening(80), "webd was disturbed")
end)

case("unknown programs are refused and disabling stops the service", function()
  contains(output("service", "enable", "nothing"), "no program")
  contains(output("service", "disable", "webd"), "OK")
  waitUntil("webd to go", function() return not listening(80) end)
  contains(output("service", "status"), "webd: disabled")
end)
