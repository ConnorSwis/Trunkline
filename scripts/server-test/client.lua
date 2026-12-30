-- Startup program of the client computer in the dedicated server test. It waits for a request number in
-- /request, then runs the shipped programs and writes what they showed to /result.<number>.
local common = dofile("/common.lua")
common.shell = shell
local name = common.read("/name")

local function browse()
  local old = term.current()
  local width, height = term.getSize()
  local win = window.create(old, 1, 1, width, height, true)
  term.redirect(win)
  local result, screen
  parallel.waitForAny(
    function() shell.run("browser", name) end,
    function()
      while not result do
        sleep(0.2)
        screen = common.screen(win)
        result = screen:find("SLICE%-OK") and "ok" or screen:match("Code: ([%w_]+)")
      end
      os.queueEvent("char", "q")
      while true do sleep(1) end
    end)
  term.redirect(old)
  return result or "browser-exited", screen or ""
end

local served = 0
while true do
  local request = tonumber(common.read("/request"))
  if request and request > served then
    local ok, err = pcall(function()
      local eth
      repeat
        sleep(0.5)
        eth = trunkline.interfaces().eth0
      until eth and eth.address
      local page, screen = browse()
      common.write("/result." .. request, textutils.serialiseJSON({
        address = eth.address, gateway = eth.gateway, page = page, screen = screen,
        records = common.run("domain", "records", name),
        lookup = common.run("nslookup", name),
        trace = common.run("traceroute", name),
        router = common.router(),
      }))
    end)
    if not ok then common.write("/error", tostring(err)) end
    served = request
  end
  sleep(0.5)
end
