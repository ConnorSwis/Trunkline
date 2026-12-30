local net = require("trunkline.net")
local dns = require("trunkline.dns")
local secure = require("trunkline.secure")

net.wait(function() if net.localAddress() then return true end return false end, 20)
net.wait(function()
  dns.flush()
  if dns.resolveHost("acme.craft") then return true end
  sleep(0.5)
  return false
end, 30)
sleep(3) -- certificates and listeners

local function expect(code, ...)
  local conn, got, message = ...
  assert(conn == nil, "expected " .. code .. " but it connected")
  assert(got == code, "expected " .. code .. ", got " .. tostring(got) .. " " .. tostring(message))
end

local function readAll(conn)
  local parts = {}
  while true do
    local data, code = conn:receive(8192, 20)
    if not data then return table.concat(parts), code end
    parts[#parts + 1] = data
  end
end

-- Right key: a large transfer in both directions at once, far beyond the windows.
local conn, code, message = secure.connect("acme.craft")
assert(conn, tostring(code) .. " " .. tostring(message))
assert(trunkline.socket(conn.sid).secure == "open")
assert(conn:send("echo\n"))
local block = {}
for i = 1, 4000 do block[i] = string.format("%06d|%s\n", i, string.rep(string.char(i % 250), 56)) end
block = table.concat(block)
assert(#block > 250000)
local back = {}
parallel.waitForAll(function() assert(conn:send(block, 30)) end, function()
  local have = 0
  while have < #block do
    local data, why = conn:receive(8192, 30)
    assert(data, why)
    back[#back + 1] = data
    have = have + #data
  end
end)
assert(table.concat(back) == block, "echo differs")
conn:finish(10)

-- A sender whose peer does not read is held back rather than buffered without limit.
conn = assert(secure.connect("acme.craft"))
local taken = 0
while true do
  local n = assert(trunkline.send(conn.sid, string.rep("x", 4096)))
  if n == 0 then break end
  taken = taken + n
  assert(taken < 400000, "no backpressure")
end
conn:close()

-- Half close: the request ends, the answer still arrives.
conn = assert(secure.connect("acme.craft"))
assert(conn:send("half\n" .. string.rep("y", 70000)))
assert(conn:shutdown())
local answer, why = readAll(conn)
assert(answer == "got 70000", answer)
assert(why == "closed", why)
conn:close()

-- A wildcard certificate, and signed statements.
conn = assert(secure.connect("other.acme.craft", 445))
conn:close()
conn = assert(secure.connect("acme.craft"))
assert(conn:send("receipt\n"))
local token = assert(conn:readLine(20))
conn:close()
local payload, issuer = secure.verifySigned(token, "receipt")
assert(payload, issuer)
assert(issuer == "acme.craft" and payload.amount == 25 and payload.to == "alex" and payload.exp > payload.iat)
local none, bad = secure.verifySigned(token, "ticket")
assert(none == nil and bad == "untrusted", bad)
none, bad = secure.verifySigned("nonsense", "receipt")
assert(none == nil and bad == "invalid", bad)

-- Refusals.
expect("untrusted", secure.connect("other.acme.craft", 443))
expect("expired", secure.connect("shop.acme.craft", 444))
expect("tls_failed", secure.connect("acme.craft", 80))
expect("refused", secure.connect("acme.craft", 4000))

local key = assert(secure.ownerKey("acme.craft"))
local address = assert(dns.resolveHost("acme.craft"))
local function manual(where, port, host, owner)
  local c = assert(net.connect(where, port, 10))
  assert(trunkline.secure.client(c.sid, host, owner))
  local again, invalid = trunkline.secure.client(c.sid, host, owner)
  assert(again == nil and invalid == "invalid", invalid)
  local closed
  net.wait(function(event)
    local info = trunkline.socket(c.sid)
    if event and event[1] == "trunkline_closed" and event[2] == c.sid then closed = event[3] end
    if info.secure == "handshaking" then return false end
    if info.secure == nil and not closed then return false end
    return true
  end, 15)
  return c, closed
end
-- Wrong key: the event says why, and the socket stays unusable rather than plain.
local _, wrong = trunkline.crypto.ed25519KeyPair()
local c, closed = manual(address, 443, "acme.craft", wrong)
assert(closed == "untrusted", tostring(closed))
local sent, sentCode = trunkline.send(c.sid, "plain?")
assert(sent == nil and sentCode == "untrusted", tostring(sentCode))
assert(trunkline.socket(c.sid).secure == nil)
c:close()

-- A relay which changes a byte, and one which cuts the stream short.
local middle
net.wait(function()
  for last = 2, 20 do
    local candidate = address:gsub("%d+$", tostring(last))
    if candidate ~= address and candidate ~= net.localAddress() then
      local probe = net.connect(candidate, 7, 1)
      if probe then
        middle = probe:readLine(5)
        probe:close()
        if middle then return true end
      end
    end
  end
  return false
end, 30)
assert(middle, "no relay")
for _, port in ipairs({ 4431, 4432 }) do
  c = manual(middle, port, "acme.craft", key)
  assert(trunkline.socket(c.sid).secure == "open", "no handshake through the relay")
  assert(c:send("echo\n" .. string.rep("z", 3000)))
  local got, failure = readAll(c)
  assert(failure == "tls_failed", port .. ": " .. tostring(failure) .. " after " .. #got)
  assert(got == string.rep("z", #got))
  c:close()
end

-- Raw certificate functions.
local ownerSeed, ownerPublic = trunkline.crypto.ed25519KeyPair()
local _, sitePublic = trunkline.crypto.ed25519KeyPair()
local der = assert(trunkline.secure.issue(ownerSeed, sitePublic, "x.craft", 30))
assert(trunkline.secure.verify(der, ownerPublic, "x.craft") == sitePublic)
local v, vc = trunkline.secure.verify(der, ownerPublic, "y.craft")
assert(v == nil and vc == "untrusted")
v, vc = trunkline.secure.issue(ownerSeed, sitePublic, "x.craft", 31)
assert(v == nil and vc == "invalid")
