---@meta trunkline.print
--- On: computer, turtle
---
--- Printing on the printer of another computer which runs <!-- extras -->`printd`.<!-- /extras --><!-- no-extras -->a print server.<!-- /no-extras -->
--- Text only; it is printed exactly as written, never run. Require it under another name so that the usual `print`
--- stays. `printer` is a name or address, optionally with `:port`; a domain may name its print server with an SRV
--- record `_print._stream`.

--- Jobs on a print server.
--- ```lua
--- local printing = require("trunkline.print")
--- local at = "peer.mc"
--- print(assert(printing.status(at)).name)
--- local id, state = printing.submit(at, { title = "Menu", text = "Stew 2" })
--- print(printing.job(at, id).state)
--- print(printing.cancel(at, id))
--- ```
---@class trunkline.print
---@field PORT integer  631.
local print_ = {}

--- The printer server's state.
--- Fails: invalid, not_found, unreachable, timeout, refused, denied, rate_limited
---@async
---@param printer string
---@param options? trunkline.print.Options  Default: every field's own default.
---@return trunkline.print.Status? status
---@return string? code
---@return string? message
function print_.status(printer, options) end

--- What printing would cost, without printing.
--- Fails: invalid, not_found, unreachable, timeout, refused, too_large, denied, rate_limited
--- ```lua
--- local printing = require("trunkline.print")
--- local q = assert(printing.quote("peer.mc", { text = "Rules" }))
--- print(q.pages, q.sheets, q.total)
--- ```
---@async
---@param printer string
---@param job trunkline.print.Job
---@param options? trunkline.print.Options  Only `timeout` is used. Default: none.
---@return trunkline.print.Quote? quote
---@return string? code
---@return string? message
function print_.quote(printer, job, options) end

--- Queues text. Sending again with the same `ref` gives the same job. Returns the job id and its state.
--- Fails: invalid, not_found, unreachable, timeout, refused, too_large, queue_full, limit, denied, rate_limited
---@async
---@param printer string
---@param job trunkline.print.Job
---@param options? trunkline.print.Options  Default: no account.
---@return string? id
---@return string? stateOrCode
---@return string? message
function print_.submit(printer, job, options) end

--- Where a job stands.
--- Fails: invalid, not_found, unreachable, timeout, refused, denied, rate_limited
---@async
---@param printer string
---@param id string
---@param options? trunkline.print.Options  Default: no account.
---@return trunkline.print.JobState? job
---@return string? code
---@return string? message
function print_.job(printer, id, options) end

--- Lets a job held with `hold = true` go. A job of an account needs that account's login.
--- Fails: invalid, not_found, unreachable, timeout, refused, denied, limit, rate_limited
---@async
---@param printer string
---@param id string
---@param options? trunkline.print.Options  Default: no account.
---@return string? state
---@return string? code
---@return string? message
function print_.release(printer, id, options) end

--- Cancels an unfinished job.
--- Fails: invalid, not_found, unreachable, timeout, refused, denied, rate_limited
---@async
---@param printer string
---@param id string
---@param options? trunkline.print.Options  Default: no account.
---@return true? ok
---@return string? code
---@return string? message
function print_.cancel(printer, id, options) end

--- Login and timeout.
---@class trunkline.print.Options
---@field account? string  Default none.
---@field password? string  Default "".
---@field timeout? number  Seconds to connect. Default 10.

--- What to print.
--- Example: { title = "Menu", text = "Stew 2", copies = 2 }
---@class trunkline.print.Job
---@field title? string  Default "Document".
---@field text string  Pages of 21 lines of 25 characters; at most 16 pages.
---@field copies? integer  1 to 4. Default 1.
---@field ref? string  1 to 64 plain characters. Default none.
---@field hold? boolean  Wait for `release`. Default false.

--- What a print server says of itself.
--- Example: { ok = true, name = "Printer", printers = 1, paper = 64, ink = 64, queue = 0, mode = "free" }
---@class trunkline.print.Status
---@field ok boolean  True.
---@field name string
---@field printers integer
---@field paper integer
---@field ink integer
---@field queue integer
---@field price? integer  For one page. Missing when printing is free.
---@field mode "free"|"manual"  With "manual" a job waits until the owner releases it.

--- What a job would cost.
--- Example: { pages = 1, sheets = 1, price = 0, total = 0, mode = "free" }
---@class trunkline.print.Quote
---@field pages integer
---@field sheets integer  Pages times copies.
---@field price integer
---@field total integer
---@field mode "free"|"manual"

--- Where a job stands.
--- Example: { ok = true, state = "waiting", pages = 1, printed = 0, charged = 0, total = 0 }
---@class trunkline.print.JobState
---@field ok boolean  True.
---@field state "waiting"|"held"|"printing"|"done"|"failed"
---@field reason? string  Missing when there is nothing to say.
---@field pages integer
---@field printed integer
---@field charged integer
---@field total integer
---@field unsure? boolean  A page may have left the printer before a restart. Missing otherwise.

return print_
