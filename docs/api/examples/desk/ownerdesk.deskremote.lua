---@meta ownerdesk.deskremote
--- Not part of the mod: this module is in `examples/desk/`. With the folder in `/pkg/desk`, set
--- `package.path = "/pkg/desk/?.lua;" .. package.path` before `require("ownerdesk.deskremote")`.
---
--- On: computer
---
--- Desk sections of other computers. A computer joins with a one-time code, then asks the desk every few seconds
--- over https. The desk never connects to it.

--- Both sides: the desk and the computer which joins it.
--- ```lua
--- local remote = require("ownerdesk.deskremote")
--- local config = { data = "/desk" }
--- print(remote.code(config, "owner"))
--- print(next(remote.computers(config)))
--- ```
---@class ownerdesk.deskremote
---@field PREFIX string  "trunkline-desk-v1".
---@field PATH string  "/desk/agent".
---@field FILE string  "/etc/desk-agent.cfg".
---@field CODE_SECONDS integer  Life of a join code, 600.
---@field MAX_COMPUTERS integer  16.
---@field EVERY integer  Seconds between asks, 3.
---@field AWAY integer  Seconds of silence before a computer counts as away, 30.
---@field WAIT integer  Seconds a page waits for an answer, 8.
---@field EXPIRE integer  Seconds after which an action nobody fetched is dropped, 60.
local remote = {}

--- The joined computers, by id.
---@param config trunkline.cfg.Desk  As `desk.config()` gives it, with `data`.
---@return table<string, ownerdesk.deskremote.Computer> computers
function remote.computers(config) end

--- A code which another computer types to join: one use, 10 minutes.
--- Fails: invalid, limit, storage_full
---@param config trunkline.cfg.Desk
---@param who string  For the journal.
---@return string? joinCode  8 characters.
---@return string? code
---@return string? message
function remote.code(config, who) end

--- Takes codes which a program on the desk computer already gave out: each works once.
--- Fails: invalid, limit, storage_full
---@param config trunkline.cfg.Desk
---@param codes string[]  8 characters or more each.
---@param seconds_ integer  How long they work.
---@param who string  For the journal.
---@return true? ok
---@return string? code
---@return string? message
function remote.expect(config, codes, seconds_, who) end

--- Removes a joined computer.
--- Fails: not_found, storage_full
---@param config trunkline.cfg.Desk
---@param id string
---@param who string  For the journal.
---@return true? ok
---@return string? code
---@return string? message
function remote.drop(config, id, who) end

--- Answers one request of another computer (the desk's side). `ok = false` with a `code` when it fails.
---@param config trunkline.cfg.Desk
---@param host string  The host the request came to.
---@param request any  Decoded `{id?, op, time, body, sig}`.
---@param address string  Sender's address.
---@return table reply
function remote.handle(config, host, request, address) end

--- The sections of the joined computers, for the desk to show.
---@param config trunkline.cfg.Desk
---@return ownerdesk.desk.Section[] sections
function remote.sections(config) end

--- What `join` saved, or nil when not joined.
---@return ownerdesk.deskremote.Settings? settings
function remote.settings() end

--- Joins the desk at a host with a code from `desk code`.
--- Fails: invalid, code, denied, limit, rate_limited, unreachable, storage_full
---@async
---@param host string  The desk's host name.
---@param code string
---@param name? string  Shown at the desk, at most 24. Default: the computer's label.
---@return true? ok
---@return string? code
---@return string? message
function remote.join(host, code, name) end

--- Forgets the desk.
function remote.leave() end

--- One turn: sends the sections and does what the desk asks.
--- Fails: invalid, denied, expired, rate_limited, unreachable, storage_full
---@async
---@param saved ownerdesk.deskremote.Settings
---@param results_? ownerdesk.deskremote.Result[]  Of the last turn. Default none.
---@return ownerdesk.deskremote.Result[]? done  Pass it to the next turn.
---@return string? code
---@return string? message
function remote.sync(saved, results_) end

--- Keeps talking to the desk. Returns only when not joined.
--- Fails: not_found
---@async
---@param say? fun(text: string)  Told how it goes. Default: silent.
---@return nil done
---@return string code
---@return string message
function remote.watch(say) end

--- A joined computer.
--- No example: no value captured from a run.
---@class ownerdesk.deskremote.Computer
---@field name string
---@field key string  Public key, hex.
---@field added integer  Seconds.

--- What `join` keeps in `FILE`.
--- No example: it holds a private key.
---@class ownerdesk.deskremote.Settings
---@field host string
---@field seed string  Private key, hex.
---@field id string

--- What became of one action.
--- No example: no value captured from a run.
---@class ownerdesk.deskremote.Result
---@field n string
---@field ok boolean
---@field message? string  Missing when the action returned nothing.

return remote
