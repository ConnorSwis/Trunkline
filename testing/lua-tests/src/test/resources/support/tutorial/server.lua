-- The web server of the locker example. The visitor names a step; this computer sets it up as the README says,
-- restarts the web server and says so.
local net = require("trunkline.net")

local function read(path)
  if not fs.exists(path) then return nil end
  local h = assert(fs.open(path, "r"))
  local text = h.readAll()
  h.close()
  return text
end

local function put(path, text)
  local h = assert(fs.open(path, "w"))
  h.write(text)
  h.close()
end

local function running()
  waitUntil("webd", function()
    local each = require("trunkline.service").status().services.webd
    return each and each.state == "running"
  end, 30)
  sleep(1)
end

local function starts()
  local count = 0
  for _, line in ipairs(require("trunkline.service").tail("webd", 500) or {}) do
    if line:find("starting webd", 1, true) then count = count + 1 end
  end
  return count
end

local function restart()
  local before = starts()
  contains(output("service", "restart", "webd"), "OK")
  waitUntil("webd to start again", function() return starts() > before end, 30)
  running()
end

waitUntil("an address", function() return net.localAddress() ~= nil end, 60)
fs.makeDir("/locker/app")
put("/etc/webd.cfg", [[{
  sites = { ["locker.craft"] = { root = "/locker", secure = true, redirect = true } },
  default = { root = "/www" },
}]])

-- "gone" points the site at an address where no locker is.
local function config(address)
  put("/srv/sites/locker/config", '{ address = "' .. address .. '", key = "ABCDEFGH23456789JKMNPQRS" }')
end

local function locker()
  config("192.168.1.200")
  put("/locker/app/_site.lua", read("/tutorial/locker"))
  contains(output("site", "use", "/locker"), "Working on /locker")
  drive({ "site", "owner", "alex" }, function(screen)
    screen.answer("New password", "locker-pass-1")
    screen.waitFor("alex is an owner.")
  end)
  contains(output("domain", "register", "locker.craft"), "Registered locker.craft")
  contains(output("domain", "set", "locker.craft", "@", "A", net.localAddress()), "Published 1 record(s).")
  contains(output("cert", "locker.craft"), "Padlock ready: locker.craft")
  contains(output("service", "enable", "webd"), "Enabled webd.")
  running()
end

local udp = assert(net.udp(9000))
local step, served = "ready", 1
while true do
  udp:send("255.255.255.255", 9001, step .. " " .. served .. " " .. net.localAddress())
  for line in (read("/srv/webd/access.log") or ""):gmatch("[^\n]+") do
    if line:find("error", 1, true) then harness.put("log", line) end
  end
  local _, _, data = udp:receive(0.5)
  if data == "locker" or data == "gone" then
    step, served = data, served + 1
    if step == "locker" then
      locker()
    else
      config("192.168.1.250")
      restart()
    end
    while udp:receive(0) do end
  end
end
