-- Shared by the journey programs (scripts/server-test/journeys.py puts it at /journey.lua). Uses only public
-- library functions, as a player's own program would.
local journey = {}

function journey.ok(value, ...)
  if value == nil or value == false then
    local parts = {}
    for _, part in ipairs({ ... }) do parts[#parts + 1] = tostring(part) end
    error(table.concat(parts, " "), 2)
  end
  return value
end

function journey.address()
  for _ = 1, 240 do
    local eth = trunkline.interfaces().eth0
    if eth and eth.address then return eth.address end
    sleep(0.5)
  end
  error("no address")
end

--- Registers a domain, points it at this computer and makes its certificate.
function journey.secureName(domain)
  local registry = require("trunkline.registry")
  if not registry.loadKey(domain) then
    local done
    for _ = 1, 60 do
      done = registry.register(domain)
      if done then break end
      sleep(2)
    end
    journey.ok(done, "could not register " .. domain)
  end
  local record = journey.ok(require("trunkline.dnsserver").record(
    { name = "@", type = "A", value = journey.address() }, domain))
  journey.ok(registry.setRecords(domain, { record }))
  local secure = require("trunkline.secure")
  if not secure.loadCert(domain) then journey.ok(secure.newCert(domain)) end
end

function journey.read(path)
  local file = fs.open(path, "r")
  if not file then return nil end
  local text = file.readAll()
  file.close()
  return text
end

function journey.write(path, text)
  local file = journey.ok(fs.open(path, "w"))
  file.write(text)
  file.close()
end

function journey.json(value) return textutils.serialiseJSON(value) end

--- The first peripheral whose type contains the word, or nil.
function journey.device(word)
  for _, name in ipairs(peripheral.getNames()) do
    if peripheral.getType(name):find(word, 1, true) then return peripheral.wrap(name), name end
  end
end

return journey
