-- route: show and change the routing table.
local ui = require("trunkline.ui")

local argv, flags = ui.args({ ... })
if flags.help then
  print("Usage:")
  print(" route")
  print(" route add <net>/<len>")
  print("           <gateway> [metric]")
  print(" route del <net>/<len>")
  return
end
if not ui.requireNetwork() then return end

local command = argv[1] or "list"
if command == "list" then
  local routes = trunkline.routes()
  if #routes == 0 then
    print("No routes.")
    print("Next: " .. ui.hint("no_address"))
    return
  end
  for _, route in ipairs(routes) do
    print(tostring(route.prefix) .. " via " .. tostring(route.gateway or route.interface))
    print(("  %s m%s %s"):format(tostring(route.interface), tostring(route.metric), tostring(route.source)))
  end
  return
end

local ok, code, message
if command == "add" and argv[3] then
  ok, code, message = trunkline.addRoute(argv[2], argv[3], tonumber(argv[4]))
elseif (command == "del" or command == "remove") and argv[2] then
  ok, code, message = trunkline.removeRoute(argv[2])
else
  ui.fail("bad arguments", "invalid", "Run 'route --help'.")
  return
end
if ok then
  print("OK")
else
  ui.fail(message or "route not changed", code, "Check the prefix and gateway, e.g. 10.0.2.0/24 10.0.1.1")
end
