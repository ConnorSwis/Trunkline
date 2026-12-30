-- A small chat bot service: chat_bot [port]. Talk to it with: connect <host> 7000 help
-- Keep it running with:  copy this file to /bot.lua
--                        service enable bot /bot.lua
local net = require("trunkline.net")

local port = tonumber((...)) or 7000
local heard = 0

local replies = {
  help = function() return "Say: hello, time, echo <text>, count" end,
  hello = function(_, from) return "Hello, " .. from .. "!" end,
  time = function() return "It is " .. textutils.formatTime(os.time(), true) .. " here." end,
  echo = function(rest) return rest end,
  count = function() return "I have heard " .. heard .. " lines." end,
}

print("Bot listening on port " .. port)
local ok, code = net.serve(port, function(conn)
  while true do
    local line = conn:readLine()
    if not line then return end
    heard = heard + 1
    local word, rest = line:match("^(%S*)%s*(.*)$")
    local reply = replies[word:lower()]
    conn:send((reply and reply(rest, conn.remoteAddress) or "Say 'help'.") .. "\n")
  end
end, { maxClients = 8, idleTimeout = 120 })
if not ok then printError("Cannot listen on port " .. port .. ": " .. tostring(code)) end
