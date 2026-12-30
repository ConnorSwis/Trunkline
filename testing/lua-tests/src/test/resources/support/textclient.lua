-- A scriptable datagram client written from the contract (ui.md section 4, protocols.md), without the
-- phone library: Java sends chunks of Lua which run one at a time on this computer. EXCHANGE is set by
-- the chunk which configures the computer.
local net = require("trunkline.net")
local json = require("trunkline.json")
local auth = require("trunkline.auth")

local env = setmetatable({ require = require, shell = shell, harness = harness }, { __index = _ENV })
local socket = assert(net.udp(6000))
local serial = 0
env.inbox = {}

function env.id()
  serial = serial + 1
  return ("%08x-%04x-%04x"):format(os.getComputerID(), math.floor(os.clock() * 20) % 65536, serial)
end

function env.raw(message, port, address)
  assert(socket:send(address or EXCHANGE, port or 5060,
    type(message) == "string" and message or json.encode(message)))
end

-- The next datagram as a table, with where it came from, or nil.
local function read(timeout)
  local address, port, data = socket:receive(timeout)
  if not address then return nil end
  return json.decode(data, 8192), address, port
end

--- Send a request to the exchange until it is answered.
function env.rpc(message, timeout)
  local deadline = os.clock() + (timeout or 16)
  while os.clock() < deadline do
    env.raw(message)
    local resend = os.clock() + 1
    while os.clock() < resend do
      local reply, address = read(resend - os.clock())
      if reply and address == EXCHANGE then
        if reply.m == "MESSAGE" then env.inbox[#env.inbox + 1] = reply
        elseif reply.call == message.call and reply.seq == message.seq then return reply end
      end
    end
  end
  error("no answer to " .. message.m, 2)
end

function env.signup(secret, account)
  local record = assert(auth.register(secret, 1000))
  return env.rpc({ v = 1, m = "SIGNUP", call = env.id(), seq = 1, account = account, salt = record.salt,
    iterations = record.iterations, verifier = record.verifier })
end

function env.register(number, domain, account, password)
  local first = { v = 1, m = "REGISTER", call = env.id(), seq = 1, from = number .. "@" .. domain, to = domain,
    account = account }
  local reply = env.rpc(first)
  if reply.m ~= "CHALLENGE" then return reply end
  first.seq, first.nonce = 2, reply.nonce
  first.proof = auth.respond(password, reply.salt, reply.iterations, "phone", reply.server, account, reply.nonce)
  return env.rpc(first)
end

function env.text(from, to, text, id)
  return env.rpc({ v = 1, m = "MESSAGE", call = env.id(), seq = 1, id = id or env.id(), from = from, to = to,
    text = text, sentAt = os.epoch("utc") })
end

--- The next message the exchange delivers, acknowledged; repeats of earlier ones are skipped.
local had = {}
function env.expect(timeout)
  local deadline = os.clock() + (timeout or 20)
  while os.clock() < deadline do
    local message = table.remove(env.inbox, 1)
    if not message then
      local got, address = read(deadline - os.clock())
      if got and address == EXCHANGE and got.m == "MESSAGE" then message = got end
    end
    if message then
      env.raw({ v = 1, m = "OK", call = message.call, seq = message.seq, id = message.id })
      if not had[message.from .. message.id] then
        had[message.from .. message.id] = true
        return message
      end
    end
  end
  error("no message arrived", 2)
end

--- Throw away what has arrived so far.
function env.drain()
  env.inbox = {}
  while socket:receive(0.2) do end
end

harness.put("agent", true)
while true do
  local _, id, code = os.pullEvent("test_run")
  local chunk, problem = load(code, "=step", "t", env)
  local ok, result = false, problem
  if chunk then ok, result = pcall(chunk) end
  harness.put("result" .. id, ok and "ok" or tostring(result))
end
