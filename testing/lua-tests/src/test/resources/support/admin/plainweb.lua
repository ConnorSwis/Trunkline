-- A web server whose page says which server it is.
assert(trunkline.configure("eth0", { mode = "static", address = SELF .. "/24", gateway = GW_EAST,
  dns = { RESOLVER } }))
local h = fs.open("/www/index.html", "w")
h.write("<title>Move</title><p>SERVER-" .. WHICH .. "</p>")
h.close()
shell.run("webd")
