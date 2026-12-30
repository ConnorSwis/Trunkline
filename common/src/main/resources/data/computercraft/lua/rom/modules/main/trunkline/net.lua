-- Trunkline: blocking socket wrappers over the raw `trunkline` global.
-- Failures return nil, code, message (docs/LUA_API.md).
local net = {}

local function raw()
  local api = _G.trunkline
  if not api then error("Trunkline networking is not available on this computer", 3) end
  return api
end
net.raw = raw

local function pack(...) return { n = select("#", ...), ... } end

--- Call poll(event) until it returns true followed by results. State is polled first and again after
-- every event, so a lost event or timer cannot stall the caller for longer than the fallback interval.
function net.wait(poll, timeout)
  local deadline = timeout and (os.clock() + timeout)
  local timer, due, event
  while true do
    local result = pack(poll(event))
    if result[1] then
      if timer then os.cancelTimer(timer) end
      return table.unpack(result, 2, result.n)
    end
    local now = os.clock()
    if deadline and now >= deadline then
      if timer then os.cancelTimer(timer) end
      return nil, "timeout", "timed out"
    end
    if not timer or now >= due then
      local delay = 0.5
      if deadline then delay = math.min(delay, deadline - now) end
      timer = os.startTimer(delay)
      due = now + delay
    end
    -- Another task's timer says nothing about ours: polling on each would cost the square of the waiting tasks.
    repeat event = pack(os.pullEvent())
    until event[1] ~= "timer" or event[2] == timer or os.clock() >= due
    if event[1] == "timer" and event[2] == timer then timer = nil end
  end
end

function net.isAddress(text)
  if type(text) ~= "string" then return false end
  local a, b, c, d = text:match("^(%d%d?%d?)%.(%d%d?%d?)%.(%d%d?%d?)%.(%d%d?%d?)$")
  if not a then return false end
  return tonumber(a) <= 255 and tonumber(b) <= 255 and tonumber(c) <= 255 and tonumber(d) <= 255
end

--- A dotted quad passes through; a name is resolved with DNS.
function net.resolve(host, options)
  if net.isAddress(host) then return host end
  return require("trunkline.dns").resolveHost(host, options)
end

--- The address of the first interface that is up and configured.
function net.localAddress()
  local names = {}
  local interfaces = raw().interfaces()
  for name in pairs(interfaces) do names[#names + 1] = name end
  table.sort(names)
  for _, name in ipairs(names) do
    local info = interfaces[name]
    if info.up and info.address then return info.address, name end
  end
  return nil, "no_address", "no interface is up with an address"
end

---------------------------------------------------------------------------- stream connections
local Conn = {}
Conn.__index = Conn

local function wrap(sid, address, port)
  return setmetatable({ sid = sid, remoteAddress = address, remotePort = port, buffer = "", closed = false }, Conn)
end
net.wrap = wrap

-- One non-blocking read into the buffer: true when something arrived, otherwise nil, code.
function Conn:_fill(max)
  if self.closed then return nil, "closed" end
  local data, code, message = raw().receive(self.sid, max or 8192)
  if data then
    if data == "" then return nil, "empty" end
    self.active = os.clock()
    self.buffer = self.buffer .. data
    return true
  end
  return nil, code or "closed", message
end

function Conn:_await(condition, timeout)
  return net.wait(function()
    local result = pack(condition())
    if result[1] ~= nil or result[2] ~= nil then return true, table.unpack(result, 1, result.n) end
    return false
  end, timeout or self.idleTimeout)
end

--- Up to n bytes (default: whatever is available, at most 8 KiB).
function Conn:receive(n, timeout)
  n = n or 8192
  return self:_await(function()
    if self.buffer == "" then
      local ok, code, message = self:_fill(n)
      if not ok then
        if code == "empty" then return nil end
        return nil, code, message
      end
    end
    local data = self.buffer:sub(1, n)
    self.buffer = self.buffer:sub(n + 1)
    return data
  end, timeout)
end

--- One line without its CR LF. Lines longer than max fail with too_large.
function Conn:readLine(timeout, max)
  max = max or 8192
  local searched = 1
  return self:_await(function()
    while true do
      local at = self.buffer:find("\n", searched, true)
      if at then
        if at - 1 > max then return nil, "too_large", "line too long" end
        local line = self.buffer:sub(1, at - 1)
        self.buffer = self.buffer:sub(at + 1)
        if line:sub(-1) == "\r" then line = line:sub(1, -2) end
        return line
      end
      searched = #self.buffer + 1
      if #self.buffer > max + 1 then return nil, "too_large", "line too long" end
      local ok, code, message = self:_fill()
      if not ok then
        if code == "empty" then return nil end
        return nil, code, message
      end
    end
  end, timeout)
end

--- Exactly n bytes, or nil, code. The timeout covers the whole read.
function Conn:readExactly(n, timeout)
  local parts, have = {}, 0
  return self:_await(function()
    while true do
      if self.buffer ~= "" then
        local part = self.buffer:sub(1, n - have)
        self.buffer = self.buffer:sub(#part + 1)
        parts[#parts + 1] = part
        have = have + #part
      end
      if have >= n then return table.concat(parts) end
      local ok, code, message = self:_fill(math.min(n - have, 8192))
      if not ok then
        if code == "empty" then return nil end
        return nil, code, message
      end
    end
  end, timeout)
end

--- Send all of data, waiting while the peer's window is full. The timeout restarts on progress.
function Conn:send(data, timeout)
  if type(data) ~= "string" then error("data must be a string", 2) end
  local position = 1
  while position <= #data do
    local sent, code, message = self:_await(function()
      if self.closed then return nil, "closed", "connection closed" end
      local count, code, message = raw().send(self.sid, data:sub(position, position + 4095))
      if not count then return nil, code, message end
      if count == 0 then return nil end
      return count
    end, timeout or self.idleTimeout or 60)
    if not sent then return nil, code, message end
    position = position + sent
    self.active = os.clock()
  end
  return true
end

--- Half close: everything already sent is delivered, then the peer sees the end of the stream.
function Conn:shutdown()
  if self.closed then return true end
  return raw().shutdown(self.sid)
end

function Conn:close()
  if self.closed then return true end
  self:shutdown()
  self.closed = true
  raw().close(self.sid)
  return true
end

--- Graceful close: half close, discard input until the peer closes (or the timeout), then close.
function Conn:finish(timeout)
  if self.closed then return true end
  self:shutdown()
  local discarded = 0
  self:_await(function()
    while true do
      self.buffer = ""
      local ok, code = self:_fill()
      if not ok then
        if code == "empty" then return nil end
        return true
      end
      discarded = discarded + #self.buffer
      if discarded > 1048576 then return true end
    end
  end, timeout or 5)
  self.closed = true
  raw().close(self.sid)
  return true
end

local function isEstablished(info)
  local state = tostring(info.state or "")
  return state == "established" or state == "closing"
end

-- Why a connection which is no longer connecting failed: sending reports the stored error.
local function connectFailure(sid)
  local _, code = raw().send(sid, "")
  return code or "closed"
end

--- Open a stream to a name or address.
function net.connect(host, port, timeout)
  timeout = timeout or 10
  local address, code, message = net.resolve(host, { timeout = timeout })
  if not address then return nil, code, message end
  local sid
  sid, code, message = raw().connect(address, port)
  if not sid then return nil, code, message end
  if net.opened then net.opened(sid) end
  local ok
  ok, code, message = net.wait(function(event)
    if event and event[2] == sid then
      if event[1] == "trunkline_connected" then return true, true end
      if event[1] == "trunkline_closed" then return true, nil, event[3] or "closed", "connection failed" end
    end
    local info = raw().socket(sid)
    if not info then return true, nil, "closed", "connection failed" end
    if isEstablished(info) or info.writable then return true, true end
    if info.state == "closed" then return true, nil, connectFailure(sid), "connection failed" end
    return false
  end, timeout)
  if not ok then
    raw().close(sid)
    return nil, code, message
  end
  return wrap(sid, address, port)
end

---------------------------------------------------------------------------- datagrams
local Udp = {}
Udp.__index = Udp

function net.udp(port)
  local sid, bound, message = raw().datagramOpen(port)
  if not sid then return nil, bound, message end
  if net.opened then net.opened(sid) end
  return setmetatable({ sid = sid, port = bound }, Udp)
end

function Udp:send(address, port, data)
  return raw().datagramSend(self.sid, address, port, data)
end

--- address, port, data of the next datagram, or nil, code.
function Udp:receive(timeout)
  return net.wait(function()
    if self.closed then return true, nil, "closed" end
    local address, port, data = raw().datagramReceive(self.sid)
    if address then return true, address, port, data end
    if port ~= "empty" then return true, nil, port, data end
    return false
  end, timeout)
end

function Udp:close()
  if not self.closed then
    self.closed = true
    raw().close(self.sid)
  end
  return true
end

---------------------------------------------------------------------------- diagnostics
--- Returns {ok=true, rtt=ms, from=address}, or nil, code, message, from.
function net.ping(host, ttl, timeout)
  local address, code, message = net.resolve(host)
  if not address then return nil, code, message end
  local id
  id, code, message = raw().ping(address, ttl)
  if not id then return nil, code, message end
  return net.wait(function(event)
    if event and event[1] == "trunkline_ping" and event[2] == id then
      if event[3] then return true, { ok = true, rtt = event[4], from = event[5] } end
      return true, nil, event[4], "ping failed", event[5]
    end
    return false
  end, timeout or 5)
end

--- Returns the hop list, or nil, code, message, hops.
function net.trace(host, timeout)
  local address, code, message = net.resolve(host)
  if not address then return nil, code, message end
  local id
  id, code, message = raw().trace(address)
  if not id then return nil, code, message end
  return net.wait(function(event)
    if event and event[1] == "trunkline_trace" and event[2] == id then
      if event[4] then return true, nil, event[4], "trace stopped", event[3] end
      return true, event[3]
    end
    return false
  end, timeout or 20)
end

---------------------------------------------------------------------------- scheduler
--- Coroutine scheduler which forwards every event to every task, as `parallel` does, but accepts new
-- tasks while running.
function net.scheduler(onError)
  local scheduler = {}
  local tasks, pending, stopped = {}, {}, false

  local function resume(task, ...)
    local result = pack(coroutine.resume(task.co, ...))
    if not result[1] then
      task.dead = true
      local err = result[2]
      if err == "Terminated" then stopped = true end
      if onError then onError(err) else printError(tostring(err)) end
    elseif coroutine.status(task.co) == "dead" then
      task.dead = true
    else
      task.filter = result[2]
    end
  end

  local function startPending()
    while #pending > 0 and not stopped do
      local task = table.remove(pending, 1)
      tasks[#tasks + 1] = task
      resume(task, table.unpack(task.args, 1, task.args.n))
    end
  end

  local function prune()
    for i = #tasks, 1, -1 do
      if tasks[i].dead then table.remove(tasks, i) end
    end
  end

  function scheduler:spawn(fn, ...)
    pending[#pending + 1] = { co = coroutine.create(fn), args = pack(...) }
  end

  function scheduler:stop()
    stopped = true
    os.queueEvent("trunkline_wake")
  end

  function scheduler:run()
    stopped = false
    startPending()
    prune()
    while not stopped and (#tasks > 0 or #pending > 0) do
      local event = pack(os.pullEventRaw())
      if event[1] == "terminate" then error("Terminated", 0) end
      for i = 1, #tasks do
        local task = tasks[i]
        if stopped then break end
        if not task.dead and (task.filter == nil or task.filter == event[1]) then
          resume(task, table.unpack(event, 1, event.n))
        end
      end
      startPending()
      prune()
    end
  end

  return scheduler
end

---------------------------------------------------------------------------- servers
--- Accept connections on a port and run handler(conn) in its own coroutine.
-- Options: maxClients (8), maxPerAddress (maxClients less two, at least half), idleTimeout (60), onError, backlog,
-- scheduler (join an existing one). When every slot is taken, a newcomer from an address which holds fewer
-- connections than the busiest one displaces that address's longest idle connection.
function net.serve(port, handler, options)
  options = options or {}
  local maxClients = options.maxClients or 8
  local idleTimeout = options.idleTimeout or 60
  local maxPerAddress = options.maxPerAddress or math.max(math.ceil(maxClients / 2), maxClients - 2)
  local listener, code, message = raw().listen(port, options.backlog)
  if not listener then return nil, code, message end

  local scheduler = options.scheduler or net.scheduler(options.onError)
  local connections, count, closed = {}, 0, false
  local server = { port = port }

  function server.close()
    if closed then return end
    closed = true
    raw().close(listener)
    for conn in pairs(connections) do conn:close() end
  end

  -- Connections held by each address.
  local held = {}

  local function release(conn)
    if not connections[conn] then return end
    connections[conn] = nil
    count = count - 1
    local address = conn.remoteAddress
    held[address] = held[address] > 1 and held[address] - 1 or nil
  end

  -- A free slot for a connection from this address, making one if that is fair. False to refuse it.
  local function admit(address)
    local mine = held[address] or 0
    if mine >= maxPerAddress then return false end
    if count < maxClients then return true end
    local busiest = 0
    for _, number in pairs(held) do busiest = math.max(busiest, number) end
    if mine >= busiest then return false end
    local idlest
    for conn in pairs(connections) do
      if held[conn.remoteAddress] == busiest and (not idlest or conn.active < idlest.active) then idlest = conn end
    end
    release(idlest)
    idlest:close()
    return true
  end

  scheduler:spawn(function()
    while not closed do
      local sid, address, remotePort = net.wait(function()
        if closed then return true end
        local sid, address, remotePort = raw().accept(listener)
        if sid then return true, sid, address, remotePort end
        if address ~= "empty" then return true, nil, address end
        return false
      end)
      if not sid then
        if not closed and options.onError then options.onError("accept failed: " .. tostring(address)) end
        break
      end
      if not admit(address) then
        raw().close(sid)
      else
        local conn = wrap(sid, address, remotePort)
        conn.idleTimeout = idleTimeout
        conn.active = os.clock()
        connections[conn] = true
        count = count + 1
        held[address] = (held[address] or 0) + 1
        scheduler:spawn(function()
          local ok, err = pcall(handler, conn)
          if not ok and options.onError then options.onError(err) end
          conn:finish(10)
          release(conn)
        end)
      end
    end
  end)

  if options.scheduler then return server end
  local ok, err = pcall(scheduler.run, scheduler)
  server.close()
  if not ok then error(err, 0) end
  return true
end

return net
