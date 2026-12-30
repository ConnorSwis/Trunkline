-- The server computer of a wiki guide: sets up what the page says, runs it, and says where it is.
local net = require("trunkline.net")

waitUntil("an address", function() return net.localAddress() ~= nil end, 60)
local address = net.localAddress()

local function name(domain)
  contains(output("domain", "register", domain), "Registered " .. domain)
  contains(output("domain", "set", domain, "@", "A", address), "Published 1 record(s).")
  contains(output("cert", domain), "Padlock ready: " .. domain)
end

local programs = {}
if CASE == "web" then
  programs = { function() shell.run("webd") end }
elseif CASE == "app" or CASE == "notices" then
  name("acme.craft")
  programs = { function() shell.run("webd") end }
elseif CASE == "stock" then
  programs = { function() shell.run("/stock.lua") end }
elseif CASE == "greeter" then
  programs = { function() shell.run("/greeter.lua") end }
elseif CASE == "members" then
  name("acme.craft")
  contains(output("cert", "members.acme.craft"), "Padlock ready: members.acme.craft")
  drive({ "membersd", "init", "acme.craft" }, function(screen)
    screen.answer("Your name", "alex")
    screen.answer("Shown as", "Alex")
    screen.answer("Give a phone number?", "n")
    screen.answer("Password:", "long-secret-1")
    screen.answer("Again:", "long-secret-1")
    screen.waitFor("Services join with a code")
  end)
  programs = { function() shell.run("membersd") end, function() sleep(2) shell.run("webd") end }
end

programs[#programs + 1] = function()
  local udp = assert(net.udp(9000))
  while true do
    udp:send("255.255.255.255", 9001, address)
    sleep(1)
  end
end
parallel.waitForAll(table.unpack(programs))
