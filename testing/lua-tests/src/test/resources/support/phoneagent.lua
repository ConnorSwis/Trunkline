-- A scriptable telephone user: Java sends chunks of Lua which run one at a time on this computer.
local phone = require("trunkline.phone")

local env = setmetatable({ phone = phone, require = require, shell = shell }, { __index = _ENV })

--- Wait for a phoneState() which satisfies the predicate.
function env.await(predicate, timeout, what)
  local deadline = os.clock() + (timeout or 20)
  local status
  repeat
    status = phone.state()
    if predicate(status) then return status end
    os.sleep(0.1)
  until os.clock() > deadline
  error("phone never " .. (what or "matched") .. ": " .. textutils.serialise(status), 2)
end

function env.state(wanted, timeout)
  return env.await(function(s) return s.state == wanted end, timeout, "was " .. wanted)
end

function env.ended(reason, timeout)
  local status = env.await(function(s) return s.state == "ended" or s.state == "busy" end, timeout, "ended")
  assert(status.reason == reason, "ended with " .. tostring(status.reason) .. ", not " .. reason)
  return status
end

function env.setup(settings)
  assert(phone.configure(settings))
end

function env.registered(timeout)
  env.await(function(s) return s.registered end, timeout, "registered")
end

--- Wait until the previous call has left the screen.
function env.idle()
  phone.hangup()
  env.state("idle")
end

harness.put("agent", true)
while true do
  local _, id, code = os.pullEvent("test_run")
  local chunk, problem = load(code, "=step", "t", env)
  local ok, result = false, problem
  if chunk then ok, result = pcall(chunk) end
  harness.put("result" .. id, ok and "ok" or tostring(result))
end
