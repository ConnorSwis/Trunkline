-- Trunkline: step-by-step network diagnosis in plain words. Read only.
local net = require("trunkline.net")
local dns = require("trunkline.dns")

local diagnose = {}

local explanations = {
  timeout = { "No response.", "Check the other computer, its service and firewall rules." },
  refused = { "Connected, but nothing listens on that port.", "Run 'service status' on the other computer. Start the service if stopped." },
  unreachable = { "No path to that address.", "Check the address and the cables between the routers." },
  no_route = { "No route to that network.", "Check the gateway ('ip') and the router's routes." },
  no_address = { "This computer has no address.", "Run 'ip renew <if>' or connect a router with DHCP." },
  host_down = { "The computer is off or unloaded.",
    "Turn it on. Use a Server Rack to keep the chunk loaded." },
  link_down = { "A cable or radio link is broken.", "Check cables, interfaces and radio range." },
  restricted = { "This network gives no service to this device.", "Run 'ip' to find the provider's sign-up page." },
  firewall = { "A router firewall blocked the traffic.", "Check the router's firewall or ask its owner." },
  ttl_expired = { "Too many network hops.", "Check static routes for loops." },
  queue_full = { "A router is overloaded.", "Wait, or send less." },
  rate_limited = { "Too many requests.", "Wait a moment and try again." },
  not_found = { "Name not found.", "Check the spelling with 'domain info <name>'." },
  denied = { "Access denied.", "Check the password or ownership." },
  invalid = { "Invalid request.", "Check the name or address you typed." },
  untrusted = { "Couldn't verify the site address.",
    "Don't enter any data. Ask the owner to run 'cert <name>' on the computer with the domain key." },
  expired = { "The site's certificate has run out.",
    "Ask the owner to run 'cert <name>' or leave 'service' running for automatic renewal." },
  tls_failed = { "Couldn't connect securely.",
    "For HTTPS, set secure = true on the web server." },
  insecure = { "Blocked a redirect to an insecure page.", "Tell the site's owner." },
}

--- What a code means and what to do about it.
function diagnose.explain(code)
  local entry = explanations[code]
  if code == "restricted" then return entry[1], require("trunkline.ui").hint(code) end
  if entry then return entry[1], entry[2] end
  return "Network error (" .. tostring(code) .. ").", "Run 'diagnose' again."
end

-- The padlock of a host: does a secure connection work, and if not, why.
local function padlock(add, host, port)
  local secure = require("trunkline.secure")
  local conn, code, message = secure.connect(host, port, 8)
  if conn then
    conn:close()
    return add(true, "Padlock", host .. " proved it owns its name")
  end
  local what, advice = diagnose.explain(code)
  if code == "untrusted" and tostring(message):find("not a registered name", 1, true) then
    what = "HTTPS requires a registered domain."
    advice = "Register it: 'domain register <name>'."
  elseif code == "untrusted" and tostring(message):find("another host", 1, true) then
    what = "The certificate belongs to another domain."
  elseif code == "untrusted" then
    what = "The certificate was not made with the key of this domain's owner."
  elseif code == "refused" then
    what, advice = "No response over HTTPS.", "Add secure = true to the site and restart webd."
  end
  return add(false, "Padlock", what, advice)
end

-- This computer's own certificates which have run out.
local function ownCertificates(add)
  if not net.raw().secure then return end
  for _, cert in ipairs(require("trunkline.secure").list()) do
    if cert.expires <= os.epoch("utc") then
      add(false, "Certificate", cert.host .. " has run out", "Run 'cert " .. cert.host .. "' where the key is.")
    end
  end
end

--- Run the checks, returning a list of {ok, title, detail?, fix?}. Stops at the first fatal problem.
-- target (optional) is a host name or address, or an https:// address to check its padlock; port (optional)
-- tries a connection too.
function diagnose.run(target, port)
  local out = {}
  local secure = false
  if type(target) == "string" then
    local scheme, rest = target:match("^(https?)://([^/?#]*)")
    if scheme then
      secure = scheme == "https"
      local host, number = rest:match("^(.-):(%d+)$")
      target = host or rest
      port = port or tonumber(number) or (secure and 443 or 80)
    end
    secure = secure or port == 443
  end
  local function add(ok, title, detail, fix)
    out[#out + 1] = { ok = ok, title = title, detail = detail, fix = fix }
    return ok
  end
  if not _G.trunkline then
    add(false, "Trunkline API", "networking is not available", "Install the Trunkline mod on the server.")
    return out
  end
  local interfaces = net.raw().interfaces()
  local names = {}
  for name in pairs(interfaces) do names[#names + 1] = name end
  table.sort(names)
  if #names == 0 then
    add(false, "Interface", "this computer has no network interface",
      "Place a Network Interface beside the computer or install a Wireless Network Card.")
    return out
  end
  local chosen
  for _, name in ipairs(names) do
    local info = interfaces[name]
    if info.up and (not chosen or (info.address and not chosen.address)) then chosen = info end
  end
  if not chosen then
    add(false, "Link", names[1] .. " is down" .. (interfaces[names[1]].reason and
      (": " .. tostring(interfaces[names[1]].reason)) or ""), "Check the cable or radio range.")
    return out
  end
  add(true, "Link", chosen.name .. " is up")
  if not chosen.address then
    add(false, "Address", chosen.mode == "dhcp" and "no DHCP answer" or "no address set",
      chosen.mode == "dhcp" and "Check the router connection and enable DHCP."
      or "Run 'ip set " .. chosen.name .. " static <addr>/<len> <gw>'.")
    return out
  end
  add(true, "Address", chosen.address .. "/" .. tostring(chosen.prefix) .. " (" .. chosen.mode .. ")")
  ownCertificates(add)

  local function ping(title, address, fix)
    local reply, code = net.ping(address, nil, 3)
    if reply then return add(true, title, address .. " answers in " .. reply.rtt .. "ms") end
    local what, advice = diagnose.explain(code)
    return add(false, title, address .. ": " .. what, fix or advice)
  end

  if chosen.gateway then
    ping("Gateway", chosen.gateway, "Check the router cable and enable the port.")
  else
    add(true, "Gateway", "none (local network only)")
  end

  local servers = dns.servers()
  if #servers == 0 then
    add(false, "DNS server", "none configured", "Use DHCP or specify a DNS server with 'ip set'.")
  else
    local reply, code = dns.query(servers, "craft", "NS", { timeout = 3 })
    if reply then
      add(true, "DNS server", reply.server .. " answers")
    else
      add(false, "DNS server", table.concat(servers, " ") .. ": " .. (diagnose.explain(code)),
        "Check that 'dnsd' or a registry node is reachable there.")
    end
  end
  local root = settings.get("trunkline.registry") or "10.255.0.53"
  ping("Registry", root, "Connect a registry node to the network.")

  if not target or target == "" then return out end
  local address, code = net.resolve(target, { noCache = true, timeout = 5 })
  if not address then
    local what, advice = diagnose.explain(code)
    add(false, "Name " .. target, what, advice)
    return out
  end
  if address ~= target then add(true, "Name " .. target, "is " .. address) end
  if not ping("Target", address) then
    local hops, failure, _, partial = net.trace(address, 10)
    local list = hops or partial or {}
    local last = list[#list]
    add(false, "Path", last and ("stops after " .. last.address .. " (" .. #list .. " hop(s))")
      or "no router answered", (select(2, diagnose.explain(failure or "unreachable"))))
  end
  if port then
    local conn, problem = net.connect(address, port, 5)
    if conn then
      conn:close()
      add(true, "Port " .. port, "accepts connections")
    else
      local what, advice = diagnose.explain(problem)
      add(false, "Port " .. port, what, advice)
    end
  end
  if secure and not net.isAddress(target) then padlock(add, target:lower(), port) end
  return out
end

return diagnose
