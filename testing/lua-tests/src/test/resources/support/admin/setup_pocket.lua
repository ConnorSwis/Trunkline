-- A greyscale pocket-sized computer: netsetup, then a reboot. The second boot only returns, so that the file
-- netsetup added to /startup/ is what starts the server.
if fs.exists("/booted") then
  harness.put("rebooted", true)
  return
end
assert(not term.isColour() and term.getSize() == 26)
local screens = {}
drive({ "netsetup" }, function(screen)
  screen.answer("fixed address", "n")
  screen.answer("Name (blank", "pocket.craft")
  screen.waitFor("Help: trunkline")
  screens.done = screen.text()
end)
contains(screens.done, "online")
shell.run("webd", "init")
local service = require("trunkline.service")
assert(service.enable("webd", "webd", {}))
assert(service.installStartup())
assert(fs.exists("/startup/zz_trunkline_service.lua"), "no startup file")
local help = output("netadmin", "status")
contains(help, "eth0 up")
local h = fs.open("/booted", "w")
h.write("1")
h.close()
os.reboot()
