local net = require("trunkline.net")
local secure = require("trunkline.secure")
local registry = require("trunkline.registry")

local mine = net.wait(function() local a = net.localAddress() if a then return true, a end return false end, 20)
assert(mine, "no address")
assert(registry.register("acme.craft"))
assert(registry.setRecords("acme.craft", {
  { n = "acme.craft", t = "A", a = mine, ttl = 60 },
  { n = "other.acme.craft", t = "A", a = mine, ttl = 60 },
  { n = "shop.acme.craft", t = "A", a = mine, ttl = 60 },
}))

local cert = assert(secure.newCert("acme.craft"))
local wildcard = assert(secure.newCert("*.acme.craft", 1))
local expired = assert(secure.newCert("shop.acme.craft", 0.00000002))
assert(secure.loadCert("acme.craft").host == "acme.craft")
assert(secure.loadCert("www.acme.craft").host == "*.acme.craft")
assert(secure.loadCert("*.acme.craft").host == "*.acme.craft")

local function handler(use)
  return function(conn)
    local ok, code = secure.wrapServer(conn, use)
    if not ok then return end
    local command = conn:readLine(20)
    if command == "echo" then
      -- Everything back, then the end.
      while true do
        local data = conn:receive(8192, 20)
        if not data then break end
        assert(conn:send(data, 20))
      end
    elseif command == "half" then
      local parts = {}
      while true do
        local data, why = conn:receive(8192, 20)
        if not data then
          assert(why == "closed", why)
          break
        end
        parts[#parts + 1] = data
      end
      assert(conn:send("got " .. #table.concat(parts), 20))
    elseif command == "receipt" then
      assert(conn:send(assert(secure.sign(cert, "receipt", { amount = 25, to = "alex" }, 120)) .. "\n"))
    end
  end
end

local scheduler = net.scheduler(function(err) harness.fail("server: " .. tostring(err)) end)
for port, use in pairs({ [443] = cert, [444] = expired, [445] = wildcard }) do
  assert(net.serve(port, handler(use), { scheduler = scheduler, maxClients = 16 }))
end
-- A plain service, which a secure client must not accept.
assert(net.serve(80, function(conn) conn:send("HTTP/1.1 200 OK\r\n\r\n") end, { scheduler = scheduler }))
scheduler:run()
