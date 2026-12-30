-- Connect to a line-based service, send one line and print the answer: connect <host> <port> [text..]
local net = require("trunkline.net")

local args = { ... }
local host, port = args[1], tonumber(args[2])
if not host or not port then
  print("Usage: connect <host> <port> [text]")
  return
end

local conn, code, message = net.connect(host, port, 10)
if not conn then
  printError("Cannot connect: " .. message .. " [" .. code .. "]")
  print("Next: check that the service runs there ('service status').")
  return
end
if args[3] then conn:send(table.concat(args, " ", 3) .. "\n") end
local line
line, code = conn:readLine(10)
if line then print(line) else printError("No answer [" .. code .. "]") end
conn:close()
