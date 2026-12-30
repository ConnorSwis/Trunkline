-- Startup program of every computer of the load test (scripts/load). /role.json says what this one is: "web" serves
-- a page and echoes datagrams, "exchange" runs examples/exchange, "client" opens pages of the web servers. /go.json
-- is rewritten by the harness at each phase: how often a client works, and where the servers are.
_G.shell, _G.require = shell, require

local function read(path)
  if not fs.exists(path) then return nil end
  local file = fs.open(path, "r")
  local text = file.readAll()
  file.close()
  return textutils.unserialiseJSON(text)
end

local function write(path, value)
  local file = fs.open(path, "w")
  file.write(textutils.serialiseJSON(value))
  file.close()
end

local role = read("/role.json")
local stats = { ok = 0, failed = 0, millis = 0, errors = {} }

local function fail(code)
  stats.failed = stats.failed + 1
  stats.errors[tostring(code)] = (stats.errors[tostring(code)] or 0) + 1
end

local function report()
  while true do
    sleep(15)
    write("/stats.json", stats)
  end
end

-- Keeps /status.json saying which address this computer has now.
local function address()
  local said
  while true do
    local ok, eth = pcall(function() return trunkline.interfaces().eth0 end)
    local now = ok and eth and eth.address or nil
    if now and now ~= said then
      write("/status.json", { address = now })
      said = now
    end
    sleep(said and 20 or 1)
  end
end

local roles = {}

function roles.web()
  if not fs.exists("/www/index.html") then
    shell.run("webd", "init")
    local file = fs.open("/www/index.html", "w")
    file.write("<title>Town</title><h1>LOAD-OK</h1><p>" .. string.rep("lorem ipsum ", 80) .. "</p>")
    file.close()
  end
  parallel.waitForAny(function() shell.run("webd") end, function()
    local sid
    while not sid do
      sleep(2)
      local ok, got = pcall(trunkline.datagramOpen, 7000)
      sid = ok and got or nil
    end
    while true do
      local from, port, data = trunkline.datagramReceive(sid)
      if from then trunkline.datagramSend(sid, from, port, data) else os.pullEvent("trunkline_datagram") end
    end
  end)
  error("webd stopped")
end

function roles.exchange()
  while true do
    shell.run("/pkg/exchange/pbxd.lua")
    fail("pbxd_stopped")
    write("/stats.json", stats)
    sleep(10)
  end
end

function roles.client()
  local http = require("trunkline.http")
  local sid
  sleep(math.random() * 10)
  while true do
    local go = read("/go.json")
    if not go or not go.interval or go.interval <= 0 then
      sleep(3)
    else
      local server = go.servers[math.random(#go.servers)]
      local started = os.epoch("utc")
      local ok, response, code = pcall(http.request, { url = "http://" .. server .. "/", timeout = 10 })
      if ok and response and response.status == 200 then
        stats.ok = stats.ok + 1
        stats.millis = stats.millis + (os.epoch("utc") - started)
      else
        fail(not ok and "error" or (response and response.status) or code)
      end
      if go.datagrams then
        pcall(function()
          sid = sid or trunkline.datagramOpen()
          for _ = 1, go.datagrams do trunkline.datagramSend(sid, server, 7000, string.rep("x", 200)) end
          while trunkline.datagramReceive(sid) do end
        end)
      end
      sleep(go.interval * (0.5 + math.random()))
    end
  end
end

local ok, err = pcall(function()
  parallel.waitForAny(address, report, roles[role.role])
end)
if not ok then write("/error.json", { error = tostring(err) }) end
