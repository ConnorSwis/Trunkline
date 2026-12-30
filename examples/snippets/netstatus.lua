-- Query network status from a program.
if not trunkline then
  printError("Trunkline is not available on this computer.")
  return
end

for name, info in pairs(trunkline.interfaces()) do
  print(name .. " " .. (info.up and "up" or "down") .. " " .. (info.address or "no address"))
  print((" %d in, %d out, %d dropped"):format(info.rxPackets, info.txPackets, info.drops))
end
print(#trunkline.routes() .. " route(s), " .. #trunkline.sockets() .. " socket(s)")

local diagnose = require("trunkline.diagnose")
for _, check in ipairs(diagnose.run((...))) do
  print((check.ok and "ok   " or "FAIL ") .. check.title)
  if check.fix then print(" " .. check.fix) end
end
