---@meta biz.agree
--- Not part of the mod: this module is in `examples/business/`. With the folder in `/pkg/business`, set
--- `package.path = "/pkg/business/?.lua;" .. package.path` before `require("biz.agree")`.
---
--- On: computer
---
--- Asks a person on their phone and does something once if they say yes.
--- A request has an id of yours: it is checked again at the moment it is carried out, the same id is not done twice,
--- and with a file the results survive a restart. The phone is a `biz.approve` object.

--- Makes the object which asks.
--- ```lua
--- local agree = require("biz.agree")
--- local gate = assert(agree.new({ approve = {},
---   run = function() return true end }))
--- print(agree.EXPIRES, gate:get("gate-1"))
--- ```
---@class biz.agree
---@field EXPIRES integer  Seconds a phone has to answer: 180.
---@field MAX integer  Questions asked and not yet answered: 200.
---@field KEEP integer  Answered ones remembered: 50.
local agree = {}

--- A new object. When the file has a request which was cut off while being carried out, it becomes "paid" if
--- `done(id)` says so, else "failed".
--- Fails: invalid
---@param options biz.agree.Options
---@return biz.agree.Agree? agree
---@return string? code
---@return string? message
function agree.new(options) end

--- For `agree.new`.
---@class biz.agree.Options
---@field approve biz.approve.Approve  Asks the phone.
---@field run fun(p: biz.agree.Request): boolean?, string?  Does it: true, or nil and why. It may meet the same `p.id` twice.
---@field check? fun(p: biz.agree.Request): boolean?, string?  Asked again just before `run`. Default: none.
---@field done? fun(id: string): boolean  Whether that id happened already. Default: none.
---@field path? string  File which keeps requests and results across restarts. Without it memory only.
---@field max? integer|false  Waiting questions. Default `agree.MAX`; false for only the phone's limits.
---@field keep? integer  Records kept before answered ones are dropped. Default `agree.KEEP`.
---@field fromOthers? integer  Requests with `p.other` which may wait for one payer. Default: no limit.
---@field unlinked? string  Said when the payer has no phone linked. Default "Link your phone first.".
---@field broke? string  `p.why` when `run` raised an error. Default "It could not be done.".
---@field expires? integer  Seconds the phone has to answer. Default `agree.EXPIRES`.

--- Where a request stands.
---@alias biz.agree.State "asked"|"paying"|"paid"|"declined"|"failed"

--- One request. Your own fields may be added.
--- No example: it holds your own fields.
---@class biz.agree.Request
---@field id string  Yours.
---@field payer? string  Who is asked. Missing in the answer for an id which `done` knows.
---@field other? boolean  Missing unless the payer did not start it.
---@field from? string  The account to pay from. Missing when yours does not say.
---@field state? biz.agree.State  Missing until asked.
---@field why? string  Why it failed. Missing otherwise.
---@field said? string  What a success says; `run` may set it. Default "Done.".
---@field approval? string  The id at the phone. Missing until asked.

--- What the phone shows. Longer text is cut: `title` and `to` at 60, `amount` at 30, 6 lines of 60.
---@class biz.agree.ShownOptions
---@field title string
---@field amount? string  The price or the things. Default none.
---@field to? string  Default none.
---@field lines? string[]  Default none.

--- Requests asked of phones.
--- Probe: require("biz.agree").new({ approve = require("biz.approve").new("/probe-agree", { host = "probe.mc" }), run = function() return true end })
---@class biz.agree.Agree
---@field approve biz.approve.Approve
---@field run_ function  `options.run`.
---@field check? function  Missing unless given.
---@field done? function  Missing unless given.
---@field path? string  Missing when kept in memory only.
---@field max integer|false
---@field keep integer
---@field fromOthers? integer  Missing without a limit.
---@field unlinked string
---@field broke string
---@field expires integer
---@field pending table<string, biz.agree.Request>  By id.
---@field byApproval table<string, biz.agree.Request>  By the phone's id.
local Agree = {}

---@private
function Agree:_save() end

--- The request with this id.
---@param id string
---@return biz.agree.Request? p
function Agree:get(id) end

--- Forgets a request; nothing is done when its answer arrives.
---@param id string
function Agree:forget(id) end

--- Acts on the answer of a request, if there is one by now. Raises the error of `run` or `check` if one did.
---@param p biz.agree.Request
function Agree:settle(p) end

--- The answer of a phone arrived (the event `trunkline_approval`). `run` does this.
---@param approval string  The phone's id.
function Agree:approved(approval) end

---@private
function Agree:_waitingFrom(payer) end

--- Asks `p.payer` on their phone. Returns `p` with state "asked", or the earlier request with this id, or
--- `{ id, state = "paid" }` when `done(id)` says so.
--- Fails: busy, limit, not_found, invalid
---@param p biz.agree.Request  `id` and `payer`, then your fields.
---@param shown biz.agree.ShownOptions
---@return biz.agree.Request? request
---@return string? code
---@return string? message
function Agree:ask(p, shown) end

--- The sentence for a page which waits.
---@param p biz.agree.Request
---@return string? text
function Agree:say(p) end

--- Acts on phone answers as they arrive.
---@param scheduler trunkline.net.Scheduler
function Agree:run(scheduler) end

return agree
