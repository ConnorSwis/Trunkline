-- Startup program of every benchmark computer. /role.json says what this one does. It reports its address in
-- /status, waits for /go.json (addresses of the servers) and then works for as long as the server runs,
-- writing /stats.json every 5 seconds. Latencies are whole milliseconds from os.epoch("utc").
_G.shell, _G.require = shell, require

local function read(path)
  if not fs.exists(path) then return nil end
  local file = fs.open(path, "r")
  local text = file.readAll()
  file.close()
  return textutils.unserialiseJSON(text)
end

local function write(path, value)
  local file = fs.open(path .. ".tmp", "w")
  file.write(textutils.serialiseJSON(value))
  file.close()
  if fs.exists(path) then fs.delete(path) end
  fs.move(path .. ".tmp", path)
end

local role = read("/role.json")
local stats = { role = role.role, sent = 0, ok = 0, failed = 0, latency = {}, errors = {} }

local function fail(code)
  stats.failed = stats.failed + 1
  stats.errors[tostring(code)] = (stats.errors[tostring(code)] or 0) + 1
end

local function good(ms)
  stats.ok = stats.ok + 1
  -- Bounded, so that the soak does not measure the growth of this list.
  if #stats.latency < 4000 then
    stats.latency[#stats.latency + 1] = ms
  else
    stats.latency[math.random(4000)] = ms
  end
end

local function report()
  while true do
    sleep(5)
    write("/stats.json", stats)
  end
end

local function online()
  if not role.network then return true end
  while true do
    local eth = trunkline and trunkline.interfaces().eth0
    if eth and eth.address then
      write("/status.json", { address = eth.address })
      return true
    end
    sleep(0.5)
  end
end

local function idle()
  while true do sleep(3600) end
end

local roles = {}

roles.idle = idle

function roles.irc()
  shell.run("/pkg/chat/ircd.lua")
  error("ircd stopped")
end

function roles.web()
  shell.run("webd", "init")
  local file = fs.open("/www/index.html", "w")
  file.write("<title>Bench</title><h1>BENCH-OK</h1><p>" .. string.rep("lorem ipsum ", 80) .. "</p>")
  file.close()
  shell.run("webd")
  error("webd stopped")
end

function roles.echo()
  local sid = assert(trunkline.datagramOpen(7000))
  while true do
    local address, port, data = trunkline.datagramReceive(sid)
    if address then
      stats.sent = stats.sent + 1
      local ok, code = trunkline.datagramSend(sid, address, port, data)
      if ok then stats.ok = stats.ok + 1 else fail(code) end
    else
      os.pullEvent("trunkline_datagram")
    end
  end
end

function roles.datagram(go)
  local net = require("trunkline.net")
  local socket = assert(net.udp())
  local sequence = 0
  while true do
    sequence = sequence + 1
    local started = os.epoch("utc")
    local payload = sequence .. ":" .. string.rep("x", 200)
    stats.sent = stats.sent + 1
    local ok, code = socket:send(go.echo, 7000, payload)
    if not ok then
      fail(code)
    else
      local deadline = os.clock() + 3
      while true do
        local from, port, data = socket:receive(math.max(0.05, deadline - os.clock()))
        if not from then fail(port) break end
        if data == payload then good(os.epoch("utc") - started) break end
      end
    end
    sleep(0.5)
  end
end

-- Saturation: send as fast as the computer is allowed to run, yielding only to take replies off the socket.
function roles.flood(go)
  local sid = assert(trunkline.datagramOpen())
  local payload = string.rep("x", 200)
  while true do
    for _ = 1, 50 do
      stats.sent = stats.sent + 1
      local ok, code = trunkline.datagramSend(sid, go.echo, 7000, payload)
      if ok then stats.ok = stats.ok + 1 else fail(code) end
    end
    while trunkline.datagramReceive(sid) do end
    os.queueEvent("flood")
    os.pullEvent("flood")
  end
end

function roles.browse(go)
  local http = require("trunkline.http")
  while true do
    local started = os.epoch("utc")
    stats.sent = stats.sent + 1
    local response, code = http.request({ url = "http://" .. go.web .. "/", timeout = 10 })
    if response and response.status == 200 and response.body:find("BENCH-OK", 1, true) then
      good(os.epoch("utc") - started)
    else
      fail(response and response.status or code)
    end
    sleep(2)
  end
end

function roles.chat(go)
  local net = require("trunkline.net")
  local irc = require("chatd.irc")
  local nick = "u" .. os.getComputerID()
  local client = irc.new({
    server = go.irc, nick = nick, channels = { role.channel },
    onEvent = function(event)
      if event.type == "message" and not event.mine and event.text then
        local stamp = tonumber(event.text:match("^at (%d+)"))
        if stamp then good(os.epoch("utc") - stamp) end
      elseif event.type == "disconnected" then
        fail(event.code)
      end
    end,
  })
  local scheduler = net.scheduler(function(err) fail(err) end)
  scheduler:spawn(function() client:run() end)
  scheduler:spawn(function()
    sleep(3 + math.random() * 5)
    while true do
      local ok, code = client:say(role.channel, "at " .. os.epoch("utc"))
      if ok then stats.sent = stats.sent + 1 else fail(code) end
      sleep(5)
    end
  end)
  scheduler:run()
end

local ok, err = pcall(function()
  online()
  local go
  repeat
    sleep(0.5)
    go = read("/go.json")
  until go
  -- Spread the start, so that the computers do not work in step.
  if role.role ~= "idle" then sleep(math.random() * 3) end
  if role.role == "idle" then return idle() end
  parallel.waitForAny(report, function() roles[role.role](go) end)
end)
if not ok then write("/error.json", { error = tostring(err) }) end
