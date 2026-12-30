local store = require("trunkline.store")
host("net.craft")
-- A router which keeps one record for each device and knows each computer by its address.
records = {}
local receipts = {}
local function id(what)
  if what:find("^device%-") then return what end
  return "device-" .. what
end
local function row(device)
  local record = records[device]
  local out = { deviceId = device, service = record ~= nil, state = record and "active" or "open" }
  for k, v in pairs(record or {}) do out[k] = v end
  return out
end
local router = {
  device = function(what) return row(id(what)) end,
  devices = function()
    local out = {}
    for device in pairs(records) do out[#out + 1] = row(device) end
    return { devices = out }
  end,
  unlock = function(password) return password == "router-secret" end,
  rules = function() return { open = false } end,
  setRules = function() return true end,
  receipt = function(request) return receipts[request] end,
  -- As the router does it: once per request id, adding to what is running.
  setDevice = function(device, changes, options)
    local request = options and options.requestId
    if request and receipts[request] then return row(device) end
    if changes.service == false then records[device] = nil return row(device) end
    local record = records[device] or { bytes = false, ends = false }
    for k, v in pairs(changes) do
      if k ~= "addBytes" and k ~= "addSeconds" then record[k] = v end
    end
    if changes.addBytes then record.bytes = (record.bytes or 0) + changes.addBytes end
    if changes.addSeconds then
      record.ends = math.max(os.epoch("utc"), record.ends or 0) + changes.addSeconds * 1000
    end
    records[device] = record
    if request then receipts[request] = { requestId = request, deviceId = device } end
    return row(device)
  end,
}
local find = peripheral.find
peripheral.find = function(kind) if kind == "trunkline_router" then return router end return find(kind) end
store.writeTable("/etc/isp.cfg", { domain = "net.craft", name = "My Net", bank = "bank.craft", account = "net",
  password = "router-secret", owner = "sam",
  plans = { { name = "Small", price = 1, rate = 20000, allowance = 500000, minutes = 60 } } })
require("trunkline.web").users("/srv/isp/staff"):register("sam", "sam-secret")
parallel.waitForAll(control, function() tab("/rom/examples/business/isp/isp.lua") end, function()
  os.pullEvent("start_agent")
  shell.run("desk", "agent")
end)
