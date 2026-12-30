-- trunkline.accounts: the door through which a program of yours gives this computer the accounts of a domain.
-- Web servers, sites and services ask here. The mod has no accounts server of its own: without a provider
-- everybody is a guest, and only a site's own accounts (trunkline.web.users) can sign in.
--
-- A provider is a Lua module which returns a table with any of these; examples/members is one:
--   site(options)                 an object for a web site, with check(name, password, address) and
--                                 active(name), both giving {name, display, roles, tag} or nil; it has a field
--                                 db or client when this computer really knows the accounts
--   client(kind)                  the same for a service ("mail", "chat", "print", "phone"), or nil
--   command(kind, program, args)  'program members ...' typed at the shell
--
-- Name it once, for every program on the computer, in /etc/accounts.cfg:
--   { module = "accounts.members", path = "/pkg/members/?.lua" }
-- or in the CC setting trunkline.accounts (the module name), or in one program with accounts.use(provider).
local store = require("trunkline.store")

local accounts = {}

accounts.CONFIG = "/etc/accounts.cfg"

local given

--- Use this provider in this program; false means no accounts whatever the computer says.
function accounts.use(provider) given = provider end

--- The provider, or nil. The second result says why a named one could not be loaded.
function accounts.provider()
  if given ~= nil then return given or nil end
  local config = store.readTable(accounts.CONFIG, {}) or {}
  local name = config.module or settings and settings.get("trunkline.accounts")
  if type(name) ~= "string" or name == "" then return nil end
  if type(config.path) == "string" and not package.path:find(config.path, 1, true) then
    package.path = config.path .. ";" .. package.path
  end
  local ok, module = pcall(require, name)
  if ok and type(module) == "table" then return module end
  return nil, tostring(module)
end

--- Name a provider for every program on this computer.
function accounts.configure(module, path)
  return store.writeTable(accounts.CONFIG, { module = module, path = path })
end

--- The accounts a web site may ask, or nil when this computer knows none.
function accounts.site(options)
  local provider = accounts.provider()
  local site = provider and provider.site and provider.site(options)
  if site and (site.db or site.client) then return site end
end

--- The accounts a service of this kind may ask, or nil.
function accounts.client(kind)
  local provider = accounts.provider()
  return provider and provider.client and provider.client(kind) or nil
end

--- '<program> members ...'. Without a provider it says what to do.
function accounts.command(kind, program, argv)
  local provider, why = accounts.provider()
  if provider and provider.command then return provider.command(kind, program, argv) end
  print("This computer has no accounts")
  print("program. The mod has the door")
  print("only: see examples/members, or")
  print("write your own (LUA_API).")
  if why then print(why) end
end

return accounts
