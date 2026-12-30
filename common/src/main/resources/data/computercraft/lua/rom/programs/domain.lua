-- domain: register and manage domain names.
local ui = require("trunkline.ui")

local argv, flags = ui.args({ ... }, { server = true, ttl = true })

local function usage()
  print("Usage: domain <cmd> <name>")
  print(" check info register")
  print(" set <name> <host> <type>")
  print("     <value..>  (@=domain)")
  print(" add <same as set>")
  print(" unset <name> <host> [type]")
  print(" records <name>")
  print(" ns <name> <host> <ip> ..")
  print(" renew release")
  print(" key <name>")
  print(" transfer <name> <key>")
  print("--server <address>")
  print("--ttl <seconds> for set")
end

local command, domain = argv[1], argv[2]
if flags.help or not command or not domain then
  usage()
  return
end
if not ui.requireNetwork() then return end

local registry = require("trunkline.registry")
local dnsserver = require("trunkline.dnsserver")
local dns = require("trunkline.dns")

local name = dns.parseName(domain)
if not name then
  ui.fail(domain .. " is not a valid name", "invalid", "Use letters, digits and hyphens, like acme.craft.")
  return
end
local options = { server = flags.server }

local function failed(code, message)
  local hint
  if code == "exists" then hint = "Pick another name."
  elseif code == "not_found" then hint = "Check the name; 'domain register' claims it."
  elseif code == "denied" then hint = "Only the computer holding the key can change it."
  elseif code == "invalid" then hint = "Check the values; 'domain' shows the forms."
  elseif code == "timeout" or code == "unreachable" or code == "refused" or code == "no_route" then
    hint = "Check the connection to the Registry Node."
  end
  ui.fail(tostring(message), code, hint)
end

local function describe(rr)
  return rr.n .. " " .. rr.t .. " " .. tostring(rr.a or rr.s or ((rr.p and rr.p .. " " or "")
    .. (rr.port and (rr.w .. " " .. rr.port .. " ") or "") .. rr.d))
end

-- A reply of 'check' or 'info', a line a fact and nothing for what is empty.
local function show(reply)
  local keys = {}
  for key, value in pairs(reply) do
    if key ~= "ok" and key ~= "lease" and not (type(value) == "table" and next(value) == nil) then
      keys[#keys + 1] = key
    end
  end
  table.sort(keys)
  for _, key in ipairs(keys) do
    local value = reply[key]
    if key == "expiresIn" then
      print(reply.lease == 0 and "expires: never" or ("expires in: " .. math.ceil(value / 86400) .. " days"))
    elseif key == "records" or key == "ns" then
      print(key .. ":")
      for _, rr in ipairs(value) do print(" " .. (key == "ns" and (rr.host .. " " .. rr.a) or describe(rr))) end
    else
      if type(value) == "table" then value = textutils.serialise(value, { compact = true }) end
      print(key .. ": " .. tostring(value))
    end
  end
end

-- The registry holds the records, so every change starts from what is published now.
local function loadRecords()
  local reply, code, message = registry.info(name, options)
  if not reply then return nil, code, message end
  return reply.records or {}
end

local function upload(records)
  local reply, code, message = registry.setRecords(name, records, options)
  if not reply then return failed(code, message) end
  print("Published " .. #records .. " record(s).")
end

if command == "check" or command == "info" then
  local reply, code, message = registry[command](name, options)
  if not reply then return failed(code, message) end
  show(reply)
elseif command == "register" then
  local reply, code, message = registry.register(name, options)
  if not reply then return failed(code, message) end
  print("Registered " .. name)
  print("Key: /" .. registry.keyPath(name))
  print("Keep this key to prove domain ownership.")
  print("Next: domain set " .. name .. " @ A <address>")
elseif command == "records" then
  local records, code, message = loadRecords()
  if not records then return failed(code, message) end
  if #records == 0 then print("No records published.") end
  for _, rr in ipairs(records) do print(describe(rr)) end
elseif command == "set" or command == "add" then
  local host, type, value = argv[3], argv[4] and argv[4]:upper(), argv[5]
  if not value then return usage() end
  local entry = { name = host, type = type, value = value, ttl = tonumber(flags.ttl) }
  if type == "MX" then
    if argv[6] then entry.priority, entry.value = argv[5], argv[6] end
  elseif type == "SRV" then
    entry.priority, entry.weight, entry.port, entry.value = argv[5], argv[6], argv[7], argv[8]
  elseif type == "TXT" then
    entry.value = ui.fromDisplay(table.concat(argv, " ", 5))
  end
  local rr, code, message = dnsserver.record(entry, name)
  if not rr then return failed(code, message) end
  if not dnsserver.within(rr.n, name) then
    return failed("invalid", rr.n .. " is not inside " .. name)
  end
  local records
  records, code, message = loadRecords()
  if not records then return failed(code, message) end
  if command == "set" then
    for i = #records, 1, -1 do
      if records[i].n == rr.n and records[i].t == rr.t then table.remove(records, i) end
    end
  end
  records[#records + 1] = rr
  upload(records)
elseif command == "unset" then
  if not argv[3] then return usage() end
  local host = argv[3] == "@" and name or (argv[3]:lower() .. "." .. name)
  local type = argv[4] and argv[4]:upper()
  local records, code, message = loadRecords()
  if not records then return failed(code, message) end
  local removed = 0
  for i = #records, 1, -1 do
    if records[i].n == host and (not type or records[i].t == type) then
      table.remove(records, i)
      removed = removed + 1
    end
  end
  if removed == 0 then return failed("not_found", "no matching record") end
  upload(records)
elseif command == "ns" then
  local servers = {}
  for i = 3, #argv, 2 do
    if not argv[i + 1] then return usage() end
    servers[#servers + 1] = { host = argv[i]:lower(), a = argv[i + 1] }
  end
  local reply, code, message = registry.setNs(name, servers, options)
  if not reply then return failed(code, message) end
  print(#servers == 0 and "Delegation removed." or "Name servers set.")
elseif command == "renew" or command == "release" then
  local reply, code, message = registry[command](name, options)
  if not reply then return failed(code, message) end
  print("OK")
elseif command == "key" then
  local key, created = registry.createKey(name)
  if not key then return failed("limit", "cannot save the key") end
  if created then print("New key created.") end
  print("Public key:")
  print(trunkline.crypto.toHex(key.public))
elseif command == "transfer" then
  local newKey = argv[3]
  if not newKey or #newKey ~= 64 or not newKey:match("^%x+$") then
    return failed("invalid", "expected the new owner's 64 digit public key ('domain key' on their computer)")
  end
  local reply, code, message = registry.transfer(name, newKey:lower(), options)
  if not reply then return failed(code, message) end
  print("Transferred.")
else
  usage()
end
