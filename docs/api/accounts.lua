---@meta trunkline.accounts
--- On: computer, turtle
---
--- The door through which a program gives this computer the accounts of a domain. Web servers, sites and services
--- ask here. The mod has no accounts server of its own: without a provider everybody is a guest, and only a site's
--- own accounts (`trunkline.web.users`) can sign in.<!-- extras --> `examples/members` is one provider.<!-- /extras -->
---
--- A provider is named once for every program in `/etc/accounts.cfg`
--- <!-- extras -->(`{ module = "accounts.members", path = "/pkg/members/?.lua" }`)<!-- /extras --><!-- no-extras -->(`{ module = "name", path = "/folder/?.lua" }`)<!-- /no-extras -->, in the CC setting `trunkline.accounts`, or in
--- one program with `accounts.use(provider)`.

--- The hook. It has no accounts of its own.
--- ```lua
--- local accounts = require("trunkline.accounts")
--- accounts.use(false)
--- print(accounts.provider(), accounts.client("mail"))
--- ```
---@class trunkline.accounts
---@field CONFIG string  `/etc/accounts.cfg`.
local accounts = {}

--- Use this provider in this program; `false` means no accounts whatever the computer says.
---@param provider trunkline.accounts.Provider|false
function accounts.use(provider) end

--- The provider, or nil. The second value says why a named one could not be loaded.
---@return trunkline.accounts.Provider? provider
---@return string? why
function accounts.provider() end

--- Name a provider for every program on this computer.
---@param module string  The module to require.
---@param path? string  Added to `package.path` first. Default: none.
---@return true? ok
---@return string? code
---@return string? message
function accounts.configure(module, path) end

--- The accounts a web site may ask, or nil when this computer knows none.
---@param options? table  Default none.
---@return table? site  `check(name, password, address)` and `active(name)`.
function accounts.site(options) end

--- The accounts a service may ask, or nil.
---@param kind string  "mail", "chat", "print" or "phone".
---@return table? client
function accounts.client(kind) end

--- What `<program> members ...` does. Without a provider it prints what to do.
---@param kind string
---@param program string  The name of the calling program.
---@param argv string[]  The program's arguments.
function accounts.command(kind, program, argv) end

--- What a provider module returns. Every function is optional.
--- No example: it is made of functions.
---@class trunkline.accounts.Provider
---@field site? fun(options: table?): table?  An object with `check` and `active`, and `db` or `client` when this computer knows the accounts. Missing without site accounts.
---@field client? fun(kind: string): table?  Missing without service accounts.
---@field command? fun(kind: string, program: string, argv: string[])  Missing without a command.

return accounts
