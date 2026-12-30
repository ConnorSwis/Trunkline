-- Helpers shared by the mail suites.
local net = require("trunkline.net")
local json = require("trunkline.json")
local mail = require("trunkline.mail")

local passwords = {
  ["alice@a.craft"] = "alice-secret", ["carol@a2.craft"] = "carol-secret", ["bob@b.craft"] = "bob-secret",
  ["small@b.craft"] = "small-secret", ["noisy@b.craft"] = "noisy-secret",
}

-- Run work(session) on a fresh login.
function as(address, work)
  local session, code, message = mail.open(address)
  if not session then error("connect " .. address .. ": " .. tostring(code) .. " " .. tostring(message), 2) end
  local login
  login, code, message = session:login(passwords[address])
  if not login then
    session:close()
    error("login " .. address .. ": " .. tostring(code) .. " " .. tostring(message), 2)
  end
  local ok, result = pcall(work, session)
  session:close()
  if not ok then error(result, 0) end
  return result
end

function send(from, draft)
  return as(from, function(session)
    local reply, code, message = session:submit(draft)
    if not reply then error("submit: " .. tostring(code) .. " " .. tostring(message), 0) end
    return reply
  end)
end

-- Messages in a folder with exactly this subject, newest first.
function find(address, folder, subject)
  return as(address, function(session)
    local out = {}
    for _, item in ipairs(truthy(session:list(folder)).messages) do
      if item.subject == subject then out[#out + 1] = item end
    end
    return out
  end)
end

function await(address, folder, subject, timeout)
  local deadline = os.clock() + (timeout or 20)
  while true do
    local found = find(address, folder, subject)
    if #found > 0 then
      return as(address, function(session) return truthy(session:fetch(folder, found[1].uid)) end), #found
    end
    if os.clock() > deadline then error("no '" .. subject .. "' in " .. address .. " " .. folder, 2) end
    sleep(0.5)
  end
end

-- A raw connection to a server: request(table or line) returns the decoded reply.
function raw(host)
  local conn = truthy(net.connect(host, 25, 10), "connect")
  return conn, function(value)
    local line = type(value) == "string" and value or mail.encode(value)
    if not conn:send(line .. "\n", 10) then return nil end
    local text = conn:readLine(15, 65536)
    return text and json.decode(text)
  end
end
