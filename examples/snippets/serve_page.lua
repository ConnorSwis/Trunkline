-- Serve one generated page from a program: serve_page [port]
local http = require("trunkline.http")
local net = require("trunkline.net")

local port = tonumber((...)) or 8080
local root = "/srv/example-site"
if not fs.exists(root .. "/app/index.lua") then
  fs.makeDir(root .. "/app")
  local file = fs.open(root .. "/app/index.lua", "w")
  file.write([[
local visits = 0
return function(request, response)
  visits = visits + 1
  response:write("<title>Example</title><h1>Served by Lua</h1><p>Visit number ", visits, "</p>")
end
]])
  file.close()
end

local server = http.server({ port = port, default = { root = root } })
local scheduler = net.scheduler()
local handle, code = server:start(scheduler)
if not handle then
  printError("Cannot listen on port " .. port .. ": " .. tostring(code))
  return
end
print("Serving http://" .. (net.localAddress() or "?") .. ":" .. port .. "/")
print("Hold Ctrl+T to stop.")
local ok, err = pcall(scheduler.run, scheduler)
handle.close()
if not ok and err ~= "Terminated" then printError(tostring(err)) end
