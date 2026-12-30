-- The shop: a secure site, which then asks an authority to vouch for it.
local net = require("trunkline.net")
local dns = require("trunkline.dns")
local registry = require("trunkline.registry")
local secure = require("trunkline.secure")
local http = require("trunkline.http")

local function put(path, text)
  local h = assert(fs.open(path, "w"))
  h.write(text)
  h.close()
end

local function read(path)
  if not fs.exists(path) then return "" end
  local h = assert(fs.open(path, "r"))
  local text = h.readAll()
  h.close()
  return text
end

waitUntil("an address", function() return net.localAddress() ~= nil end)
local mine = net.localAddress()

put("/www/index.html", [[<title>Acme</title><h1>Acme shop</h1>
<img src="/securepic.nfp"><img src="http://acme.craft/plainpic.nfp">
<form method="post" action="http://acme.craft/login"><input type="submit" value="Leak"></form>]])
put("/www/securepic.nfp", "ee\nee\n")
put("/www/plainpic.nfp", "dd\ndd\n")
put("/www/app/login.lua", [[return function(request, response)
  local session = require("trunkline.web").sessions({ name = "sid" }):get(request, response)
  session.data.n = (session.data.n or 0) + 1
  return "visit " .. session.data.n .. " secure " .. tostring(request.secure)
end]])
put("/www/app/down.lua", [[return function(_, response) response:redirect("http://acme.craft/index.html") end]])
put("/www/app/ctl.lua", [[return function(request)
  local query = request.query
  if query.set then
    local h = fs.open("/flags/" .. query.set, "w")
    h.write("1")
    h.close()
    return "ok"
  end
  if query.log then
    local h = fs.open("/srv/webd/access.log", "r")
    local text = h.readAll()
    h.close()
    return text
  end
  return fs.exists("/flags/" .. tostring(query.get)) and "1" or "0"
end]])

drive({ "netsetup" }, function(screen)
  screen.answer("fixed address", "n")
  screen.answer("Name (blank", "acme.craft")
  screen.waitFor("Help: trunkline")
end)
-- The web server, as its owner sets it up: a certificate, the site in webd.cfg, and a service.
assert(secure.newCert("acme.craft"))
put("/etc/webd.cfg", textutils.serialise({ port = 80, default = { root = "/www" }, log = "/srv/webd/access.log",
  sites = { ["acme.craft"] = { root = "/www", secure = true, redirect = true } } }))
shell.run("service", "enable", "webd")
local config = textutils.unserialise(read("/etc/webd.cfg"))
assert(config.sites["acme.craft"].secure and config.sites["acme.craft"].redirect, "not set up as secure")

-- Carried on a disk and added again, the certificate is the same one.
local cert = assert(secure.loadCert("acme.craft"))
fs.makeDir("/usb")
contains(output("cert", "copy", "acme.craft", "/usb"), "Copied")
fs.delete(secure.certPath("acme.craft"))
assert(not secure.loadCert("acme.craft"))
contains(output("cert", "add", "/usb/acme.craft.cert"), "Added acme.craft")
assert(secure.loadCert("acme.craft").cert == cert.cert, "another certificate")
contains(output("cert", "list"), "30 days left")

-- A second server with a certificate which has run out, and names which lead elsewhere.
assert(secure.newCert("old.acme.craft", 0.00000002))
local attacker
waitUntil("the attacker's name", function()
  dns.flush()
  attacker = dns.resolveHost("evil.craft")
  return attacker ~= nil
end)
local records = assert(registry.info("acme.craft")).records
records[#records + 1] = { n = "vault.acme.craft", t = "A", ttl = 60, a = attacker }
records[#records + 1] = { n = "old.acme.craft", t = "A", ttl = 60, a = mine }
assert(registry.setRecords("acme.craft", records))

local scheduler = net.scheduler(function(err) harness.fail("old server: " .. tostring(err)) end)
assert(http.server({ port = 8084, securePort = 444,
  default = { root = "/www", secure = true, host = "old.acme.craft" } }):start(scheduler))

scheduler:spawn(function()
  -- The service which runs webd renews what has run out.
  waitUntil("the renewal", function()
    return read("/srv/service/domains.log"):find("new certificate for old.acme.craft", 1, true) ~= nil
  end, 60)
  put("/flags/renewed", "1")

  waitUntil("the authority", function()
    dns.flush()
    return dns.resolveHost("ca.craft") ~= nil
  end, 60)
  sleep(2)
  waitUntil("the request", function()
    local text = output("cert", "request", "ca.craft", "Acme Goods")
    if not text:find("Sent. Request", 1, true) then print(text) end
    return text:find("Sent. Request", 1, true) ~= nil
  end, 60)
  put("/flags/ready", "1")
  waitUntil("the endorsement", function() return output("cert", "status"):find("vouches", 1, true) ~= nil end, 90)
  contains(output("cert", "status"), "by ca.craft, 90 days left")
  put("/flags/endorsed", "1")

  waitUntil("the order to hand over", function() return fs.exists("/flags/transfer") end, 240)
  assert(registry.transfer("acme.craft", trunkline.crypto.toHex((select(2, trunkline.crypto.ed25519KeyPair())))))
  -- This server cannot prove itself any more, so the word goes out another way.
  local udp = assert(net.udp(4000))
  while true do
    local address, port = udp:receive(30)
    if address then udp:send(address, port, "gone") end
  end
end)
scheduler:run()
