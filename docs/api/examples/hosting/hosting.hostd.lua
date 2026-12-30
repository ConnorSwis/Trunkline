---@meta hosting.hostd
--- Not part of the mod: this module is in `examples/hosting/`. With the folder in `/pkg/hosting`, set
--- `package.path = "/pkg/hosting/?.lua;" .. package.path` before `require("hosting.hostd")`.
---
--- On: computer
---
--- Rented web space: `name.<domain>` for each customer, or a domain of their own.
--- The accounts, space, pages and domains are `hosting.tenants`; this adds a control panel (`https://www.<domain>`)
--- and the customer's commands (`POST /api` with `name`, `password`, `action` = `ls`, `get`, `put`, `rm`,
--- `domains`, `domain` or `undomain`). The host also serves `GET /domain-requests` and `POST /domain-cert`. It takes
--- no payment: with `price` above 0 a site is open only while it has time (`host:extend`, or `biz.hostshop`). Settings: `trunkline.cfg.Hostd`.

--- The host's settings, pages and client.
--- ```lua
--- local hostd = require("hosting.hostd")
--- local host = hostd.open({ domain = "web.mc", price = 0, quota = 40000,
---   maxCustomers = 3, open = true, members = false }, "/hosting")
--- assert(host:signup("ada", "hunter22"))
--- print(host:put("ada", "index.html", "<h1>Ada's forge</h1>"))
--- print(host:read("ada", "index.html"))
--- print(select(2, hostd.call("no-host.mc", { action = "ls" })))
--- ```
---@class hosting.hostd
---@field CONFIG string  "/etc/hostd.cfg".
---@field DIR string  "/srv/hostd".
---@field DEFAULTS table<string, any>  quota, maxCustomers, price, days, open.
---@field MAX_FILE integer  Bytes of one file.
---@field MAX_FILES integer
---@field FILE_COST integer  Bytes charged for each file besides its own.
---@field MAX_ENTRIES integer
---@field MAX_TEXT integer
---@field RESERVE integer
---@field validName fun(name: string): boolean  A customer's name.
---@field validPath fun(path: string): boolean  A file path of a site.
local hostd = {}

--- The settings file merged over the defaults.
--- Fails: invalid
---@return trunkline.cfg.Hostd? config
---@return string? code
---@return string? message
function hostd.config() end

--- The host: everything of `hosting.tenants`, with a storefront.
---@param config trunkline.cfg.Hostd
---@param dir? string  Default `DIR`.
---@return hosting.hostd.Host host
function hostd.open(config, dir) end

--- Asks a host to list, fetch, store or delete files. Returns the body.
--- Fails: denied, invalid, not_found, unreachable, timeout, refused, untrusted, expired, tls_failed
---@async
---@param provider string  The host's domain.
---@param fields table<string, string>  `name`, `password`, `action`, `path`, `content`, `domain`.
---@return string? body
---@return string? code
---@return string? message
function hostd.call(provider, fields) end

--- A running host.
--- Probe: require("hosting.hostd").open({ domain = "probe.mc", members = false, open = true, quota = 40000, maxCustomers = 1, price = 0 }, "/probe-hostd")
---@class hosting.hostd.Host : hosting.tenants.Host
---@field private certificateTries table
local Host = {}

--- The one handler of the web server.
---@async
---@param request trunkline.web.Request
---@param response trunkline.web.Response
function Host:handle(request, response) end

--- The control panel.
---@private
function Host:panel(request, response) end

---@private
function Host:api(request, response) end

---@private
function Host:_signing(request, response) end

---@private
function Host:_domainSection(session, name) end

return hostd
