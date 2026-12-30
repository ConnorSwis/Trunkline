---@meta printing.server
--- Not part of the mod: this module is in `examples/print/`. With the folder in `/pkg/print`, set
--- `package.path = "/pkg/print/?.lua;" .. package.path` before `require("printing.server")`.
---
--- On: computer
---
--- The print queue inside `printd`, for programs which run their own print server.
--- The settings are those of `trunkline.cfg.Printd`. Port 631 takes one JSON object per line: `op` = `status`,
--- `challenge`, `quote`, `print`, `job`, `release` or `cancel`. With `price` above 0 a job is held until the owner
--- releases it: how it is paid is for your code. Each change of a job queues `trunkline_print_job`.

--- Queue, pages and settings.
--- A print server without the screen. `printers` here is empty, so jobs wait:
--- ```lua
--- local printserver = require("printing.server")
--- local server = assert(printserver.new({ name = "Desk", price = 2 }, {
---   data = "/print", printers = function() return {} end }))
--- server:on(function(event, job) print(event, job.title) end)
--- local reply = server:handle({ op = "print", text = "Ticket 7" }, {}, "10.0.0.5")
--- print(reply.state)
--- print(server:release(reply.job, "paid in coins"))
--- print(server:jobs()[1].state)
--- ```
---@class printing.server
---@field PORT integer  631.
---@field WIDTH integer  Characters of a line: 25.
---@field HEIGHT integer  Lines of a page: 21.
---@field MAX_PAGES integer  16.
---@field MAX_COPIES integer  4.
---@field MAX_QUEUE integer  32.
---@field PER_ADDRESS integer  Unfinished jobs of one address: 4.
---@field MAX_TEXT integer  Bytes: 16384.
---@field MAX_SPOOL integer  Bytes of unfinished jobs together: 262144.
---@field MAX_RECEIPTS integer  200.
---@field MAX_RECEIPT_BYTES integer  65536.
local printserver = {}

--- Whether an address is in `a.b.c.d/n`, or is exactly `a.b.c.d`.
--- ```lua
--- local printserver = require("printing.server")
--- print(printserver.within("10.0.0.7", "10.0.0.0/24"))
--- ```
---@param address string
---@param network string
---@return boolean within
function printserver.within(address, network) end

--- The settings with every field, or nil and why.
---@param config table|nil
---@return trunkline.cfg.Printd? config
---@return string? why
function printserver.normalise(config) end

--- Text as printer pages: a list of pages, each at most 21 lines of 25 characters.
--- Fails: invalid, too_large
--- ```lua
--- local pages = require("printing.server").paginate("A sign for the dock")
--- print(#pages, pages[1][1])
--- ```
---@param text string  UTF-8, at most 16384 bytes.
---@return string[][]? pages
---@return string? code
function printserver.paginate(text) end

--- Asks the server of a data folder, running or not yet, to "release" or "cancel" a job, from another program of
--- the same computer. At most 32 wait.
--- Fails: invalid, limit
--- ```lua
--- local printserver = require("printing.server")
--- print(printserver.command("/print", "cancel", "00ff00ff00ff00ff"))
--- ```
---@param data string
---@param op "release"|"cancel"
---@param id string
---@param extra? string  The payment reference or reason. Default none.
---@return true? ok
---@return string? code
---@return string? message
function printserver.command(data, op, id, extra) end

--- A print server.
--- Fails: invalid
---@param config trunkline.cfg.Printd
---@param options printing.server.NewOptions
---@return printing.server.Queue? server
---@return string? code
---@return string? message
function printserver.new(config, options) end

--- Puts a server on the network on `config.port`. Without `options.scheduler`, call `handle.run()`.
--- Fails: in_use, limit, invalid
---@param server printing.server.Queue
---@param options? printing.server.ServeOptions  Default: none set.
---@return table? handle  `{scheduler, run(), close()}`.
---@return string? code
---@return string? message
function printserver.serve(server, options) end

--- Returns this computer's own network as `a.b.c.d/n`, or nil.
---@alias printing.server.LocalNetwork fun(): string?

--- Returns the printers to use, by name.
---@alias printing.server.Printers fun(): table<string, table>

--- For `printserver.new`.
--- Example: { data = "/srv/printd" }
---@class printing.server.NewOptions
---@field data string  Folder.
---@field printers? printing.server.Printers  Default: the attached printers.
---@field localNetwork? printing.server.LocalNetwork  Default: of this computer.
---@field members? accounts.members.Client  Default none.
---@field events? trunkline.events.Journal  For `print.completed`, `print.failed`, `print.progress`. Default none.

--- For `printserver.serve`.
---@class printing.server.ServeOptions
---@field scheduler? trunkline.net.Scheduler  Join this one. Default: a new one.
---@field tick? fun()  Run before each step. Default none.
---@field drawn? fun()  Run after each step. Default none.

--- A job without its text, as `jobs`, `on` and receipts give it.
--- Example: { id = "00ff00ff00ff00ff", state = "held", title = "Menu", pages = 1, printed = 0, price = 2, total = 2, charged = 0, address = "10.0.0.5", order = 1 }
---@class printing.server.Job
---@field id string
---@field state "waiting"|"held"|"printing"|"done"|"failed"
---@field reason? string  Missing when there is nothing to say.
---@field title string
---@field pages integer  Sheets: pages times copies.
---@field printed integer
---@field price? integer  Per page. Missing when free.
---@field total integer
---@field charged integer
---@field unsure? boolean  Missing otherwise.
---@field account? string  Missing for a job without login.
---@field address string
---@field ref? string  Missing without one.
---@field paymentRef? string  Missing until released with one.
---@field order integer
---@field unsurePages? integer  On a receipt. Missing otherwise.
---@field at? integer  On a receipt, milliseconds. Missing otherwise.
---@field copies? integer  On a receipt. Missing otherwise.
---@field count? integer  On a receipt, pages of one copy. Missing otherwise.
---@field done? integer  On a receipt. Missing otherwise.
---@field identity? string  On a receipt. Missing otherwise.

--- A print server.
--- Probe: require("printing.server").new({ name = "P" }, { data = "/probe-print", printers = function() return {} end, events = require("trunkline.events").open({ dir = "/probe-print-events" }) })
---@class printing.server.Queue
---@field config trunkline.cfg.Printd
---@field data string
---@field printers function
---@field supplies table  `{printers, paper, ink}`.
---@field private localNetwork function
---@field private members? table  Missing without members.
---@field private events? table  Missing unless given.
---@field private records table
---@field private order integer
---@field private listeners table
---@field private blocked integer
---@field private uids table
---@field private logins table
---@field private requests table
---@field private log table
---@field private receiptList table
---@field private suppliesAt? number  Missing until asked.
---@field private secret? string  Missing until a login.
---@field private dirty? boolean  Missing until a change.
local Queue = {}

--- Takes new settings.
--- Fails: invalid
---@param config trunkline.cfg.Printd
---@return true? ok
---@return string? code
---@return string? message
function Queue:apply(config) end

--- Calls `handler(event, job)` for "queued", "held", "released", "progress", "done" and "failed".
---@param handler fun(event: string, job: printing.server.Job)
function Queue:on(handler) end

--- The unfinished jobs, oldest first: the server's own records, with their pages.
---@return table[] jobs
function Queue:queue() end

--- Unfinished jobs without their text.
---@return printing.server.Job[] jobs
function Queue:jobs() end

--- The latest receipts, newest first.
---@param n? integer  Default: all kept.
---@return printing.server.Job[] receipts
function Queue:receipts(n) end

--- Stops a job from starting until `release`.
--- Fails: not_found, busy, limit
---@param id string
---@return true? ok
---@return string? code
---@return string? message
function Queue:hold(id) end

--- Releases a held job. For a priced job this is the owner's word that it is paid for.
--- Fails: not_found, invalid, limit
---@param id string
---@param paymentRef? string  At most 128 characters, kept on the receipt. Default none.
---@return true? ok
---@return string? code
---@return string? message
function Queue:release(id, paymentRef) end

--- Cancels an unfinished job; a page already in the printer is taken out first.
--- Fails: not_found
---@param id string
---@param reason? string  Default "cancelled".
---@return true? ok
---@return string? code
---@return string? message
function Queue:cancel(id, reason) end

--- Answers one request of one connection, as the port does.
---@param request table  `{op, ...}`.
---@param session table  Of that connection; start with `{}`.
---@param address string  Of the asker.
---@return table reply  `{ok = true, ...}` or `{ok = false, code, message?}`.
function Queue:handle(request, session, address) end

--- Prints at most one page on each printer. True when a page came out.
---@async
---@return boolean more
function Queue:step() end

--- Seconds until `step` is worth calling again.
---@param progress? boolean  A page came out. Default false.
---@return number seconds
function Queue:delay(progress) end

---@private
function Queue:_identity(name, uid) end

---@private
function Queue:_identities() end

---@private
function Queue:_retire(name) end

---@private
function Queue:_announce(event, job) end

---@private
function Queue:_wake() end

---@private
function Queue:_save(job) end

---@private
function Queue:_receipt(id) end

---@private
function Queue:_close(job) end

---@private
function Queue:_closeEnded() end

---@private
function Queue:_finish(job, state, reason) end

---@private
function Queue:_commands() end

---@private
function Queue:_allowed(address) end

---@private
function Queue:_account(request, session, address) end

---@private
function Queue:_challenge(request, session, address) end

---@private
function Queue:_mode() end

---@private
function Queue:_byRef(owner, ref) end

---@private
function Queue:_print(request, account, identity, address) end

---@private
function Queue:_wait(job, reason) end

---@private
function Queue:_ejected(job, uncertain) end

---@private
function Queue:_page(job, printer) end

---@private
function Queue:_supplies() end

return printserver

--- A print job of this computer's print server changed.
--- From: `printing.server`.
--- On: computer, turtle
--- Example: { id = "0011223344556677", state = "printing", printed = 1, pages = 2 }
--- ```lua
--- local _, id, state, printed, pages = os.pullEvent("trunkline_print_job")
--- print(id, state, printed .. "/" .. pages)
--- ```
---@class event.trunkline_print_job
---@field id string  Job id.
---@field state "waiting"|"held"|"printing"|"done"|"failed"
---@field printed integer  Pages out so far.
---@field pages integer  Pages in all, copies included.
