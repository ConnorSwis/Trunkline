-- trunkline.relay: redstone through a network relay, from a computer next to it or over the network.
-- Both give the same functions. Sides are "top", "bottom", "front", "back", "left" and "right", seen from the
-- relay's front; a power is 0 to 15. Failures return nil, code, message.
local net = require("trunkline.net")
local json = require("trunkline.json")

local relay = {}

relay.PORT = 5091
relay.SIDES = { "top", "bottom", "front", "back", "left", "right" }
--- How long one answer is waited for, in seconds, and how often a lost packet is sent again.
relay.TIMEOUT = 2
relay.TRIES = 3

local function crypto()
  local api = _G.trunkline
  if not api then error("Trunkline is not available on this computer", 3) end
  return api.crypto
end

--- A relay which touches this computer or hangs on its cable: side is a peripheral name.
function relay.wrap(side)
  if not peripheral.isPresent(side) or not peripheral.hasType(side, "trunkline_relay") then
    return nil, "not_found", "there is no relay on " .. tostring(side)
  end
  local device = peripheral.wrap(side)
  local out = {}
  function out.input(of) return device.getInput(of) end
  function out.output(of, power)
    if power == nil then return device.getOutput(of) end
    local done, code, why = device.setOutput(of, power)
    if done == nil and code then return nil, code, why end
    return power
  end
  function out.status()
    local outputs = {}
    for _, of in ipairs(relay.SIDES) do
      local power, code, why = device.getOutput(of)
      if not power then return nil, code, why end
      outputs[of] = power
    end
    local inputs, code, why = device.getInputs()
    if not inputs then return nil, code, why end
    return { inputs = inputs, outputs = outputs }
  end
  function out.name()
    return nil, "unsupported", "the name of a relay is read over the network"
  end
  return out
end

local function proof(key, kind, nonce, body)
  local api = crypto()
  return api.toHex(api.hmacSha256(key, table.concat({ "trunkline-relay-v1", kind, nonce, body }, "\n")))
end

-- Sends the message until an answer to it arrives: one of the types in wanted, with its id.
local function ask(socket, address, message, wanted)
  local data = json.encode(message)
  for _ = 1, relay.TRIES do
    local sent, code, why = socket:send(address, relay.PORT, data)
    if not sent then return nil, code, why end
    local deadline = os.clock() + relay.TIMEOUT
    while os.clock() < deadline do
      local from, port, got = socket:receive(math.max(0.05, deadline - os.clock()))
      if not from then break end
      local answer = from == address and port == relay.PORT and json.decode(got, 8192)
      if type(answer) == "table" and answer.trunkline == "relay" and answer.id == message.id
          and wanted[answer.t] then
        return answer
      end
    end
  end
  return nil, "timeout", "the relay does not answer; it answers only when its chunk has been loaded since the "
    .. "server started"
end

local function exchange(address, key, call)
  local socket, code, why = net.udp()
  if not socket then return nil, code, why end
  local id = math.random(1, 2000000000)
  local function finish(...)
    socket:close()
    return ...
  end
  local hello, failed, detail = ask(socket, address, { trunkline = "relay", t = "hello", id = id }, { nonce = true })
  if not hello then return finish(nil, failed, detail) end
  local body = json.encode(call)
  local answer
  answer, failed, detail = ask(socket, address, { trunkline = "relay", t = "call", id = id, nonce = hello.nonce,
    body = body, proof = proof(key, "call", hello.nonce, body) }, { reply = true, refused = true })
  if not answer then return finish(nil, failed, detail) end
  if answer.t == "refused" then return finish(nil, "denied", "the relay refused the key") end
  if type(answer.body) ~= "string" or answer.proof ~= proof(key, "reply", hello.nonce, answer.body) then
    return finish(nil, "denied", "the answer was not from a relay with this key")
  end
  local reply = json.decode(answer.body, 8192)
  if type(reply) ~= "table" then return finish(nil, "invalid", "not an answer") end
  if not reply.ok then return finish(nil, reply.code, reply.message) end
  return finish(reply.result)
end

--- A relay over the network: its address or name, and the key from the owner's screen.
function relay.open(host, key)
  if type(host) ~= "string" or type(key) ~= "string" or key == "" then
    return nil, "invalid", "relay.open needs an address and the key"
  end
  local address, code, why = net.resolve(host)
  if not address then return nil, code, why end
  key = key:upper():gsub("[%s%-]", "")
  local function call(message) return exchange(address, key, message) end
  return {
    input = function(side) return call({ op = "input", side = side }) end,
    output = function(side, power) return call({ op = "output", side = side, power = power }) end,
    status = function() return call({ op = "status" }) end,
    name = function(new) return call({ op = "name", name = new }) end,
  }
end

return relay
