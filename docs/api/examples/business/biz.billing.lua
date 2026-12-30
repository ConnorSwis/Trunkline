---@meta biz.billing
--- Not part of the mod: this module is in `examples/business/`. With the folder in `/pkg/business`, set
--- `package.path = "/pkg/business/?.lua;" .. package.path` before `require("biz.billing")`.
---
--- On: computer
---
--- Invoices, repeated invoices and agreed charges, for the one who is paid.
--- An invoice has three separate answers: approval (did the payer say yes), settlement (was it paid: through the
--- bank, or marked by a person) and fulfillment (was it delivered). Money moves through `biz.pay` and the bank's
--- agreements (mandates). Nothing runs by itself: call `tick`. Times are in ms, `every` in seconds.

--- Books of invoices.
--- ```lua
--- local billing = require("biz.billing")
--- local rent = assert(billing.open("/lodge"))
--- local bill = assert(rent:create({ subject = "ada", amount = 8 }))
--- rent:settleManual(bill.id, "bo")
--- print(rent:get(bill.id).settlement, #rent:list())
--- ```
---@class biz.billing
---@field MAX_INVOICES integer  500.
---@field MAX_MANDATES integer  200.
---@field MAX_CHARGES integer  500.
---@field KEEP integer  Milliseconds a finished record is kept at least: 30 days.
---@field MIN_EVERY integer  Shortest period in seconds: 3600.
---@field CHECKS integer  Banks asked by one `tick`: 3.
---@field BACKOFF integer[]  Seconds between askings.
---@field CHARGE_LIFE integer  Seconds a signed charge stays good: 86400.
---@field MAX_REFS integer  Payment links remembered for an invoice: 4.
local billing = {}

--- Opens the books in a folder.
--- Fails: invalid
---@param dir string
---@param options? biz.billing.Options  Default: none; then no links or charges.
---@return biz.billing.Billing? billing
---@return string? code
---@return string? message
function billing.open(dir, options) end

--- For `billing.open`.
---@class biz.billing.Options
---@field pay? biz.pay.Pay  The bank and your account. Without it no payment links.
---@field events? trunkline.events.Journal  Default none.
---@field domain? string  Your host, which signs charges. Default: taken from the first `back` of `mandateUrl`.
---@field cert? table  Default: the stored certificate of `domain`.
---@field bank? string  Used without `pay`. Default none.
---@field account? string  Used without `pay`. Default none.
---@field max? integer  Invoices, at most 500. Default 500.
---@field sign? function  Default `secure.sign`.
---@field verify? function  Default `secure.verifySigned`.
---@field post? fun(url: string, body: string, headers: table): table?  Default: an HTTP POST.

--- For `Billing:create`.
---@class biz.billing.CreateOptions
---@field subject string  Who owes, 1 to 80 characters.
---@field amount integer  1 to 1000000.
---@field what? string  At most 40. Default none.
---@field due? number  Milliseconds since 1970. Default none.
---@field every? integer  Repeat in seconds, an hour to 366 days. Default: once.
---@field info? any  At most 1024 bytes written out. Default none.

--- Whether the payer said yes.
---@alias biz.billing.Approval "none"|"approved"

--- Whether it was paid. "manual": marked by a person.
---@alias biz.billing.Settlement "open"|"paid"|"manual"|"refunded"

--- Whether it was delivered.
---@alias biz.billing.Fulfillment "none"|"fulfilling"|"review"|"done"

--- One invoice.
--- No example: it has a random id and times of a run.
---@class biz.billing.Invoice
---@field id string  16 hex digits.
---@field subject string
---@field amount integer
---@field what? string  Missing unless given.
---@field due? number  Missing unless given.
---@field every? integer  Missing unless repeated; gone when cancelled.
---@field info? any  Missing unless given.
---@field approval biz.billing.Approval
---@field settlement biz.billing.Settlement
---@field fulfillment biz.billing.Fulfillment
---@field cancelled? integer  Milliseconds. Missing unless cancelled.
---@field period integer  From 1.
---@field next? number  When the next period begins. Missing unless repeated.
---@field ref? string  The paying order. Missing unless paid at the bank.
---@field by? string  Who took a manual payment. Missing otherwise.
---@field note? string  Missing unless given.
---@field paidTwice? string  Reference of a second payment. Missing normally.

--- Delivers: true, or false and why when it did nothing.
---@alias biz.billing.Handler fun(invoice: biz.billing.Invoice): boolean, string?

--- A handler with a way to look at the world after a stop in the middle.
---@class biz.billing.HandlerOptions
---@field apply biz.billing.Handler
---@field verify? fun(invoice: biz.billing.Invoice): "done"|"not_done"|"unknown", string?  Without it such a delivery goes to review.

--- For `Billing:mandateUrl`.
---@class biz.billing.MandateOptions
---@field ref string  Yours, 1 to 32 hex digits.
---@field cap integer  Most taken each period.
---@field every integer  Period in seconds, 3600 or more.
---@field back string  An https page of yours.
---@field what? string  Cut to 40. Default none.

--- What the bank says of an agreement.
--- No example: the bank's signed answer.
---@class biz.billing.Mandate
---@field mandate string  The bank's id.
---@field ref string
---@field payer string
---@field cap integer
---@field every integer  Seconds.
---@field used integer  Taken in this period.
---@field state "live"|"cancelled"

--- Invoices, agreements and charges of one seller.
--- Probe: require("biz.billing").open("/probe-billing")
---@class biz.billing.Billing
---@field pay? biz.pay.Pay  Missing unless given.
---@field events? trunkline.events.Journal  Missing unless given.
---@field domain? string  Missing until known.
---@field cert? table  Missing unless given.
---@field bank? string  Missing without `pay` or `bank`.
---@field account? string  Missing without `pay` or `account`.
---@field max integer
---@field invoices trunkline.db.Table
---@field mandates trunkline.db.Table
---@field charges trunkline.db.Table
---@field ops trunkline.ops.Journal
---@field sign function
---@field verify function
---@field post function
local Billing = {}

---@private
function Billing:_emit(kind, data, subject) end
---@private
function Billing:_invoice(id) end
---@private
function Billing:_change(row, changes) end
---@private
function Billing:_take(row) end
---@private
function Billing:_certificate(domain) end
---@private
function Billing:_ask(path, purpose, payload) end
---@private
function Billing:_send(row) end

--- Makes an invoice.
--- Fails: invalid, limit
---@param invoice biz.billing.CreateOptions
---@return biz.billing.Invoice? invoice
---@return string? code
---@return string? message
function Billing:create(invoice) end

--- One invoice.
--- Fails: not_found
---@param id string
---@return biz.billing.Invoice? invoice
---@return string? code
---@return string? message
function Billing:get(id) end

--- Invoices, oldest first.
---@param filter? table  Field values, such as `{ subject = "ada", settlement = "open" }`. Default: all.
---@return biz.billing.Invoice[]? invoices
---@return string? code
---@return string? message
function Billing:list(filter) end

--- The payer said yes.
--- Fails: not_found, denied, revoked
---@param id string
---@param subject string  Must be the one the invoice is for.
---@return biz.billing.Invoice? invoice
---@return string? code
---@return string? message
function Billing:approve(id, subject) end

--- The page at the bank where this invoice is paid. While one link can still be paid it is given again.
--- Fails: invalid, not_found, revoked, conflict, limit
---@async
---@param id string
---@param back? string  An https page of yours. Default none.
---@return string? url
---@return string? code
---@return string? message
function Billing:link(id, back) end

--- Asks the bank and notes what it says: paid, or given back.
--- Fails: not_found
---@async
---@param id string
---@return biz.billing.Invoice? invoice
---@return string? code
---@return string? message
function Billing:settle(id) end

--- Notes a payment made outside the bank (cash, a swap).
--- Fails: invalid, not_found, revoked, conflict
---@param id string
---@param by string  Who took it.
---@param note? string  Cut to 120. Default none.
---@return biz.billing.Invoice? invoice
---@return string? code
---@return string? message
function Billing:settleManual(id, by, note) end

--- Delivers a paid invoice, once. An error without a handler. Also the codes `done`, `unpaid`.
--- Fails: not_found, review, busy, invalid
---@async
---@param id string
---@param handler biz.billing.Handler|biz.billing.HandlerOptions
---@return biz.billing.Invoice? invoice
---@return string? code
---@return string? message
function Billing:fulfil(id, handler) end

--- What a person found about a delivery under review.
--- Fails: not_found, conflict, invalid
---@param id string
---@param outcome biz.pay.Outcome
---@param by string  Who decided.
---@param note? string  Default none.
---@return biz.billing.Invoice? invoice
---@return string? code
---@return string? message
function Billing:resolve(id, outcome, by, note) end

--- Stops it: no further periods, no more paying. Money already paid is not given back by this.
--- Fails: not_found
---@param id string
---@param by? string  Default "".
---@return biz.billing.Invoice? invoice
---@return string? code
---@return string? message
function Billing:cancel(id, by) end

--- The page where the payee gives a paid invoice back.
--- Fails: not_found, invalid
---@param id string
---@param back string  An https page of yours.
---@return string? url
---@return string? code
---@return string? message
function Billing:refundLink(id, back) end

--- The page where a customer agrees that you may take up to `cap` each period.
--- Fails: invalid, limit
---@param request biz.billing.MandateOptions
---@return string? url
---@return string? code
---@return string? message
function Billing:mandateUrl(request) end

--- What the bank says of an agreement.
--- Fails: invalid, not_found, busy, denied
---@async
---@param ref string  Your ref.
---@return biz.billing.Mandate? mandate
---@return string? code
---@return string? message
function Billing:mandate(ref) end

--- Takes an amount under an agreement. The same ref is never taken twice: after "busy" call again with it.
--- "limit" is over the cap, "denied" no money.
--- Fails: invalid, limit, revoked, denied, rate_limited, expired, busy, conflict
---@async
---@param mandate string  The bank's id of the agreement.
---@param ref string  1 to 32 hex digits, names this charge.
---@param amount integer
---@return "paid"? paid
---@return string? code
---@return string? message
function Billing:charge(mandate, ref, amount) end

--- Ends an agreement.
--- Fails: invalid, not_found, busy
---@async
---@param mandate string  The bank's id.
---@return true? ok
---@return string? code
---@return string? message
function Billing:stopMandate(mandate) end

--- Asks the bank about open links (3 at a time) and unanswered charges, and begins the next period of repeated
--- invoices which were paid and delivered.
---@async
---@return number? due  When more is due (ms), or nil.
---@return string? code
---@return string? message
function Billing:tick() end

return billing
