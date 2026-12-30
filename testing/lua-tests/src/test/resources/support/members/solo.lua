-- solo.craft: membersd alone, serving its own pages.
local net = require("trunkline.net")
local members = require("accounts.members")

waitUntil("an address", function() return net.localAddress() ~= nil end)
drive({ "membersd", "init", "solo.craft" }, function(screen)
  screen.answer("Your name", "")
  screen.waitFor("membersd code mail")
end)
local config = assert(members.loadConfig())
local code = assert(members.open(config):invite({ name = "sol" }))
parallel.waitForAll(function() shell.run("membersd") end, function()
  net.serve(9001, function(conn) conn:send(code .. "\n") end)
end)
