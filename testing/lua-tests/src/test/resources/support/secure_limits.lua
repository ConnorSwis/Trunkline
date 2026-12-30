local net = require("trunkline.net")
net.wait(function() if net.localAddress() then return true end return false end, 20)
local mine = net.localAddress()
local silent
net.wait(function()
  for last = 2, 20 do
    local candidate = mine:gsub("%d+$", tostring(last))
    if candidate ~= mine then
      local probe = net.connect(candidate, 7, 1)
      if probe then
        probe:close()
        silent = candidate
        return true
      end
    end
  end
  return false
end, 30)
assert(silent, "no peer")

local _, owner = trunkline.crypto.ed25519KeyPair()
local sockets = {}
for i = 1, 3 do
  sockets[i] = assert(net.connect(silent, 9, 10))
  assert(trunkline.secure.client(sockets[i].sid, "a.craft", owner))
end
local fourth = assert(net.connect(silent, 9, 10))
local ok, code = trunkline.secure.client(fourth.sid, "a.craft", owner)
assert(ok == nil and code == "limit", tostring(code))
assert(trunkline.socket(sockets[1].sid).secure == "handshaking")
assert(trunkline.send(sockets[1].sid, "early") == 0, "data was taken before the handshake")
local none, empty = trunkline.receive(sockets[1].sid)
assert(none == nil and empty == "empty", tostring(empty))

-- Closing frees the place.
sockets[3]:close()
assert(trunkline.secure.client(fourth.sid, "a.craft", owner))

-- A handshake nobody answers is given up.
local started, got = os.clock(), {}
net.wait(function(event)
  if event and event[1] == "trunkline_closed" then got[event[2]] = event[3] end
  if got[sockets[1].sid] and got[sockets[2].sid] then return true end
  return false
end, 15)
assert(got[sockets[1].sid] == "tls_failed", tostring(got[sockets[1].sid]))
assert(os.clock() - started < 10, "too slow")
local sent, failed = trunkline.send(sockets[1].sid, "x")
assert(sent == nil and failed == "tls_failed", tostring(failed))

-- Not a stream, or nothing at all.
local udp = assert(net.udp())
ok, code = trunkline.secure.client(udp.sid, "a.craft", owner)
assert(ok == nil and code == "invalid", tostring(code))
ok, code = trunkline.secure.client(9999, "a.craft", owner)
assert(ok == nil and code == "closed", tostring(code))
