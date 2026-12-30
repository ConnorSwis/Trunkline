-- Startup program of the web server computer in the dedicated server test.
-- First boot: publishes the site and the domain. Every boot: serves it with webd and reports a heartbeat.
local common = dofile("/common.lua")
common.shell = shell
local name = common.read("/name")
local boot = (tonumber(common.read("/boots")) or 0) + 1
common.write("/boots", tostring(boot))

local function address()
  local eth = trunkline.interfaces().eth0
  return eth and eth.address
end

local function publish()
  while not address() do sleep(0.5) end
  if fs.exists("/published") then return end
  common.run("webd", "init")
  common.write("/www/index.html", "<title>Slice</title><h1>SLICE-OK</h1><p>Served by webd.</p>")
  local out
  repeat
    sleep(1)
    out = common.run("domain", "register", name)
    common.write("/register.txt", out)
  until out:find("Registered")
  out = common.run("domain", "set", name, "@", "A", address())
  common.write("/publish.txt", out)
  assert(out:find("Published"), "not published: " .. out)
  common.write("/published", address())
end

local beat = 0
local function heartbeat()
  while true do
    beat = beat + 1
    common.write("/status", textutils.serialiseJSON({
      boot = boot, beat = beat, address = address(),
      published = common.read("/published"), router = common.router(),
    }))
    sleep(1)
  end
end

local ok, err = pcall(parallel.waitForAll, heartbeat, function()
  publish()
  shell.run("webd")
  error("webd stopped")
end)
if not ok then common.write("/error", tostring(err)) end
