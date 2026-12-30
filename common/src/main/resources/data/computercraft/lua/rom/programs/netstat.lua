-- netstat: sockets and interface counters.
local ui = require("trunkline.ui")

local _, flags = ui.args({ ... })
if flags.help then
  print("Usage: netstat     sockets")
  print("       netstat -i  counters")
  return
end
if not ui.requireNetwork() then return end

if flags.i then
  local interfaces = trunkline.interfaces()
  for name, info in pairs(interfaces) do
    print(name .. " " .. (info.up and "up" or "DOWN"))
    print((" rx %d/%dB"):format(info.rxPackets or 0, info.rxBytes or 0))
    print((" tx %d/%dB"):format(info.txPackets or 0, info.txBytes or 0))
    print((" drops %d"):format(info.drops or 0))
  end
  if not next(interfaces) then print("No interfaces.") end
  return
end

local sockets = trunkline.sockets()
if #sockets == 0 then
  print("No open sockets.")
  return
end
for _, socket in ipairs(sockets) do
  local line = ("%s %s :%s %s"):format(tostring(socket.id), tostring(socket.type),
    tostring(socket.localPort), tostring(socket.state))
  print(line)
  if socket.remoteAddress then print("  -> " .. socket.remoteAddress .. ":" .. tostring(socket.remotePort)) end
end
