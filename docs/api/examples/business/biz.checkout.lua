---@meta biz.checkout
--- Not part of the mod: this module is in `examples/business/`. With the folder in `/pkg/business`, set
--- `package.path = "/pkg/business/?.lua;" .. package.path` before `require("biz.checkout")`.
---
--- On: computer
---
--- The bank's side of the checkout protocol, to put on your own web server.
--- Paying, receipts, refunds, payments between banks, delivery from stock, and agreements by which a seller takes up
--- to an agreed amount each period. The books are a `biz.ledger`, the customer's yes comes from their phone
--- (`biz.approve`), and who is signed in comes from your accounts.

--- A bank's pages.
--- ```lua
--- local checkout = require("biz.checkout")
--- print(checkout.MAX_PENDING, checkout.EXPIRES_IN)
--- print(select(3, checkout.handlers({})))
--- ```
---@class biz.checkout
---@field MAX_PENDING integer  Questions asked and not yet answered: 200.
---@field MAX_OUTBOX integer  Payments to other banks not yet answered: 100.
---@field BACKOFF integer[]  Seconds a bank which does not answer is left alone.
---@field EXPIRES_IN integer  Seconds a phone has to answer: 180.
local checkout = {}

--- The handlers of a bank by path (`/pay`, `/refund`, `/wait`, `/link`, `/mandate`, `/receipt`, `/charge`, `/stock`,
--- `/settle`, `/approvals` and more), and the object which runs it.
--- Fails: invalid
---@param options biz.checkout.Options
---@return table<string, function>? handlers
---@return biz.checkout.Desk|string deskOrCode  The code on failure.
---@return string? message
function checkout.handlers(options) end

--- Who has an account. With `who` the bank uses your sign-in; else `check` and its own sign-in form.
---@class biz.checkout.AccountOptions
---@field exists fun(self: table, name: string): boolean
---@field who? fun(request: trunkline.web.Request, response: trunkline.web.Response): string?  The signed-in name. Without it `check` is needed.
---@field check? fun(self: table, name: string, password: string, address: string): boolean?, string?, string?  Without it `who` is needed.
---@field uid? fun(self: table, name: string): string?  Without it an account does not keep to who holds it.

--- Another bank dealt with.
---@class biz.checkout.PeerOptions
---@field theirs? string  Their account here, which their payments come out of. Without it they cannot pay in.

--- For `checkout.handlers`.
---@class biz.checkout.Options
---@field ledger biz.ledger.Ledger  The books.
---@field approve biz.approve.Approve  Asks phones.
---@field cert table  Signs receipts.
---@field domain string  The bank's host name.
---@field accounts table  A `biz.checkout.AccountOptions`, such as `web.users` or `site.checkout`.
---@field events? trunkline.events.Journal  Default none.
---@field name? string  Default: the domain.
---@field unit? string  Default "coins".
---@field peers? table<string, biz.checkout.PeerOptions>  By host name. Default none.
---@field shop? fun(account: string): string?  The site which may deliver from that account's stock. Default none.
---@field itemName? fun(key: string): string  Default `holdings.pretty`.
---@field sign? function  Default `secure.sign`.
---@field verify? function  Default `secure.verifySigned`.
---@field get? fun(url: string): table?  Default: an HTTP GET.
---@field post? fun(url: string, token: string): table?  Default: an HTTP POST.

--- A running bank.
--- Probe: select(2, require("biz.checkout").handlers({ ledger = require("biz.ledger").open("/probe-checkout"), approve = require("biz.approve").new("/probe-checkout-phones", { host = "bank.mc" }), cert = {}, domain = "bank.mc", accounts = { exists = function() return false end, who = function() end } }))
---@class biz.checkout.Desk
---@field ledger biz.ledger.Ledger
---@field approve biz.approve.Approve
---@field cert table
---@field domain string
---@field accounts table
---@field events? trunkline.events.Journal  Missing unless given.
---@field name string
---@field unit string
---@field peers table<string, biz.checkout.PeerOptions>
---@field shop? function  Missing unless given.
---@field fees string  The fee account.
---@field itemName function
---@field sessions trunkline.web.Sessions
---@field quiet table<string, table>  Banks which did not answer.
---@field sign function
---@field verify function
---@field get function
---@field post function
---@field agreed biz.agree.Agree  Questions to phones.
---@field pending table<string, biz.agree.Request>  By id.
---@field byApproval table<string, biz.agree.Request>  By the phone's id.
local Desk = {}

---@private
function Desk:_emit(kind, data, subject) end
---@private
function Desk:_who(name) end
---@private
function Desk:_cash(amount) end
---@private
function Desk:_known(account) end
---@private
function Desk:_mayUse(name, account) end
---@private
function Desk:_sign(purpose, payload) end
---@private
function Desk:_session(request, response) end
---@private
function Desk:_signed(work) end
---@private
function Desk:_signInPage(request, response, session, note) end
---@private
function Desk:_carryOut(p) end
---@private
function Desk:_settle(p) end
---@private
function Desk:_ask(p, title, shown, lines) end
---@private
function Desk:_orderAt(to, order, amount) end

--- The answer of a phone arrived (the event `trunkline_approval`): act on it now. `run` does this.
---@param approval string  The phone's id.
function Desk:approved(approval) end

--- Pays someone at another bank from an account here; check first that whoever asks may spend from it. The money
--- leaves now; `tick` tells the other bank, and gives it back when that bank refuses.
--- Fails: denied, invalid, limit
---@param id string  Names the payment: letters, digits, `-`, at most 40.
---@param from string
---@param peer string  The other bank, one of `peers`.
---@param to string  The account there.
---@param amount integer
---@return true? ok
---@return string? code
---@return string? message
function Desk:sendToBank(id, from, peer, to, amount) end

--- Tells other banks what is owed to them. Call it now and then; `run` does every 30 s.
---@async
function Desk:tick() end

--- Loops which act on phone answers and `tick` every 30 s.
---@param scheduler trunkline.net.Scheduler
function Desk:run(scheduler) end

return checkout
