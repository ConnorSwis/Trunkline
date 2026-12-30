-- A scriptable chat user: Java sends chunks of Lua which run as scheduler tasks next to the clients.
local irc = require("chatd.irc")
local net = require("trunkline.net")

local scheduler = net.scheduler(function(err) harness.put("crash", tostring(err)) end)
local env = setmetatable({ irc = irc, net = net, require = require, shell = shell }, { __index = _ENV })

--- Start a client which stays connected in the background.
function env.start(options)
  options.pingInterval = options.pingInterval or 2
  options.pingTimeout = options.pingTimeout or 6
  options.maxBackoff = options.maxBackoff or 2
  local client = irc.new(options)
  scheduler:spawn(function() client:run() end)
  return client
end

--- The next unseen event of a kind which matches, or an error listing what did arrive.
function env.expect(client, kind, predicate, timeout)
  local event = client:expect(kind, predicate, timeout or 20)
  if event then return event end
  local seen = {}
  for i = math.max(1, #client.events - 12), #client.events do
    local e = client.events[i]
    seen[#seen + 1] = e.type .. " " .. tostring(e.numeric or "") .. " " .. tostring(e.nick or "")
      .. " " .. tostring(e.text or "")
  end
  error("no '" .. kind .. "' event; state " .. client.state .. "; recent: " .. table.concat(seen, " | "), 2)
end

function env.numeric(client, code, timeout)
  return env.expect(client, "numeric", function(e) return e.numeric == code end, timeout)
end

function env.said(client, text, timeout)
  return env.expect(client, "message", function(e) return e.text == text and not e.mine end, timeout)
end

--- Forget events so that later expectations only see new ones.
function env.mark(client) client.events = {} end

--- A bare connection for sending whatever the test likes.
function env.dial(host, port)
  local conn, code = net.connect(host, port, 10)
  assert(conn, "cannot connect: " .. tostring(code))
  return conn
end

--- Read lines until one contains text; returns it, or nil and everything read.
function env.lineWith(conn, text, timeout)
  local seen = {}
  local deadline = os.clock() + (timeout or 10)
  while os.clock() < deadline do
    local line, code = conn:readLine(deadline - os.clock())
    if not line then return nil, table.concat(seen, "\n") .. " [" .. tostring(code) .. "]" end
    seen[#seen + 1] = line
    if line:find(text, 1, true) then return line end
  end
  return nil, table.concat(seen, "\n")
end

scheduler:spawn(function()
  harness.put("agent", true)
  while true do
    local _, id, code = os.pullEvent("test_run")
    scheduler:spawn(function()
      local chunk, problem = load(code, "=step", "t", env)
      local ok, result = false, problem
      if chunk then ok, result = pcall(chunk) end
      harness.put("result" .. id, ok and "ok" or tostring(result))
    end)
  end
end)
scheduler:run()
