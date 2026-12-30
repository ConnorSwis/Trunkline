-- trunkline.wire: the framing of the provider protocols (docs/protocols/README.md). One JSON object per line, at most
-- 8 KiB, on a stream. Every message has v = 1; a request has op and id; its reply repeats the id and says ok, or
-- ok = false with code and message. It is a helper for programs; it holds no accounts and decides nothing.
--
--   local peer = wire.new(conn)                         -- a net or secure connection
--   local reply, code, message = peer:request("status")  -- client side
--   local request = peer:receive()                       -- server side
--   peer:reply(request, { plan = "home" })  or  peer:fail(request, "denied", "wrong password")
--
-- Failures are nil, code, message.

local json = require("trunkline.json")

local wire = {}

wire.VERSION = 1
wire.MAX = 8192  -- bytes of one line, without the line end
wire.TIMEOUT = 10 -- seconds to wait for a reply

--- A new request id: 16 random hex characters. Also good as an order id.
function wire.newId()
  local crypto = _G.trunkline.crypto
  return crypto.toHex(crypto.randomBytes(8))
end

--- The line for a message, without the line end.
function wire.encode(message)
  if message.v == nil then message.v = wire.VERSION end
  local line = json.encode(message)
  if not line then return nil, "bad_request", "message cannot be encoded" end
  if #line > wire.MAX then return nil, "too_large", "message is over 8 KiB" end
  return line
end

--- The message of a line, checked: v = 1, an id of 1..64 characters, op a short word if present.
function wire.decode(line)
  local message = json.decode(line, wire.MAX)
  if not message then return nil, "bad_request", "not a JSON object of at most 8 KiB" end
  if message.v ~= wire.VERSION then return nil, "unsupported_version", "this program speaks version 1" end
  if type(message.id) ~= "string" or #message.id < 1 or #message.id > 64 then
    return nil, "bad_request", "id is a string of 1 to 64 characters"
  end
  if message.op ~= nil and (type(message.op) ~= "string" or #message.op > 32) then
    return nil, "bad_request", "op is a short string"
  end
  return message
end

local Peer = {}
Peer.__index = Peer

--- options: timeout (10).
function wire.new(conn, options)
  return setmetatable({ conn = conn, timeout = options and options.timeout or wire.TIMEOUT }, Peer)
end

function Peer:send(message)
  local line, code, reason = wire.encode(message)
  if not line then return nil, code, reason end
  return self.conn:send(line .. "\n", self.timeout)
end

--- The next message. A line which is not one gives nil and why; send that with refuse() and close.
function Peer:receive(timeout)
  local line, code, reason = self.conn:readLine(timeout or self.timeout, wire.MAX)
  if not line then return nil, code, reason end
  return wire.decode(line)
end

--- Sends a request and waits for its reply. A reply with ok = false gives nil, its code and message.
-- fields.id repeats an earlier id.
function Peer:request(op, fields, timeout)
  local message = {}
  for key, value in pairs(fields or {}) do message[key] = value end
  message.op, message.id = op, message.id or wire.newId()
  local ok, code, reason = self:send(message)
  if not ok then return nil, code, reason end
  local deadline = os.clock() + (timeout or self.timeout)
  repeat
    local reply
    reply, code, reason = self:receive(math.max(0.05, deadline - os.clock()))
    if not reply then return nil, code, reason end
    if reply.id == message.id and reply.op == nil then
      if reply.ok == true then return reply end
      return nil, tostring(reply.code or "bad_request"), tostring(reply.message or "refused")
    end
  until os.clock() >= deadline
  return nil, "timeout", "no reply"
end

function Peer:reply(request, fields)
  local message = {}
  for key, value in pairs(fields or {}) do message[key] = value end
  message.id, message.ok, message.op = request.id, true, nil
  return self:send(message)
end

function Peer:fail(request, code, reason)
  return self:send({ id = request.id, ok = false, code = code, message = reason })
end

--- Answers a line which could not be read; id "0" stands for the unknown one.
function Peer:refuse(code, reason)
  return self:send({ id = "0", ok = false, code = code, message = reason })
end

function Peer:close()
  return self.conn:close()
end

--- One page of a list for a reply: the entries after number `after` (0 to start) which fit, at most `limit` (50) and
-- about 6 KiB, and the number to ask with next, or nil at the end.
function wire.page(list, after, limit)
  local first = math.max(0, math.floor(tonumber(after) or 0)) + 1
  local out, size, i = {}, 0, first
  while i <= #list and #out < (limit or 50) do
    local text = json.encode({ list[i] })
    size = size + (text and #text or 0)
    if size > 6144 and #out > 0 then break end
    out[#out + 1], i = list[i], i + 1
  end
  return out, i <= #list and i - 1 or nil
end

--- All pages of a request whose replies hold `field` and `next`; at most 100 pages.
function wire.collect(peer, op, fields, field)
  local all, after = {}, 0
  for _ = 1, 100 do
    local request = {}
    for key, value in pairs(fields or {}) do request[key] = value end
    request.after = after
    local reply, code, reason = peer:request(op, request)
    if not reply then return nil, code, reason end
    for _, entry in ipairs(type(reply[field]) == "table" and reply[field] or {}) do all[#all + 1] = entry end
    if type(reply.next) ~= "number" or reply.next <= after then return all end
    after = reply.next
  end
  return all
end

return wire
