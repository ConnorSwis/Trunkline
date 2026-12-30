-- Another player: certificates of their own making, a stolen endorsement and a self-made one.
local net = require("trunkline.net")
local dns = require("trunkline.dns")
local registry = require("trunkline.registry")
local secure = require("trunkline.secure")
local http = require("trunkline.http")
local trust = require("trunkline.trust")

waitUntil("an address", function() return net.localAddress() ~= nil end)
local mine = net.localAddress()
assert(registry.register("evil.craft"))
assert(registry.setRecords("evil.craft", { { n = "evil.craft", t = "A", ttl = 60, a = mine } }))
local own = assert(secure.newCert("evil.craft"))

-- A certificate for somebody else's name, signed with whatever key the attacker likes.
local function forged(host)
  local ownerSeed = trunkline.crypto.ed25519KeyPair()
  local seed, public = trunkline.crypto.ed25519KeyPair()
  return { cert = assert(trunkline.secure.issue(ownerSeed, public, host, 10)), key = seed, host = host }
end
local function signedWithOwnDomain(host)
  local owner = assert(registry.loadKey("evil.craft"))
  local seed, public = trunkline.crypto.ed25519KeyPair()
  return { cert = assert(trunkline.secure.issue(owner.seed, public, host, 10)), key = seed, host = host }
end

local scheduler = net.scheduler(function(err) harness.fail("attacker: " .. tostring(err)) end)
for port, cert in pairs({ [443] = forged("vault.acme.craft"), [444] = signedWithOwnDomain("vault.acme.craft"),
  [445] = own }) do
  assert(net.serve(port, function(conn)
    if not secure.wrapServer(conn, cert) then return end
    conn:readLine(10)
    conn:send("HTTP/1.1 200 OK\r\nContent-Length: 11\r\n\r\nfake vault!")
  end, { scheduler = scheduler }))
end

-- Its own site, which claims names it has no right to.
local file = assert(fs.open("/shady/index.html", "w"))
file.write("<title>Shady</title><h1>Acme Goods official</h1>")
file.close()
local site = http.server({ port = 80, securePort = 8443, default = { root = "/shady", secure = true,
  host = "evil.craft" } })
assert(site:start(scheduler))

scheduler:spawn(function()
  assert(trust.saveEndorsement("evil.craft", assert(secure.sign(own, "endorse", {
    iss = "evil.craft", id = "self", domain = "evil.craft", name = "Honest Bank",
    pub = trunkline.crypto.toHex(assert(registry.loadKey("evil.craft")).public) }, 86400))))
  local stolen
  waitUntil("something to steal", function()
    sleep(2)
    dns.flush()
    local response = http.get("https://acme.craft/.well-known/trunkline-endorsements")
    stolen = response and response.status == 200 and textutils.unserialiseJSON(response.body)[1]
    return type(stolen) == "string"
  end, 180)
  assert(trust.saveEndorsement("evil.craft", stolen))
  local ready = assert(fs.open("/shady/stolen", "w"))
  ready.write("1")
  ready.close()
end)
scheduler:run()
