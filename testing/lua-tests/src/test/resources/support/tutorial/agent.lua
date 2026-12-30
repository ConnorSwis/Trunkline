-- One computer of the provider tutorial. The test sends it pieces of Lua, which run one at a time. The blocks of the
-- pages are in /guide.
local net = require("trunkline.net")
local http = require("trunkline.http")

local env = setmetatable({ require = require, shell = shell }, { __index = _ENV })

-- The card in the drive beside the exchange: what would be written to it is kept in `written`.
_G.trunkline_sim = {
  read = function() return { id = "", blank = true, number = "", wifi = {} } end,
  write = function(_, card)
    env.written = card
    return "card-1"
  end,
}

local function read(name)
  local handle = assert(fs.open("/guide/" .. (name:gsub("/", "_")), "r"), name)
  local text = handle.readAll()
  handle.close()
  return text
end

-- The words of the command block `name`, which holds one command.
function env.words(name)
  local out = {}
  for word in read(name):gmatch("%S+") do out[#out + 1] = word end
  return out
end

-- Runs each line of a command block as typed and gives what was printed.
function env.run(name)
  local out = {}
  for line in read(name):gmatch("[^\n]+") do
    local words = {}
    -- "quoted words" stay together, as the shell takes them.
    for word in line:gmatch("%S+") do words[#words + 1] = word end
    out[#out + 1] = output(table.unpack(words))
  end
  return table.concat(out, "\n")
end

-- Puts a file block of the page where the page says.
function env.save(path)
  if fs.getDir(path) ~= "" then fs.makeDir("/" .. fs.getDir(path)) end
  local handle = assert(fs.open("/" .. path, "w"))
  handle.write(read(path))
  handle.close()
end

function env.squash(text) return (text:gsub("%s+", " ")) end

function env.label(name) os.setComputerLabel(name) end

function env.addressed(prefix)
  waitUntil("an address " .. prefix, function()
    local address = net.localAddress()
    return address and address:sub(1, #prefix) == prefix
  end, 60)
end

function env.pings(address)
  waitUntil("an answer from " .. address, function() return net.ping(address, 16, 2) ~= nil end, 30)
end

-- Waits until `address` answers, or until it no longer does.
function env.eventually(address, answers)
  waitUntil(address .. (answers and " to answer" or " not to answer"), function()
    return (net.ping(address, 16, 2) ~= nil) == answers
  end, 30)
end

function env.running(name)
  waitUntil(name, function()
    local each = require("trunkline.service").status().services[name]
    return each and each.state == "running"
  end, 30)
  sleep(2)
end

function env.web(method, url, form)
  local response, code, message = http.request({ url = url, method = method, timeout = 20,
    body = form and http.buildQuery(form) or nil,
    headers = form and { ["Content-Type"] = "application/x-www-form-urlencoded" } or nil })
  if not response then error(method .. " " .. url .. ": " .. tostring(code) .. " " .. tostring(message), 2) end
  return response.body
end

harness.put("ready", true)
while true do
  local _, id, code = os.pullEvent("test_run")
  local body, problem = load(code, "=step", "t", env)
  local ok = false
  if body then ok, problem = pcall(body) end
  harness.put("result" .. id, ok and "ok" or tostring(problem))
end
