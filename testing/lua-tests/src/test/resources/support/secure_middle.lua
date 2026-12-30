-- A hostile relay between a client and the server: it changes or cuts what the server says.
local net = require("trunkline.net")

local function relay(mode)
  return function(client)
    local server
    server = assert(net.connect("acme.craft", 443, 10))
    local total = 0
    parallel.waitForAny(function()
      while true do
        local data = client:receive(4096, 20)
        if not data then break end
        if not server:send(data) then break end
      end
      sleep(5)
    end, function()
      while true do
        local data = server:receive(4096, 20)
        if not data then break end
        total = total + #data
        -- The handshake is under 2000 bytes; what follows is the answer.
        if total > 2500 then
          if mode == "tamper" then
            local at = #data - 5
            data = data:sub(1, at - 1) .. string.char((data:byte(at) + 1) % 256) .. data:sub(at + 1)
            client:send(data)
          else
            client:send(data:sub(1, math.floor(#data / 2)))
          end
          break
        end
        client:send(data)
      end
      sleep(1)
    end)
    server:close()
  end
end

net.wait(function() if net.localAddress() then return true end return false end, 20)
-- The server registers the name; wait for it.
net.wait(function()
  local dns = require("trunkline.dns")
  dns.flush()
  if dns.resolveHost("acme.craft") then return true end
  sleep(0.5)
  return false
end, 30)
local scheduler = net.scheduler(function(err) harness.fail("middle: " .. tostring(err)) end)
assert(net.serve(4431, relay("tamper"), { scheduler = scheduler }))
assert(net.serve(4432, relay("cut"), { scheduler = scheduler }))
harness.put("ready", true)
local mine = net.localAddress()
assert(require("trunkline.net").serve(7, function(conn) conn:send(mine .. "\n") end, { scheduler = scheduler }))
scheduler:run()
