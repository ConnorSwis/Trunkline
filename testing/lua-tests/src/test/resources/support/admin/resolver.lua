-- The DNS server of the client LAN; also carries out administration requests sent to port 9999.
assert(trunkline.configure("eth0", { mode = "static", address = RESOLVER .. "/24", gateway = GW_WEST }))
shell.run("dnsd", "init", "home.mc", RESOLVER)
shell.run("dnsd", "add", "home.mc", "*", "A", "10.1.2.3")
shell.run("dnsd", "delegate", "home.mc", "lab", NAMES)
local net = require("trunkline.net")
parallel.waitForAll(
  function() shell.run("dnsd") end,
  function()
    local socket = assert(net.udp(9999))
    while true do
      local address, port, command = socket:receive()
      if address then
        if command == "break" then
          local h = fs.open("/etc/dnsd.cfg", "w")
          h.write("{ broken")
          h.close()
        elseif command == "restore" then
          fs.delete("/etc/dnsd.cfg")
          fs.copy("/dnsd.good", "/etc/dnsd.cfg")
        else
          shell.run(command)
          fs.delete("/dnsd.good")
          fs.copy("/etc/dnsd.cfg", "/dnsd.good")
        end
        socket:send(address, port, "done")
      end
    end
  end)
