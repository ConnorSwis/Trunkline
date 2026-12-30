-- Send a short message which may get lost: it is repeated until the other side confirms it.
--   send_message listen [port]        wait for one message
--   send_message <host> <text..>      send one (port 9000)
local net = require("trunkline.net")

local PORT = 9000
local args = { ... }

local function fail(text)
  printError(text)
  print("Next: run 'diagnose " .. tostring(args[1]) .. "'")
end

if #args == 0 or args[1] == "--help" then
  print("Usage: send_message listen [port]")
  print("       send_message <host> <text>")
  return
end

if args[1] == "listen" then
  local socket, code = net.udp(tonumber(args[2]) or PORT)
  if not socket then return printError("Cannot listen: " .. code) end
  print("Waiting for a message...")
  local address, port, data = socket:receive(120)
  if not address then
    printError("Nothing arrived.")
  else
    ---@cast port integer
    socket:send(address, port, "ok")
    print(address .. " says: " .. data)
  end
  socket:close()
  return
end

local address, code, message = net.resolve(args[1])
if not address then return fail("Cannot resolve: " .. message .. " [" .. code .. "]") end
local text = table.concat(args, " ", 2)
local socket
socket, code = net.udp()
if not socket then return printError("Cannot open a socket: " .. code) end
for _ = 1, 5 do
  socket:send(address, PORT, text)
  local from, _, data = socket:receive(1)
  if from == address and data == "ok" then
    print("Delivered.")
    socket:close()
    return
  end
end
socket:close()
fail("No confirmation: is 'send_message listen' running there?")
