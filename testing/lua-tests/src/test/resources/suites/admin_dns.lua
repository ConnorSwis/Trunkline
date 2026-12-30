local dns = require("trunkline.dns")
local net = require("trunkline.net")

local function admin(command)
  local socket = assert(net.udp())
  local answer
  for _ = 1, 5 do
    assert(socket:send(RESOLVER, 9999, command))
    local address, _, data = socket:receive(5)
    if address then
      answer = data
      break
    end
  end
  socket:close()
  eq(answer, "done", "administration request")
end

local function lookup(name)
  return dns.resolveHost(name, { server = RESOLVER, noCache = true })
end

test("zones answer names and wildcards", function()
  eq(truthy(lookup("home.mc")), RESOLVER)
  eq(truthy(lookup("anything.home.mc")), "10.1.2.3")
  eq(truthy(lookup("ns.home.mc")), RESOLVER)
end)

test("a delegated subdomain is answered by its own server", function()
  eq(truthy(lookup("printer.lab.home.mc")), "10.9.9.9")
end)

test("a running server reloads an edited zone", function()
  eq(truthy(lookup("nas.home.mc")), "10.1.2.3")
  admin("dnsd add home.mc nas A 10.4.4.4")
  waitUntil("the new record", function() return lookup("nas.home.mc") == "10.4.4.4" end, 10)
  admin("dnsd remove home.mc nas")
  waitUntil("the removal", function() return lookup("nas.home.mc") == "10.1.2.3" end, 10)
end)

test("a broken configuration keeps the old zones", function()
  admin("break")
  sleep(3)
  eq(truthy(lookup("home.mc")), RESOLVER)
  admin("restore")
  sleep(3)
  eq(truthy(lookup("home.mc")), RESOLVER)
end)

test("a client which asks too much is refused", function()
  local refused = false
  for _ = 1, 15 do
    local reply = truthy(dns.query(NAMES, "printer.lab.home.mc", "A"))
    if reply.rc == "refused" then refused = true end
  end
  truthy(refused, "no query was refused")
end)

test("dnsd lists its records", function()
  local text = output("dnsd", "--config", "/tmp.cfg", "init", "x.mc", "10.0.0.1")
  contains(text, "created")
  contains(output("dnsd", "--config", "/tmp.cfg", "list"), "x.mc A 10.0.0.1")
end)
