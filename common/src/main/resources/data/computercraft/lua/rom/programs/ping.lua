-- ping: check that a host answers.
local ui = require("trunkline.ui")
local net = require("trunkline.net")

local argv, flags = ui.args({ ... }, { c = true, t = true, w = true })
if flags.help or not argv[1] then
  print("Usage: ping <host>")
  print(" -c <count>   default 4")
  print(" -t <ttl>")
  print(" -w <seconds> wait, default 5")
  return
end
if not ui.requireNetwork() then return end

local host = argv[1]
local count = math.max(1, math.min(tonumber(flags.c) or 4, 100))
local ttl = tonumber(flags.t)
local wait = tonumber(flags.w) or 5

local address, code, message = net.resolve(host)
if not address then
  ui.fail("cannot resolve " .. host .. ": " .. tostring(message), code)
  return
end
print("ping " .. host .. (host ~= address and (" (" .. address .. ")") or ""))

local received, total, lastCode = 0, 0, nil
for i = 1, count do
  local reply, failure, _, from = net.ping(address, ttl, wait)
  if reply then
    received = received + 1
    total = total + reply.rtt
    print(("reply %s %dms"):format(reply.from or address, reply.rtt))
  else
    lastCode = failure
    print("fail: " .. tostring(failure) .. (from and (" from " .. from) or ""))
  end
  if i < count then sleep(1) end
end
print(("%d sent, %d received"):format(count, received))
if received > 0 then
  print(("average %dms"):format(total / received))
else
  print("Next: " .. ui.hint(lastCode))
end
