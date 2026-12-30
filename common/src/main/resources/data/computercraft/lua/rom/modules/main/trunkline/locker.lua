-- trunkline.locker: the codes of a locker, from a computer next to it or over the network.
-- Both give the same functions; slots are 1 to 6. Failures return nil, code, message.
local net = require("trunkline.net")
local json = require("trunkline.json")
local items = require("trunkline.items")

local locker = {}

locker.PORT = 5075
--- How long one answer is waited for, in seconds, and how often a lost packet is sent again.
locker.TIMEOUT = 2
locker.TRIES = 3

--- What a slot of a listing holds, as words for people: "3 Apple, 1 Iron ingot", or "Empty".
function locker.contents(row)
  local out = {}
  for i, thing in ipairs(row.items) do out[i] = thing.count .. " " .. items.pretty(thing.name) end
  -- A long listing names only the first things of each slot.
  if row.more then out[#out + 1] = row.more .. " more" end
  return #out > 0 and table.concat(out, ", ") or "Empty"
end

local function crypto()
  local api = _G.trunkline
  if not api then error("Trunkline is not available on this computer", 3) end
  return api.crypto
end

--- A locker which touches this computer or hangs on its cable: side is a peripheral name.
function locker.wrap(side)
  if not peripheral.isPresent(side) or not peripheral.hasType(side, "trunkline_locker") then
    return nil, "not_found", "there is no locker on " .. tostring(side)
  end
  local device = peripheral.wrap(side)
  local out = {}
  for _, name in ipairs({ "slots", "setCode", "clearCode", "keepCode", "find", "load" }) do
    out[name] = function(...) return device[name](...) end
  end
  return out
end

local function proof(key, kind, nonce, body)
  local api = crypto()
  return api.toHex(api.hmacSha256(key, table.concat({ "trunkline-locker-v1", kind, nonce, body }, "\n")))
end

-- Sends the message until an answer to it arrives: one of the types in wanted, with its id.
local function ask(socket, address, message, wanted)
  local data = json.encode(message)
  for _ = 1, locker.TRIES do
    local sent, code, why = socket:send(address, locker.PORT, data)
    if not sent then return nil, code, why end
    local deadline = os.clock() + locker.TIMEOUT
    while os.clock() < deadline do
      local from, port, got = socket:receive(math.max(0.05, deadline - os.clock()))
      if not from then break end
      local answer = from == address and port == locker.PORT and json.decode(got, 8192)
      if type(answer) == "table" and answer.trunkline == "locker" and answer.id == message.id
          and wanted[answer.t] then
        return answer
      end
    end
  end
  return nil, "timeout", "the locker does not answer"
end

local function exchange(address, key, call)
  local socket, code, why = net.udp()
  if not socket then return nil, code, why end
  local id = math.random(1, 2000000000)
  local function finish(...)
    socket:close()
    return ...
  end
  local hello, failed, detail = ask(socket, address, { trunkline = "locker", t = "hello", id = id }, { nonce = true })
  if not hello then return finish(nil, failed, detail) end
  local body = json.encode(call)
  local answer
  answer, failed, detail = ask(socket, address, { trunkline = "locker", t = "call", id = id, nonce = hello.nonce,
    body = body, proof = proof(key, "call", hello.nonce, body) }, { reply = true, refused = true })
  if not answer then return finish(nil, failed, detail) end
  if answer.t == "refused" then return finish(nil, "denied", "the locker refused the key") end
  if type(answer.body) ~= "string" or answer.proof ~= proof(key, "reply", hello.nonce, answer.body) then
    return finish(nil, "denied", "the answer was not from a locker with this key")
  end
  local reply = json.decode(answer.body, 8192)
  if type(reply) ~= "table" then return finish(nil, "invalid", "not an answer") end
  if not reply.ok then return finish(nil, reply.code, reply.message) end
  return finish(reply.result)
end

--- A locker over the network: its address or name, and the key from the owner's screen.
function locker.connect(host, key)
  if type(host) ~= "string" or type(key) ~= "string" or key == "" then
    return nil, "invalid", "locker.connect needs an address and the key"
  end
  local address, code, why = net.resolve(host)
  if not address then return nil, code, why end
  key = key:upper():gsub("[%s%-]", "")
  local function call(message) return exchange(address, key, message) end
  return {
    slots = function() return call({ op = "slots" }) end,
    setCode = function(slot, code) return call({ op = "setCode", slot = slot, code = code }) end,
    clearCode = function(slot) return call({ op = "clearCode", slot = slot }) end,
    keepCode = function(slot, on) return call({ op = "keepCode", slot = slot, on = on }) end,
    find = function(code) return call({ op = "find", code = code }) end,
    load = function() return nil, "unsupported", "things are loaded only by a computer at the locker" end,
  }
end

return locker
