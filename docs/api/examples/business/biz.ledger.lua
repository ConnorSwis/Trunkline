---@meta biz.ledger
--- Not part of the mod: this module is in `examples/business/`. With the folder in `/pkg/business`, set
--- `package.path = "/pkg/business/?.lua;" .. package.path` before `require("biz.ledger")`.
---
--- On: computer
---
--- The books of a bank: one journal line for each movement of money or items.
--- "cash" stands for the world outside, so the vault holds minus its balance. Around the journal: frozen accounts,
--- business accounts, standing orders, swaps, agreed charges (mandates), fees and corrections. Whole numbers only.
--- A repeated id does nothing the second time.

--- Opening the books.
--- ```lua
--- local ledger = require("biz.ledger")
--- local books = ledger.open("/mint")
--- books:post("d1", "cash", "ada", 30, "deposit")
--- books:post("p1", "ada", "bo", 12, "tools")
--- print(books:balance("ada"), books:balance("bo"), books:owed())
--- ```
---@class biz.ledger
---@field MAX integer  Most money in one line: 1000000.
---@field FEES string  "#fees".
---@field COMPACT integer  Journal bytes past which it is folded: 131072.
---@field KEEP integer  Newest movements kept: 200.
---@field MIN_FREE integer  Free disk bytes needed for new business: 32768.
---@field TILL string  "#till".
---@field MAX_PEOPLE integer  Of one business: 20.
---@field MAX_BUSINESSES integer  100.
---@field MAX_STANDING integer  200.
---@field PER_STANDING integer  Standing orders from one account: 10.
---@field MAX_OFFERS integer  200.
---@field PER_OFFERS integer  Offers by one account: 5.
---@field OFFERS_TO integer  Offers to one account: 10.
---@field MAX_MANDATES integer  200.
---@field PER_MANDATES integer  From one account: 10.
---@field MIN_EVERY integer  Shortest mandate period, ms: 3600000.
---@field MAX_EVERY integer  366 days, ms.
---@field CHARGE_GAP integer  Ms between two charges of one mandate: 60000.
---@field MAX_EXPIRES integer  Seconds a payment may lie ahead: 30 days.
---@field FORGET integer  Ms after its date when a line may go: 7 days.
---@field OLD_KEEP integer  Such lines kept all the same: 300.
---@field DAYS integer  Days of folded records: 31.
---@field MAX_DAYS integer  Day records: 500.
---@field MAX_DAY_ITEMS integer  Item kinds in day records: 1000.
local ledger = {}

--- Reads the journal and settings in a folder, which is made if missing. An error when the journal is damaged.
---@param dir string
---@return biz.ledger.Ledger books
function ledger.open(dir) end

--- For `Ledger:post`.
---@class biz.ledger.PostOptions
---@field by? string  Who did it. Default none.
---@field reason? string  Default none.
---@field fee? integer  Paid by `from` besides. Default 0.
---@field force? boolean  Past freezes, limits and a full disk. Default false.
---@field items? biz.holdings.MoveOptions[]  Items moving in the same line. Default none.
---@field restore? boolean  Items physically there already: recorded whatever the limits say. Default false.
---@field expires? integer  Seconds since 1970 before which it must happen. Default none.
---@field exp? integer  A date kept without refusing. Default none.
---@field mandate? table  `{ id, period, used }`, set by `charge`. Default none.

--- For `Ledger:setPerson`.
---@class biz.ledger.PersonOptions
---@field manager? boolean  Default false.
---@field limit? integer  Most spent in a day. Default: any.

--- For `Ledger:addStanding`.
---@class biz.ledger.StandingOptions
---@field id string
---@field from string
---@field to string
---@field amount integer
---@field every integer  Milliseconds.
---@field by string
---@field next? integer  Set by the books. Default: one period from now.
---@field failed? string  Why the last payment did not happen. Missing when it did.

--- One side of a swap: money, or items.
---@class biz.ledger.SideOptions
---@field amount? integer  Default: this side is items.
---@field key? string  Default: this side is money.
---@field count? integer  With `key`. Default: none.

--- For `Ledger:addOffer`.
---@class biz.ledger.OfferOptions
---@field id string
---@field from string
---@field to string
---@field give biz.ledger.SideOptions
---@field want? biz.ledger.SideOptions  Without it a gift of an item.
---@field at? integer  Set by the books. Default: now.

--- For `Ledger:addMandate`: the payee's site may take up to `cap` from `from` each `every`.
---@class biz.ledger.MandateOptions
---@field id string
---@field from string
---@field to string
---@field cap integer
---@field every integer  Milliseconds.
---@field by? string  Who agreed. Default none.
---@field iss string  The site which may take.
---@field ref string
---@field what? string  Default none.
---@field start? integer  Set by the books. Default: now.
---@field uid? string  Set by the books. Missing for a business.
---@field cancelled? integer  Missing while live.

--- One line of the journal. A folded line has `old` and no memo.
--- Example: { id = "d1", from = "cash", to = "ada", amount = 30, memo = "deposit", at = 1735000000000 }
---@class biz.ledger.Entry
---@field id string
---@field from string
---@field to string
---@field amount integer  0 when only items move.
---@field memo? string  Missing on a folded line.
---@field at integer  Milliseconds since 1970.
---@field by? string  Missing unless given.
---@field reason? string  Missing unless given.
---@field items? biz.holdings.MoveOptions[]  Missing without items.
---@field exp? integer  Missing unless dated.
---@field mandate? string  Missing unless charged.
---@field period? integer  Missing unless charged.
---@field used? integer  Missing unless charged.
---@field old? boolean  Missing unless folded.

--- The size of the books.
--- Example: { bytes = 240, entries = 2, old = 0 }
---@class biz.ledger.Stats
---@field bytes integer
---@field entries integer
---@field old integer

--- Today's movements, and what is held for whom.
--- Example: { deposits = 30, withdrawals = 0, transfers = 1, moved = 12, fees = 0, accounts = 2, owed = 30, earned = 0 }
---@class biz.ledger.Summary
---@field deposits integer
---@field withdrawals integer
---@field transfers integer
---@field moved integer
---@field fees integer
---@field accounts integer  With a balance.
---@field items? integer  Item only lines today. Missing when none.
---@field owed integer
---@field earned integer

--- The books of one bank.
--- Probe: require("biz.ledger").open("/probe-ledger")
---@class biz.ledger.Ledger
---@field dir string
---@field path string  The journal.
---@field balances table<string, integer>
---@field done table<string, biz.ledger.Entry>  By id.
---@field entries biz.ledger.Entry[]
---@field old biz.ledger.Entry[]
---@field firsts table<string, integer>
---@field items biz.holdings.Book
---@field usage table<string, table>
---@field today table
---@field days table<string, table>
---@field size integer  Bytes of the journal.
---@field compactAt integer
---@field settings table  frozen, staff, business, standing, outbox, seen, offers, shops, mandates, holders, fee.
---@field findHolder? function  Missing until `identify`.
---@field failed? table  Missing unless a compaction failed.
local Ledger = {}

---@private
function Ledger:_sweepOffers() end
---@private
function Ledger:_sweepMandates() end
---@private
function Ledger:_period(mandate) end

--- Whether there is disk left for new business.
---@return boolean room
function Ledger:room() end

--- Folds all but the newest movements into a snapshot.
---@return boolean done
function Ledger:compact() end

--- Writes the settings. Call it after changing `settings` yourself.
function Ledger:save() end

--- Writes one line to the audit log.
---@param who string
---@param what string  Cut to 200.
function Ledger:log(who, what) end

--- The size of the books.
---@return biz.ledger.Stats stats
function Ledger:stats() end

--- What an account holds.
---@param name string
---@param at? integer  Just before this time (ms). Default now.
---@return integer balance
function Ledger:balance(name, at) end

--- What the vault must hold: minus the balance of "cash".
---@return integer owed
function Ledger:owed() end

--- Moves money, items or both. An id used before gives its line.
---@param id string
---@param from string
---@param to string
---@param amount integer  0 when only items move.
---@param memo? string  Default none.
---@param options? biz.ledger.PostOptions  Default: none.
---@return biz.ledger.Entry? entry
---@return string? message  Why not.
function Ledger:post(id, from, to, amount, memo, options) end

--- Publishes an offer to swap or give; nothing is set aside.
---@param offer biz.ledger.OfferOptions
---@return true? ok
---@return string? message
function Ledger:addOffer(offer) end

--- The open offers made by or to a name, oldest first. An offer lasts a day.
---@param name string
---@return biz.ledger.OfferOptions[] offers
function Ledger:offersOf(name) end

--- Removes an offer.
---@param id string
function Ledger:dropOffer(id) end

--- The other side says yes: both halves in one line.
---@param id string
---@param who string
---@return biz.ledger.Entry? entry
---@return string? message
function Ledger:acceptOffer(id, who) end

--- A visible correction of the items by the owner.
---@param id string
---@param from string
---@param to string
---@param key string
---@param count integer
---@param by string
---@param reason string  3 or more characters; customers can read it.
---@param counts table<string, integer>  What the vault holds.
---@return biz.ledger.Entry? entry
---@return string? message
function Ledger:correctItem(id, from, to, key, count, by, reason, counts) end

--- The line with this id.
---@param id string
---@return biz.ledger.Entry? entry
function Ledger:entry(id) end

--- The `ready` and `accept` of `Counter:takeIn` for an account.
---@param account string
---@return fun(): boolean?, string? ready
---@return fun(key: string, count: integer): boolean?, string? accept
function Ledger:intake(account) end

--- Movements, newest first.
---@param name? string  Default: of everybody.
---@param count? integer  Default: all which are kept.
---@param since? integer  Ms; older ones are left out. Default: none.
---@return biz.ledger.Entry[] entries
function Ledger:history(name, count, since) end

--- A visible correction of money by the owner.
---@param id string
---@param from string
---@param to string
---@param amount integer
---@param by string
---@param reason string  3 or more characters.
---@param held? integer  Value in the vault; needed when "cash" is `from` or `to`. Default none.
---@return biz.ledger.Entry? entry
---@return string? message
function Ledger:correct(id, from, to, amount, by, reason, held) end

--- Freezes an account, or with no reason lifts it.
---@param name string
---@param by string
---@param reason? string  Without it the account is unfrozen.
---@param owners? boolean  Only the owner may lift it. Default false.
function Ledger:freeze(name, by, reason, owners) end

--- Whether the account still holds an item it had before a time.
---@param name string
---@param at integer  Ms.
---@return boolean held
function Ledger:heldBefore(name, at) end

--- When money or goods first moved to or from a name (ms).
---@param name string
---@return integer? at
function Ledger:firstSeen(name) end

--- Takes from a name everything which lets somebody act: staff, business roles, orders, offers and agreements. The
--- money and history stay.
---@param name string
function Ledger:forget(name) end

--- Opens a shared account.
---@param name string
---@param manager string
---@return true? ok
---@return string? message
function Ledger:createBusiness(name, manager) end

--- Adds, changes or removes a person of a business. A manager always stays.
---@param name string
---@param who string
---@param person? biz.ledger.PersonOptions  Without it `who` is removed.
---@param by string  A manager.
---@return true? ok
---@return string? message
function Ledger:setPerson(name, who, person, by) end

--- What a person spent from an account today.
---@param name string
---@param who string
---@return integer total
function Ledger:spentToday(name, who) end

--- Whether a person may spend an amount from a business account.
---@param name string
---@param who string
---@param amount integer
---@return true? ok
---@return string? message
function Ledger:canSpend(name, who, amount) end

--- The business accounts of a person, sorted.
---@param who string
---@return string[] names
function Ledger:businessesOf(who) end

--- A standing order; the first payment is one period from now.
---@param order biz.ledger.StandingOptions
---@return true? ok
---@return string? message
function Ledger:addStanding(order) end

--- The standing orders paid from a name.
---@param name string
---@return biz.ledger.StandingOptions[] orders
function Ledger:standingOf(name) end

--- Stops a standing order.
---@param id string
---@param by string
function Ledger:cancelStanding(id, by) end

--- Pays the standing orders which are due. Call it now and then.
function Ledger:runStanding() end

--- The mandate for a payee's ref, or the newest for it.
---@param to string
---@param ref string
---@param from? string  Default: any account.
---@return biz.ledger.MandateOptions? mandate
function Ledger:findMandate(to, ref, from) end

--- Makes a mandate. The same one is given again instead of a second.
---@param mandate biz.ledger.MandateOptions
---@return biz.ledger.MandateOptions? mandate
---@return string? message
function Ledger:addMandate(mandate) end

--- A mandate, what is used of its cap in this period, and whether it is live.
---@param id string
---@return biz.ledger.MandateOptions? mandate
---@return integer? used
---@return "live"|"cancelled"? state
function Ledger:mandate(id) end

--- The live mandates which take from an account.
---@param name string
---@return biz.ledger.MandateOptions[] mandates
function Ledger:mandatesOf(name) end

--- Takes an amount under a mandate. The second value is whether the line is new; on failure a word (`cap`,
--- `cancelled`, `funds`, `frozen`, `expired`, `rate_limited`, `conflict`, `limit`) and why.
---@param id string
---@param ref string
---@param amount integer
---@param exp integer  Seconds: the last moment it may be made.
---@return biz.ledger.Entry? entry
---@return boolean|string freshOrWord
---@return string? message
function Ledger:charge(id, ref, amount, exp) end

--- Ends a mandate.
---@param id string
---@param by string
---@return biz.ledger.MandateOptions? mandate
---@return boolean|string changedOrMessage  False when it was cancelled before.
function Ledger:cancelMandate(id, by) end

--- Notes who holds an account name. Another id at the name loses its rights and freezes until the owner decides.
---@param name string
---@param uid string
---@return true? ok
---@return string? message
function Ledger:bind(name, uid) end

--- The owner's decision: the account belongs to `uid` from now on, and is unfrozen.
---@param name string
---@param uid string
---@param by string
---@return true ok
function Ledger:rebind(name, uid, by) end

--- Tells the books how to ask who has a name now.
---@param find fun(name: string): string?
function Ledger:identify(find) end

--- Binds a name to whoever has it now. Businesses, "cash" and "#" accounts have no holder.
---@param name? string  Without it nothing is bound.
---@return true? ok
---@return string? message
function Ledger:holds(name) end

--- Today's movements and what is held for whom.
---@return biz.ledger.Summary summary
function Ledger:summary() end

return ledger
