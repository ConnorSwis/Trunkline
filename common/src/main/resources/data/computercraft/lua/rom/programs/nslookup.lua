-- nslookup: look up DNS records.
local ui = require("trunkline.ui")
local dns = require("trunkline.dns")

local argv, flags = ui.args({ ... })
if flags.help or not argv[1] then
  print("Usage: nslookup <name>")
  print("        [type] [server]")
  print("Types: A CNAME MX SRV")
  print("       TXT NS")
  return
end
if not ui.requireNetwork() then return end

local name, type, server = argv[1], (argv[2] or "A"):upper(), argv[3]
if not dns.TYPES[type] then
  ui.fail("unknown type " .. type, "invalid", "Run 'nslookup --help'.")
  return
end
local records, code, message = dns.resolve(name, type, { server = server, noCache = true })
if not records then
  ui.fail(name .. ": " .. tostring(message), code,
    code == "unreachable" and "Set a DNS server with 'ip set' or name one here." or nil)
  return
end
for _, rr in ipairs(records) do
  local value
  if rr.t == "A" then value = rr.a
  elseif rr.t == "TXT" then value = rr.s
  elseif rr.t == "MX" then value = rr.p .. " " .. rr.d
  elseif rr.t == "SRV" then value = rr.p .. " " .. rr.w .. " " .. rr.port .. " " .. rr.d
  else value = rr.d end
  print(rr.n .. " " .. rr.t .. " " .. ui.toDisplay(value) .. " (" .. rr.ttl .. "s)")
end
