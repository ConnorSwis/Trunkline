local dns = require("trunkline.dns")
local dnsserver = require("trunkline.dnsserver")
local json = require("trunkline.json")

test("parseName normalises and rejects", function()
  eq(dns.parseName("WWW.Acme.Craft."), "www.acme.craft")
  eq(dns.parseName("_irc._stream.acme.craft"), "_irc._stream.acme.craft")
  eq(dns.parseName("*.acme.craft", { wildcard = true }), "*.acme.craft")
  for _, bad in ipairs({ "", ".", "a..b", "a_b.craft", "*.acme.craft", ("a"):rep(64) .. ".craft",
    ("abcdefg."):rep(32) .. "craft", "a b.craft", "a/b" }) do
    eq(dns.parseName(bad), nil, bad)
  end
end)

local zone = truthy(dnsserver.zone("acme.craft", {
  { name = "@", type = "A", value = "10.0.1.5", ttl = 1 },
  { name = "www", type = "CNAME", value = "@" },
  { name = "ext", type = "CNAME", value = "other.net." },
  { name = "loop", type = "CNAME", value = "loop2" },
  { name = "loop2", type = "CNAME", value = "loop" },
  { name = "@", type = "MX", value = "mail", priority = 20 },
  { name = "mail", type = "A", value = "10.0.1.6" },
  { name = "_irc._stream", type = "SRV", value = "mail", port = 6667 },
  { name = "*.pages", type = "A", value = "10.0.1.7" },
  { name = "a.deep", type = "TXT", value = "hello" },
  { name = "lab", type = "NS", value = "ns.lab" },
  { name = "ns.lab", type = "A", value = "10.0.9.9" },
}))

local function ask(name, type) return dnsserver.lookup(zone, name, type) end

test("authoritative answers, TTL clamp and glue", function()
  local r = ask("acme.craft", "A")
  eq(r.rc, "ok"); eq(r.aa, true); eq(r.an[1].a, "10.0.1.5"); eq(r.an[1].ttl, 5)
  r = ask("acme.craft", "MX")
  eq(r.an[1].d, "mail.acme.craft"); eq(r.an[1].p, 20); eq(r.ar[1].a, "10.0.1.6")
  r = ask("_irc._stream.acme.craft", "SRV")
  eq(r.an[1].port, 6667)
end)

test("CNAME chains, loops and targets outside the zone", function()
  local r = ask("www.acme.craft", "A")
  eq(r.an[1].t, "CNAME"); eq(r.an[2].a, "10.0.1.5")
  eq(ask("loop.acme.craft", "A").rc, "servfail")
  eq(ask("ext.acme.craft", "A").cname, "other.net")
end)

test("nxdomain, empty names and wildcards", function()
  eq(ask("nope.acme.craft", "A").rc, "nxdomain")
  local r = ask("deep.acme.craft", "A")
  eq(r.rc, "ok"); eq(#r.an, 0)
  r = ask("x.pages.acme.craft", "A")
  eq(r.an[1].n, "x.pages.acme.craft"); eq(r.an[1].a, "10.0.1.7")
  eq(ask("acme.craft", "TXT").rc, "ok")
end)

test("delegation gives a referral with glue", function()
  local r = ask("host.lab.acme.craft", "A")
  eq(r.referral, true); eq(r.aa, false); eq(r.ns[1].d, "ns.lab.acme.craft"); eq(r.ar[1].a, "10.0.9.9")
end)

test("bad records are refused", function()
  for _, record in ipairs({ { name = "x", type = "A", value = "300.1.1.1" }, { name = "x", type = "AAAA", value = "::1" },
    { name = "x", type = "SRV", value = "y" }, { name = "bad name", type = "A", value = "10.0.0.1" } }) do
    eq(dnsserver.zone("acme.craft", { record }), nil)
  end
end)

-- The resolver against a scripted set of upstream servers.
local function upstream(table_)
  local asked = {}
  return function(servers, name, type)
    local server = servers[1]
    asked[#asked + 1] = server .. " " .. name .. " " .. type
    local zone_ = table_[server]
    if not zone_ then return nil, "timeout" end
    local r = dnsserver.lookup(zone_, name, type)
    return { rc = r.rc, aa = r.aa, an = r.an, ns = r.ns, ar = r.ar }
  end, asked
end

local root = dnsserver.zone(".", {
  { name = "acme.craft", type = "NS", value = "ns.acme.craft." },
  { name = "ns.acme.craft", type = "A", value = "10.0.2.2" },
})
local leaf = dnsserver.zone("acme.craft", {
  { name = "@", type = "A", value = "10.0.1.5", ttl = 100 },
  { name = "www", type = "CNAME", value = "@" },
})

test("the resolver follows delegations and caches, including negative answers", function()
  local query, asked = upstream({ ["10.255.0.53"] = root, ["10.0.2.2"] = leaf })
  local now = 1000
  local r = dnsserver.resolver({ query = query, clock = function() return now end })
  local a = r:resolve("www.acme.craft", "A")
  eq(a.rc, "ok"); eq(a.an[#a.an].a, "10.0.1.5")
  eq(#asked, 2)
  r:resolve("www.acme.craft", "A"); eq(#asked, 2, "cached")
  eq(r:resolve("acme.craft", "A").an[1].a, "10.0.1.5"); eq(#asked, 3, "delegation cached")
  eq(r:resolve("no.acme.craft", "A").rc, "nxdomain"); eq(#asked, 4)
  r:resolve("no.acme.craft", "A"); eq(#asked, 4)
  now = now + 31
  r:resolve("no.acme.craft", "A"); eq(#asked, 5, "negative cache expires after 30 s")
end)

test("the resolver does not follow upward or sideways referrals", function()
  local evil = dnsserver.zone(".", { { name = "craft", type = "NS", value = "ns.evil." },
    { name = "ns.evil", type = "A", value = "10.9.9.9" } })
  local n = 0
  local r = dnsserver.resolver({ query = function()
    n = n + 1
    local x = dnsserver.lookup(evil, "a.craft", "A")
    return { rc = "ok", an = {}, ns = x.ns, ar = x.ar }
  end })
  r:resolve("a.craft", "A")
  eq(n, 2, "asked root, then the child once; the repeated referral is rejected")
end)

test("a dead upstream is servfail and answers are restricted to the question", function()
  eq(dnsserver.resolver({ query = function() return nil, "timeout" end }):resolve("a.craft", "A").rc, "servfail")
  local r = dnsserver.resolver({ query = function()
    return { rc = "ok", ns = {}, ar = {}, an = {
      { n = "evil.craft", t = "A", ttl = 100, a = "10.6.6.6" },
      { n = "a.craft", t = "A", ttl = 100, a = "10.0.0.1" } } }
  end })
  local a = r:resolve("a.craft", "A")
  eq(#a.an, 1); eq(a.an[1].a, "10.0.0.1")
end)

test("authoritative answers honour recursion rules", function()
  local config = { zones = { leaf } }
  eq(dnsserver.answer(config, { q = "elsewhere.net", t = "A", rd = true }).rc, "refused")
  eq(dnsserver.answer(config, { q = "acme.craft", t = "BOGUS" }).rc, "format")
  eq(dnsserver.answer(config, { q = "acme.craft", t = "A" }).aa, true)
end)

test("JSON is bounded", function()
  eq(json.decode(("["):rep(17) .. ("]"):rep(17)), nil)
  truthy(json.decode(("["):rep(16) .. ("]"):rep(16)))
  truthy(json.decode('{"a":"[[[[[[[[[[[[[[[[[[[[[\\"{"}'))
  eq(json.decode('{"a":1}', 3), nil)
  eq(json.decode("{broken"), nil)
  eq(json.decode('"str"'), nil)
  local empty = json.decode('{"a":[],"b":[]}')
  empty.a[1] = "x"
  eq(#empty.b, 0, "decoded empty arrays must not be shared")
  eq(#textutils.empty_json_array, 0)
  local round = json.decode(json.encode({ s = "caf\195\169" }))
  eq(round.s, "caf\195\169")
end)

test("R6: an answer is cached for its lifetime", function()
  local real, asked, address = dns.query, 0, "10.0.0.1"
  dns.query = function(_, name)
    asked = asked + 1
    return { rc = "ok", an = { { n = name, t = "A", ttl = 60, a = address } } }
  end
  local ok, err = pcall(function()
    dns.flush()
    eq(dns.resolveHost("cache.craft"), "10.0.0.1")
    address = "10.0.0.2"
    eq(dns.resolveHost("cache.craft"), "10.0.0.1", "cached value")
    eq(asked, 1)
    eq(dns.resolveHost("cache.craft", { noCache = true }), "10.0.0.2")
  end)
  dns.query = real
  dns.flush()
  if not ok then error(err, 0) end
end)
