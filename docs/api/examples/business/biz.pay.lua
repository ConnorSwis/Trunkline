---@meta biz.pay
--- Not part of the mod: this module is in `examples/business/`. With the folder in `/pkg/business`, set
--- `package.path = "/pkg/business/?.lua;" .. package.path` before `require("biz.pay")`.
---
--- On: computer
---
--- Takes payments through a bank which speaks the checkout protocol (`biz.checkout` is such a bank).
--- The buyer goes to the bank's page and back; the site then asks for the bank's signed receipt and believes nothing
--- else. A link says until when it may be paid, and `fulfil` hands a paid order over once, also across restarts.

--- A seller's side.
--- ```lua
--- local pay = require("biz.pay")
--- local till = pay.new({ bank = "bank.mc", account = "kiosk",
---   data = "/kiosk" })
--- local order = assert(till:request(5, { what = "Map" }))
--- print(order.state, order.amount, #till:orders())
--- ```
---@class biz.pay
---@field MAX_AMOUNT integer  1000000.
---@field KEEP integer  Milliseconds an unpaid order is kept: 3600000.
---@field PER_BUYER integer  Unpaid orders of one buyer: 5.
---@field MAX_UNPAID integer  Unpaid orders: 200.
---@field MAX_ORDERS integer  500.
---@field MAX_BYTES integer  Bytes of the table of orders: 196608.
---@field ROOM integer  Bytes kept free for a new order: 8192.
---@field EXPIRES integer  Seconds a new link may be paid: 3600.
---@field MAX_EXPIRES integer  30 days in seconds.
---@field CHECKS integer  Orders `resume` asks about at one time: 3.
---@field BACKOFF integer[]  Seconds between askings.
local pay = {}

--- A seller's object. An error without `bank` and `account`.
---@param options biz.pay.Options
---@return biz.pay.Pay pay
function pay.new(options) end

--- For `pay.new`.
---@class biz.pay.Options
---@field bank string  The bank's host name.
---@field account string  Yours at that bank.
---@field data? string  Folder. Default "/srv/pay".
---@field db? trunkline.db.Database  Default: one in `data`.
---@field ops? trunkline.ops.Journal  Default: one in `data` or beside `db`.
---@field events? trunkline.events.Journal  Told of payments. Default none.
---@field expires? integer  Seconds a link may be paid. Default 3600.
---@field fetch? fun(url: string): table?  Default: an HTTP GET.
---@field verify? fun(token: string, purpose: string): table?, string?  Default `secure.verifySigned`.

--- For `Pay:request`.
---@class biz.pay.RequestOptions
---@field back? string  https page of this site, one path part; the bank sends the buyer there with `?order=`. Default none.
---@field buyer? string  Who asks, such as `request.remoteAddress`. Default "".
---@field info? table  Kept with the order. Default none.
---@field what? string  A few words the bank shows beside the price, cut to 40. Default none.
---@field subject? string  Whom it is for. Default none.
---@field expires? integer  Seconds the link may be paid, 60 to 30 days. Default: the object's.

--- Where an order stands. "delivered": the bank put the goods in the buyer's account.
---@alias biz.pay.State "new"|"paid"|"fulfilling"|"review"|"done"|"delivered"|"refunded"

--- What a person found about an order.
---@alias biz.pay.Outcome "done"|"retry"|"refunded"

--- One order, a row of the table.
--- No example: it has a random reference and times of a run.
---@class biz.pay.Order
---@field id integer
---@field ref string  32 hex digits.
---@field amount integer
---@field state biz.pay.State
---@field buyer string
---@field created integer  Milliseconds since 1970.
---@field info? any  Missing unless given.
---@field exp? integer  Seconds since 1970 the link lapses. Missing on old rows.
---@field subject? string  Missing unless given.
---@field url? string  Where to send the buyer. Missing except from `request`.
---@field paid? integer  Milliseconds. Missing until paid.
---@field done? integer  Milliseconds. Missing until handed over by `fulfil`.
---@field op? string  Name of the hand-over. Missing until `fulfil`.
---@field round? integer  Missing unless released and claimed again.
---@field nextCheck? integer  Missing until `resume` asked.
---@field checks? integer  Missing until `resume` asked.
---@field tried? integer  Missing unless a hand-over failed in `resume`.
---@field evidence? any  Missing except from `review`.

--- Hands an order over: true when it did, or false and why when it did nothing.
---@alias biz.pay.Handler fun(order: biz.pay.Order): boolean, string?

--- A handler with a way to look at the world after a stop in the middle.
---@class biz.pay.HandlerOptions
---@field apply biz.pay.Handler
---@field verify? fun(order: biz.pay.Order): "done"|"not_done"|"unknown", string?  Without it such an order goes to "review".

--- A seller's orders.
--- Probe: require("biz.pay").new({ bank = "bank.mc", account = "kiosk", data = "/probe-pay" })
---@class biz.pay.Pay
---@field bank string
---@field account string
---@field events? trunkline.events.Journal  Missing unless given.
---@field expires integer
---@field ops trunkline.ops.Journal
---@field table trunkline.db.Table  The orders.
---@field fetch function
---@field verify function
---@field unasked? table<integer, boolean>  Missing until `resume`.
local Pay = {}

---@private
function Pay:_row(ref) end
---@private
function Pay:_advance(ref, from, changes) end
---@private
function Pay:_receiptUrl(ref) end
---@private
function Pay:_emit(kind, data, subject) end
---@private
function Pay:_room(buyer) end
---@private
function Pay:_refunded(ref) end

--- Starts a payment. Send the buyer to `order.url`.
--- Fails: invalid, limit
---@async
---@param amount integer  1 to 1000000.
---@param options? biz.pay.RequestOptions  Default: none.
---@return biz.pay.Order? order
---@return string? code
---@return string? message
function Pay:request(amount, options) end

--- The order, asking the bank while it is not paid.
--- Fails: not_found
---@async
---@param ref string
---@return biz.pay.Order? order
---@return string? code
---@return string? message
function Pay:check(ref) end

--- The paid order, the first time only: it is marked done before you hand anything over.
--- Also the codes `delivered`, `done`, `unpaid`, `refunded`.
--- Fails: not_found
---@async
---@param ref string
---@return biz.pay.Order? order
---@return string? code
---@return string? message
function Pay:claim(ref) end

--- Hands a paid order over, once. Returns the order and "done". An error without a handler.
--- Also the codes `delivered`, `done`, `unpaid`, `refunded`.
--- Fails: not_found, review, busy, invalid
---@async
---@param ref string
---@param handler biz.pay.Handler|biz.pay.HandlerOptions
---@return biz.pay.Order? order
---@return string? code  "done" on success.
---@return string? message
function Pay:fulfil(ref, handler) end

--- Orders which need a person, with what is known.
---@return biz.pay.Order[] orders
function Pay:review() end

--- What a person found about an order under review: "retry" means nothing was handed over.
--- Fails: not_found, conflict, invalid
---@param ref string
---@param outcome biz.pay.Outcome
---@param by string  Who decided.
---@param note? string  Default none.
---@return biz.pay.Order? order
---@return string? code
---@return string? message
function Pay:resolve(ref, outcome, by, note) end

--- Looks again without the buyer: asks the bank about unpaid orders (at most 3 at a time, less often as time
--- passes) and, with a handler, hands over what is paid or was left in the middle. Orders of an invoice are left to
--- `biz.billing`. Call it at the start and every 30 s.
---@async
---@param handler? biz.pay.Handler|biz.pay.HandlerOptions  Without it nothing is handed over.
---@return integer handed  Orders handed over.
---@return integer asked  Orders asked about.
function Pay:resume(handler) end

--- After `claim`, when handing over failed: the order is paid and waiting again.
--- Fails: invalid
---@param ref string
---@return biz.pay.Order? order
---@return string? code
---@return string? message
function Pay:release(ref) end

--- Orders, newest first.
---@param query? table|fun(row: biz.pay.Order): boolean  As for `db` find, such as `{ state = "paid" }`. Default: all.
---@return biz.pay.Order[]? orders
---@return string? code
---@return string? message
function Pay:orders(query) end

return pay
