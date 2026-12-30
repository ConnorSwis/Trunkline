-- cert: padlocks for your websites (docs/TRUST.md). Makes certificates and asks authorities to vouch.
local ui = require("trunkline.ui")
local argv, flags = ui.args({ ... })

local function usage()
  print("Usage:")
  print(" cert <name>    padlock")
  print(" cert list")
  print(" cert copy <name> <dir>")
  print(" cert add <file>")
  print("For a host elsewhere:")
  print(" cert sign <domain> <host>")
  print(" cert signed")
  print(" cert unsign <domain>")
  print("Get vouched for:")
  print(" cert request <authority>")
  print("   <shop name> [domain]")
  print(" cert status")
  print("Names: shop.craft or")
  print(" *.shop.craft")
  print("Needs the domain key.")
end

local command = argv[1]
if flags.help or not command or command == "help" then return usage() end
if not ui.requireNetwork() then return end

local secure = require("trunkline.secure")
local registry = require("trunkline.registry")
local trust = require("trunkline.trust")
local store = require("trunkline.store")
local json = require("trunkline.json")
local http = require("trunkline.http")

local PENDING = "/.trunkline/requests"

local function failed(code, message, hint)
  if code == "limit" then hint = ui.hint("full") end
  ui.fail(tostring(message), code, hint or "Run 'cert --help'.")
end

local function daysLeft(expires)
  return math.ceil((expires - os.epoch("utc")) / 86400000)
end

local function left(expires)
  local days = daysLeft(expires)
  if expires <= os.epoch("utc") then return "RAN OUT" end
  return days .. (days == 1 and " day left" or " days left")
end

if command == "list" then
  local list = secure.list()
  if #list == 0 then print("No certificates.") end
  for _, cert in ipairs(list) do
    print(cert.host)
    print("  " .. left(cert.expires))
  end
  return
end

if command == "copy" then
  local host, dir = argv[2], argv[3]
  if not host or not dir then return usage() end
  local cert, code, message = secure.loadCert(host)
  if not cert then return failed(code, message, "Make it first: cert " .. host) end
  dir = "/" .. shell.resolve(dir)
  if not fs.isDir(dir) then return failed("not_found", dir .. " is not a folder", "Is the disk in?") end
  local target = fs.combine(dir, fs.getName(secure.certPath(cert.host)))
  local ok
  ok, code, message = secure.saveCert(cert, "/" .. target)
  if not ok then return failed(code, message) end
  print("Copied to /" .. target)
  print("On the web server:")
  print(" cert add /" .. target)
  return
end

if command == "add" then
  if not argv[2] then return usage() end
  local cert, code, message = secure.addCert("/" .. shell.resolve(argv[2]))
  if not cert then return failed(code, message) end
  print("Added " .. cert.host .. ",")
  print(left(cert.expires) .. ".")
  return
end

-- One request to an authority over https.
local function ask(authority, message)
  local response, code, why = http.request({
    url = "https://" .. authority .. "/request", method = "POST", body = json.encode(message),
    headers = { ["Content-Type"] = "application/json" }, redirects = 0, timeout = 15,
  })
  if not response then return nil, code, why end
  local reply = json.decode(response.body, 16384)
  if response.status ~= 200 or not reply then
    return nil, reply and reply.code or "invalid", reply and reply.error or "that is not an authority"
  end
  return reply
end

local function pending() return store.readTable(PENDING, {}) or {} end

-- Put the one-time value where the authority looks for it, keeping every other record.
local function publish(domain, record, value)
  local info, code, message = registry.info(domain)
  if not info then return nil, code, message end
  local records = {}
  for _, rr in ipairs(info.records or {}) do
    if not (rr.n == record and rr.t == "TXT") then records[#records + 1] = rr end
  end
  records[#records + 1] = { n = record, t = "TXT", ttl = 5, s = value }
  return registry.setRecords(domain, records)
end

local function prove(entry)
  for _ = 1, 3 do
    local reply = ask(entry.authority, { op = "check", id = entry.id })
    if reply then return true end
    sleep(2)
  end
  print("Proof not found.")
  print("Add this TXT record:")
  print(" " .. entry.record)
  print(" = " .. entry.value)
  print("then run: cert status")
  return false
end

if command == "request" then
  -- The name may be several words, quoted or not; a last word with a domain key here is the domain.
  local authority, words, domain = argv[2], { table.unpack(argv, 3) }, nil
  if #words > 1 and words[#words]:find(".", 1, true) and registry.loadKey(words[#words]) then
    domain = table.remove(words)
  end
  local name = table.concat(words, " ")
  if not authority or name == "" then return usage() end
  if not domain then
    local owned = registry.owned()
    if #owned ~= 1 then
      return failed("invalid", "which domain?", "cert request " .. authority .. " \"Name\" <domain>")
    end
    domain = owned[1]
  end
  domain = domain:lower()
  if not registry.loadKey(domain) then
    return failed("denied", "no key for " .. domain .. " here", "Run this where you registered it.")
  end
  local reply, code, message = ask(authority, { op = "start", domain = domain, name = name })
  if not reply then return failed(code, message, "Check the authority's name.") end
  local entry = { authority = authority:lower(), id = tostring(reply.id), record = tostring(reply.record),
    value = tostring(reply.value), domain = domain }
  -- Only ever this one record of your own domain, whatever the authority says.
  if entry.record ~= "_trunkline-endorse." .. domain or not entry.value:match("^[%w]+$") then
    return failed("invalid", "invalid verification request from the authority")
  end
  local list = pending()
  list[domain] = entry
  local ok
  ok, code, message = store.writeTable(PENDING, list)
  if not ok then return failed(code, message) end
  ok, code, message = publish(domain, entry.record, entry.value)
  if not ok then print("Could not add the record: " .. tostring(message)) end
  if not prove(entry) then return end
  print("Sent. Request " .. entry.id)
  print("The authority decides.")
  print("Later: cert status")
  return
end

if command == "status" then
  local list = pending()
  local domains = {}
  for domain in pairs(list) do domains[#domains + 1] = domain end
  table.sort(domains)
  for _, domain in ipairs(domains) do
    local entry = list[domain]
    local reply, code, message = ask(entry.authority, { op = "status", id = entry.id })
    if not reply then
      print(domain .. ": " .. tostring(message))
      if code == "not_found" then list[domain] = nil end
    elseif reply.state == "approved" and type(reply.token) == "string" then
      local checked, why, detail = trust.check(reply.token, domain)
      if checked and checked.authority == entry.authority then
        local ok, failure, text = trust.saveEndorsement(domain, reply.token)
        if ok then
          list[domain] = nil
          print(domain .. ": " .. entry.authority .. " vouches")
          print(" for you as " .. checked.name)
        else
          failed(failure, text)
        end
      else
        failed(why or "invalid", detail or "a wrong answer")
      end
    elseif reply.state == "refused" then
      list[domain] = nil
      print(domain .. ": " .. entry.authority .. " said no")
    elseif reply.state == "open" then
      if prove(entry) then print(domain .. ": waiting for a yes") end
    else
      print(domain .. ": waiting for a yes")
    end
  end
  store.writeTable(PENDING, list)
  local shown = false
  for _, cert in ipairs(secure.list()) do
    local domain = secure.domainOf(cert.host)
    for _, token in ipairs(trust.stored(domain)) do
      local entry = trust.check(token, domain)
      if entry then
        print(domain .. ": " .. entry.name)
        print(" by " .. entry.authority .. ", " .. left(entry.expires))
        shown = true
      end
    end
  end
  if not shown and #domains == 0 then print("No requests yet.") end
  return
end

---------------------------------------------------------------------------- your domain, served by someone else
if command == "sign" then
  local host, provider = argv[2] and argv[2]:lower(), argv[3] and argv[3]:lower()
  if not host or not provider then return usage() end
  local domain = secure.domainOf(host)
  if not domain or not registry.loadKey(domain) then
    return failed("denied", "no key for " .. tostring(domain or host) .. " here", "Run this where you registered it.")
  end
  local response, code, message = http.request({ url = "https://www." .. provider .. "/domain-requests?domain=" .. host,
    redirects = 0, timeout = 15, maxBytes = 4096 })
  if not response then return failed(code, message, "Check the host's name.") end
  local waiting = {}
  for tenant, pub in response.body:gmatch("([a-z0-9%-]+) (%x+)\n") do
    if #pub == 64 and #waiting < 8 then waiting[#waiting + 1] = { tenant = tenant, pub = pub } end
  end
  if response.status ~= 200 or #waiting == 0 then
    return failed("not_found", provider .. " has no request for " .. host,
      "Add the domain at the host first, as its operator tells you.")
  end
  local pick = 1
  if #waiting > 1 then
    local names = {}
    for i, each in ipairs(waiting) do names[i] = each.tenant end
    pick = ui.choose("For which account", names, 1)
  end
  local chosen = waiting[pick]
  print("Account " .. chosen.tenant .. " at " .. provider)
  print("may then serve")
  print(" https://" .. host)
  print("Only say yes if that")
  print("account is yours, or you")
  print("trust who holds it.")
  if not flags.yes and not ui.confirm("Sign", false) then return print("Nothing changed.") end
  local entry = { host = host, provider = provider, tenant = chosen.tenant, pub = chosen.pub }
  local ok
  ok, code, message = secure.sendCert(entry)
  if not ok then return failed(code, message) end
  ok, code, message = secure.delegate(entry)
  if not ok then return failed(code, message) end
  print("Signed for 30 days.")
  print("It is renewed by itself")
  print("while this computer runs")
  print("a service.")
  local address = require("trunkline.dns").resolveHost("www." .. provider)
  local name = host == domain and "@" or host:sub(1, -#domain - 2)
  print("Now point the name there:")
  print(" domain add " .. domain .. " " .. name .. " A " .. (address or "<address>"))
  return
end

if command == "signed" then
  if #secure.delegations() == 0 then return print("Nothing signed for others.") end
  secure.autoRenew()
  for _, entry in ipairs(secure.delegations()) do
    print(entry.host .. " at " .. entry.provider)
    print("  " .. left(entry.expires or 0))
  end
  return
end

if command == "unsign" then
  if not argv[2] then return usage() end
  local ok, code, message = secure.undelegate(argv[2]:lower(), argv[3] and argv[3]:lower())
  if not ok then return failed(code, message) end
  print("No longer renewed. The")
  print("certificate they have")
  print("ends within 30 days.")
  return
end

---------------------------------------------------------------------------- make or renew
if argv[2] and not tonumber(argv[2]) then return usage() end
local host = command:lower()
local domain = secure.domainOf(host)
if not domain then return failed("invalid", "not a name like shop.craft") end
if not registry.loadKey(domain) then
  return failed("denied", "no key for " .. domain .. " here",
    "Run 'cert " .. host .. "' where you registered it, then 'cert copy'.")
end
local cert, code, message = secure.newCert(host, tonumber(argv[2]) or 30)
if not cert then return failed(code, message) end
print("Padlock ready: " .. cert.host)
print(left(cert.expires) .. ".")
print("In webd.cfg add to the")
print("site: secure = true")
