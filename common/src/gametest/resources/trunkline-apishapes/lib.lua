-- What every computer of ApiShapesGameTests starts with: it records what peripherals return and which events are
-- queued, and writes both to record.json for the test to compare with the API reference.
local record = { calls = {}, events = {} }

local function copy(value)
  if type(value) ~= "table" then return value end
  local out = {}
  for key, one in pairs(value) do out[key] = copy(one) end
  return out
end

local wrapped = {}

local function wrap(kind, target)
  wrapped[#wrapped + 1] = { kind = kind, target = target }
  return setmetatable({}, { __index = function(_, name)
    return function(...)
      local result = table.pack(target[name](...))
      record.calls[#record.calls + 1] = { type = kind, name = name, value = copy(result[1]),
        code = result[1] == nil and result[2] or nil }
      return table.unpack(result, 1, result.n)
    end
  end })
end

local function device(kind)
  return wrap(kind, assert(peripheral.find(kind), "no " .. kind))
end

-- A call which must not fail. Nil without a code is an answer.
local function ok(...)
  local value, code, message = ...
  if value == nil and code ~= nil then error(tostring(code) .. ": " .. tostring(message), 2) end
  return ...
end

-- Waits for a condition, at most `seconds`.
local function await(what, condition, seconds)
  local deadline = os.clock() + (seconds or 120)
  while true do
    local value = condition()
    if value then return value end
    if os.clock() > deadline then error("waited too long for " .. what, 2) end
    sleep(0.25)
  end
end

-- Tells the test where this computer is, and waits until it writes the file.
local function stage(name)
  os.setComputerLabel("at " .. name)
  -- The values are a table; a file being written is read again.
  return await(name, function()
    local file = fs.exists("go_" .. name) and fs.open("go_" .. name, "r")
    if not file then return nil end
    local text = file.readAll()
    file.close()
    return textutils.unserialise(text)
  end, 240)
end

-- The name and the colour of its own which every Trunkline block has.
local function label(each)
  ok(each.set({ name = "Shed", accent = 0x30C060 }))
  ok(each.info())
end

local function collect()
  while true do
    local event = table.pack(os.pullEventRaw())
    if type(event[1]) == "string" and event[1]:sub(1, 10) == "trunkline_" then
      local args = {}
      for i = 2, event.n do args[tostring(i - 1)] = copy(event[i]) end
      record.events[#record.events + 1] = { name = event[1], args = args }
    end
  end
end

local function run(body)
  local fine, problem = pcall(parallel.waitForAny, collect, function()
    body()
    -- What every block has, asked of each; some refuse, which is recorded too. The router's are asked beside it.
    for _, each in ipairs(wrapped) do
      for name, args in pairs({ set = { {} }, access = {}, requestAccess = { "shape", {} },
          removeAccess = { 99999 } }) do
        if each.target[name] and each.kind ~= "trunkline_router" then
          local result = table.pack(each.target[name](table.unpack(args)))
          record.calls[#record.calls + 1] = { type = each.kind, name = name, value = copy(result[1]),
            code = result[1] == nil and result[2] or nil }
        end
      end
    end
    sleep(1)
  end)
  local file = fs.open("record.json", "w")
  file.write(textutils.serialiseJSON(record))
  file.close()
  if not fine then
    local out = fs.open("error.txt", "w")
    out.write(tostring(problem))
    out.close()
  end
  os.setComputerLabel(fine and "done" or "failed")
end
