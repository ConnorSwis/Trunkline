---@meta trunkline.line
--- On: computer, turtle, pocket
---
--- The customer's side of the access protocol: find the provider of this line and ask it for service.
--- The program `line` uses it. It keeps no password. A connection is a secure stream to port 7443 of the
--- provider's sign-in name; the protocol is in docs/protocols/access.md.

--- The line of this computer and a session with its provider.
--- ```lua
--- local line = require("trunkline.line")
--- local state, code, message = line.state()
--- print(state and state.state or message)
--- ```
---@class trunkline.line
---@field PORT integer  7443.
local line = {}

--- What this computer's line says about itself. A computer behind a home router, or a phone, has one.
--- Fails: no_line
---@return trunkline.line.State? state
---@return string? code
---@return string? message
function line.state() end

--- The host name of a portal address: without scheme, port or path. nil when there is none.
--- ```lua
--- local line = require("trunkline.line")
--- print(line.host("https://acme.craft/join"))
--- ```
---@param portal any
---@return string? host
function line.host(portal) end

--- The sign-in host of this line's provider, from the line's portal or else an interface's portal.
--- Fails: no_portal
---@return string? host
---@return string? code
---@return string? message
function line.provider() end

--- Connects to the provider and says hello.
--- The provider must hold a certificate for its name, so a password is never sent to a host which cannot prove it.
--- Also fails with the codes of a secure connection, such as `untrusted`.
--- Fails: no_portal, timeout, refused, unreachable
--- ```lua norun: needs a home line with a provider
--- local line = require("trunkline.line")
--- local session = assert(line.open())
--- print(session.hello.provider)
--- assert(session:login("sam", "secret pass"))
--- for _, plan in ipairs(session:offer().plans) do
---   print(plan.plan, plan.price)
--- end
--- session:close()
--- ```
---@async
---@param options? trunkline.line.Options  Default: this line's provider, port 7443, 10 seconds.
---@return trunkline.line.Session? session
---@return string? code
---@return string? message
function line.open(options) end

--- What `line.state` answers.
--- Example: { state = "restricted", wan = "10.0.1.20", gateway = "10.0.1.1", portal = "https://acme.craft/" }
---@class trunkline.line.State
---@field state "none"|"restricted"|"active"|"fault"  `none` no cable to a provider, `restricted` not signed up.
---@field wan? string  Address outside the home. Missing without one.
---@field gateway? string  Missing without one.
---@field portal? string  The provider's sign-in address. Missing when it offers none.
---@field service? "blocked"|"waiting"|"ended"|"used_up"|"active"|"closed"|"open"  Why or how the provider serves this line. Missing when it keeps nothing about it.
---@field downLimit? integer  Speed limit, bytes a second. Missing without one.
---@field upLimit? integer  Speed limit, bytes a second. Missing without one.

--- Settings of `line.open`.
---@class trunkline.line.Options
---@field host? string  Instead of the line's provider. Default the line's own.
---@field port? integer  Default 7443.
---@field timeout? number  Seconds to connect and to wait for replies. Default 10.

--- The provider's answer to `hello`, in `session.hello`.
--- Example: { ok = true, id = "3f9a0c1b2d4e5f60", v = 1, provider = "Acme", server = "acme.craft", line = "t:5b0c", session = "t:5b0c", register = true, guests = false }
---@class trunkline.line.Hello
---@field ok true
---@field id string
---@field v integer
---@field provider string  The provider's name.
---@field server string
---@field line string  The line the provider sees.
---@field session string
---@field terms? string  Missing when the provider has none.
---@field register? boolean  Whether accounts can be made here. Missing from a provider which does not say.
---@field guests? boolean  Whether service is sold without signing in. Missing from a provider which does not say.

--- A connection to a provider. Each call fails with the provider's code and message, or a connection code.
--- No probe: needs a provider on the network.
---@class trunkline.line.Session
---@field hello trunkline.line.Hello
---@field host string  The sign-in name.
---@field peer trunkline.wire.Peer
---@field account? string  Missing until `login` succeeded.
local Session = {}

--- Proves the password of an account without sending it.
--- Fails: not_found, denied, expired, rate_limited, bad_request, timeout
---@async
---@param account string
---@param password string
---@return table? reply  `account`.
---@return string? code
---@return string? message
function Session:login(account, password) end

--- Makes an account, where `hello.register` is true. Sign in afterwards with `login`.
--- Fails: denied, conflict, rate_limited, bad_request, timeout
---@async
---@param account string  1 to 32 letters, digits, `_` and `-`.
---@param password string
---@return table? reply  `account`.
---@return string? code
---@return string? message
function Session:register(account, password) end

--- What is sold: `plans` (each `plan`, `name`, `price`, `downRate`, `upRate`, `bytes`, `seconds`, `data`, `voice`,
--- `text`) and `balance` once signed in.
--- Fails: timeout
---@async
---@return table? reply
---@return string? code
---@return string? message
function Session:offer() end

--- Buys a plan. Give the same `order` again after a lost reply and nothing is bought twice.
--- The reply is that of `status`, with `order`.
--- Fails: denied, unknown_plan, no_funds, conflict, pending, limit, unavailable, timeout
---@async
---@param plan string
---@param order? string  Up to 32 hex characters. Default a new one.
---@return table? reply
---@return string? code
---@return string? message
function Session:activate(plan, order) end

--- Like `activate`, adding to what is left of the plan in use.
--- Fails: denied, unknown_plan, no_funds, conflict, pending, limit, unavailable, timeout
---@async
---@param plan? string  Default the plan in use.
---@param order? string  Default a new one.
---@return table? reply
---@return string? code
---@return string? message
function Session:renew(plan, order) end

--- What is left: `active`, `plan`, `remaining` (bytes, -1 no limit), `until` (wall ms, 0 never) and `balance`.
--- Fails: no_line, unavailable, timeout
---@async
---@return table? reply
---@return string? code
---@return string? message
function Session:status() end

--- Ends service on this line.
--- Fails: denied, not_found, unavailable, timeout
---@async
---@return table? reply  `line`, `released`.
---@return string? code
---@return string? message
function Session:release() end

--- Closes the connection.
function Session:close() end
