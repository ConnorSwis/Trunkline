-- The authority: certd, and an operator who says yes, and later takes it back.
local net = require("trunkline.net")
local dns = require("trunkline.dns")
local http = require("trunkline.http")
local authority = require("trunkline.authority")

waitUntil("an address", function() return net.localAddress() ~= nil end)
contains(output("certd", "init", "ca.craft"), "Ready")

local function flag(name)
  local response = http.get("https://acme.craft/ctl?get=" .. name)
  return response ~= nil and response.body == "1"
end

parallel.waitForAny(function()
  shell.run("certd")
  error("certd stopped")
end, function()
  local ca = authority.new("ca.craft")
  local request
  waitUntil("a proved request", function()
    for _, each in ipairs(ca:list()) do
      if each.state == "proved" then request = each end
    end
    return request ~= nil
  end, 180)
  contains(output("certd", "list"), "WAITING FOR YOU")
  contains(output("certd", "approve", request.id), "Vouched for acme.craft")
  waitUntil("the order to withdraw", function()
    sleep(1)
    return flag("revoke")
  end, 240)
  contains(output("certd", "revoke", request.id), "Withdrawn")
  while true do sleep(60) end
end)
