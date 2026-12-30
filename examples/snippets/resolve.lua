-- Resolve a domain: resolve <name> [type]
local dns = require("trunkline.dns")

local name, kind = ...
if not name or name == "--help" then
  print("Usage: resolve <name> [type]")
  return
end

local records, code, message = dns.resolve(name, (kind or "A"):upper())
if not records then
  printError("Cannot resolve " .. name .. ": " .. message .. " [" .. code .. "]")
  print("Next: check the spelling, or run 'diagnose " .. name .. "'")
  return
end
for _, rr in ipairs(records) do
  print(rr.n .. " " .. rr.t .. " " .. tostring(rr.a or rr.d or rr.s))
end
