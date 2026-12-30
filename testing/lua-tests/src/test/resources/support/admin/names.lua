-- A delegated name server with a small request limit.
assert(trunkline.configure("eth0", { mode = "static", address = NAMES .. "/24", gateway = GW_EAST }))
shell.run("dnsd", "init", "lab.home.mc", NAMES)
shell.run("dnsd", "add", "lab.home.mc", "printer", "A", "10.9.9.9")
local h = fs.open("/etc/dnsd.cfg", "r")
local config = textutils.unserialise(h.readAll())
h.close()
config.rate = { queries = 8, per = 60 }
config.recursive = false
h = fs.open("/etc/dnsd.cfg", "w")
h.write(textutils.serialise(config))
h.close()
shell.run("dnsd")
