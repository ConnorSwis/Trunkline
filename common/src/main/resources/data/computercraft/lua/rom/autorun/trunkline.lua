-- Trunkline: tab completion, and enabled services after a reboot. Runs before the user's startup files and
-- changes none of them.
if not _G.trunkline then return end

local completion = require("cc.shell.completion")

local function words(list)
  return { completion.choice, list, true }
end

local function register(program, ...)
  shell.setCompletionFunction("rom/programs/" .. program .. ".lua", completion.build(...))
end

local function serviceNames(_, text)
  local service = require("trunkline.service")
  local config = service.load()
  local names, seen = {}, {}
  for name in pairs(config and config.services or {}) do names[#names + 1], seen[name] = name, true end
  for name in pairs(service.KNOWN) do
    if not seen[name] then names[#names + 1] = name end
  end
  table.sort(names)
  local out = {}
  for _, name in ipairs(names) do
    if name:sub(1, #text) == text and name ~= text then out[#out + 1] = name:sub(#text + 1) end
  end
  return out
end

local function interfaceNames(_, text)
  local out = {}
  for name in pairs(_G.trunkline.interfaces()) do
    if name:sub(1, #text) == text and name ~= text then out[#out + 1] = name:sub(#text + 1) end
  end
  table.sort(out)
  return out
end

register("line", words({ "signin", "status", "release" }))
register("service", words({ "status", "enable", "disable", "start", "stop", "restart", "logs", "run" }),
  serviceNames, completion.program)
register("ip", words({ "show", "set", "renew", "release" }), interfaceNames, words({ "dhcp", "static" }))
register("netstat", words({ "-i" }))
register("eventd", words({ "add", "remove", "list", "unlock", "forget" }))
register("lpr", words({ "status", "quote", "job", "cancel", "release" }))
register("mail", words({ "login", "status", "forget" }))
register("sim", words({ "read", "erase", "write" }))
register("phone", words({ "setup", "signup", "send", "texts", "off", "status", "dial", "hangup", "add", "del",
  "contacts", "history", "directory" }))
register("route", words({ "add", "del" }))
register("domain", words({ "check", "info", "register", "set", "add", "unset", "records", "ns", "renew",
  "release", "key", "transfer" }))
register("dnsd", words({ "init", "add", "remove", "delegate", "list", "reload" }))
register("webd", words({ "init", "members" }))
register("site", words({ "new", "edit", "check", "publish", "dev", "owner", "use", "hooks", "content", "push",
  "pull", "drop", "release", "releases", "rollback", "preview", "grant", "grants", "revoke", "handoff", "join",
  "theme" }))
register("cert", words({ "list", "copy", "add", "sign", "signed", "unsign", "request", "status" }))
register("certd", words({ "init", "run", "list", "approve", "refuse", "revoke" }))
register("trunkline", words({ "all", "netsetup", "diagnose", "service", "browser", "webd", "dnsd",
  "domain", "cert", "certd" }))
register("browser", words({ "about:bookmarks", "about:history", "--monitor" }))


register("pkg", words({ "list", "install", "update", "info", "remove", "publish", "unpublish", "published" }))

-- Programs installed with pkg are found after the built-in ones, so they can never stand in for them.
if not shell.path():find("/pkg/bin", 1, true) then shell.setPath(shell.path() .. ":/pkg/bin") end

-- A computer with a network and no startup file of its own is told where to begin.
pcall(function()
  if fs.exists("/startup.lua") or fs.exists("/startup") then return end
  if next(_G.trunkline.interfaces()) then print("Trunkline network. Type: help trunkline") end
end)

local service = require("trunkline.service")
service.bootId()
-- Domains this computer owns are renewed when their lease is running out. Computers without keys skip this,
-- and nothing here may stop the boot.
pcall(function()
  local registry = require("trunkline.registry")
  if #registry.owned() == 0 and #registry.maintained() == 0 then return end
  -- Certificates first: making one needs no network.
  for _, result in ipairs(require("trunkline.secure").autoRenew()) do
    if result.renewed then print("New certificate " .. result.host) end
  end
  local net = require("trunkline.net")
  if not net.wait(function() return net.localAddress() ~= nil, true end, 3) then return end
  for _, result in ipairs(registry.autoRenew({ timeout = 3 })) do
    if result.renewed then print("Renewed " .. result.domain) end
  end
end)
if multishell and shell.openTab and service.anyEnabled() and not service.status().alive then
  local tab = shell.openTab("/rom/programs/service.lua", "run")
  if tab then multishell.setTitle(tab, "services") end
end
