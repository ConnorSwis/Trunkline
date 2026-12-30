---@meta biz.counter
--- Not part of the mod: this module is in `examples/business/`. With the folder in `/pkg/business`, set
--- `package.path = "/pkg/business/?.lua;" .. package.path` before `require("biz.counter")`.
---
--- On: computer
---
--- Real things over a real counter, for banks, shops, pawn shops and storage rooms.
--- A vault (one or more inventories) holds what you look after; the counter is where people put things in and take
--- them out. A number on this computer's screen proves that somebody stands there. Every move is written down first
--- and looked at again after a stop. Failure messages are for the person.

--- A vault and a counter.
--- ```lua
--- local counter = require("biz.counter")
--- local box = { list = function() return {} end }
--- local c = assert(counter.new({ dir = "/dock",
---   booked = function() return false end,
---   wrap = function() return box end }))
--- print(c:value({}), c:takeIn("in-1", "ada", {}))
--- ```
---@class biz.counter
---@field LEASE integer  Milliseconds the counter is one person's after the number: 90000.
---@field LIFE integer  Milliseconds one number lasts: 600000.
---@field TRIES integer  Wrong tries of one account or address within `PAUSE`: 5.
---@field PAUSE integer  Milliseconds: 60000.
---@field FULL string  Said when nothing came out because the counter is full.
---@field KEPT integer  Bytes of warnings kept: 600.
local counter = {}

--- A counter. It looks at a move cut short by a stop.
--- Fails: invalid, not_found
---@param options biz.counter.Options
---@return biz.counter.Counter? counter
---@return string? code
---@return string? message
function counter.new(options) end

--- For `counter.new`. Vault and counter are all beside the computer, or all on the cable.
---@class biz.counter.Options
---@field dir string  Data folder: the note of a move, the number and item names.
---@field booked fun(id: string): boolean  Whether your books have that move.
---@field vault? string|string[]  Side or name, or a list. Default "top".
---@field counter? string  Side or name. Default "back".
---@field money? biz.holdings.MoneyOptions[]|fun(): biz.holdings.Money  Items which are money. Default: none.
---@field unit? string|fun(): string  Word for the money. Default "coins".
---@field names? trunkline.items.Names  Default: kept in `dir`.
---@field problem? fun(text: string)  Told what a person should look at. Default: printed, kept and shown with the number.
---@field place? string  For messages. Default "the counter".
---@field heading? string[]  Lines above the number. Default none.
---@field warning? fun(): string?  A line printed below the number. Default none.
---@field screen? table  Terminal for the number. Default: the one the program started on.
---@field wrap? fun(name: string): table?  Default `peripheral.wrap`.

--- For `Counter:takeIn`.
---@class biz.counter.TakeInOptions
---@field book fun(value: integer, items: table<string, integer>): any  Writes it down as theirs; true, or an error.
---@field seen? string  The signature `lying` gave when the person looked. Default: not compared.
---@field ready? fun(): boolean?, string?  True, or nil and why nothing may be taken now. Default: always.
---@field accept? fun(key: string, count: integer): boolean?, string?  Whether that kind is taken; money always is. Default: all.

--- For `Counter:handOut`.
---@class biz.counter.HandOutOptions
---@field book fun(): any, string?  Takes them off the account: something true, or nil and why.
---@field settle? fun(took: table<string, integer>)  What really left the vault: give back what did not. Default none.

--- What `takeIn` did.
--- No example: it depends on what lies in the counter.
---@class biz.counter.Taken
---@field value integer  Money taken in.
---@field items table<string, integer>  Other things, key to count.
---@field left integer  Stacks still in the counter.
---@field refused? string  Why some stayed. Missing when nothing was refused.

--- One counter.
--- Probe: require("biz.counter").new({ dir = "/probe-counter", booked = function() return false end, wrap = function() return { list = function() return {} end } end })
---@class biz.counter.Counter
---@field name string  The counter inventory.
---@field box table
---@field vault trunkline.items.Chest
---@field money fun(): biz.holdings.Money
---@field unit fun(): string
---@field names trunkline.items.Names
---@field booked function
---@field place string
---@field heading string[]
---@field warning? function  Missing unless given.
---@field problem function
---@field keptFile string
---@field screen? table  Missing without a terminal.
---@field moving boolean  A move is under way.
---@field note string  File of the move under way.
---@field codeFile string
---@field wrong table<string, table>
---@field wrongCount integer
---@field lately integer[]
---@field mine table<string, integer[]>
---@field kept? string  Warnings. Missing when there are none.
---@field code? string  The number. Missing until shown.
---@field codeTill? integer  Missing until shown.
---@field lease? table  Missing unless claimed.
---@field watching? boolean  Missing until `run`.
local Counter = {}

---@private
function Counter:_keep(text) end
---@private
function Counter:_carry(intent, work) end
---@private
function Counter:_putBack(stray) end
---@private
function Counter:_guessed(at) end
---@private
function Counter:_digits() end

--- The warnings have been seen: forget them.
function Counter:dismiss() end

--- What is in the vault.
---@return table<string, integer> counts  Key to count.
function Counter:counts() end

--- The value of the money in the vault.
---@param held? table<string, integer>  Belongs to people as items, never counted. Default none.
---@return integer total
function Counter:cash(held) end

--- The value of items as money.
---@param plan table<string, integer>  Key to count.
---@return integer total
function Counter:value(plan) end

--- The coins which make an amount, the largest first. Code `no_change` when the vault cannot.
---@param amount integer
---@param held? table<string, integer>  Not to be used. Default none.
---@return table<string, integer>? plan
---@return string? code
---@return string? message
function Counter:coins(amount, held) end

--- What lies in the counter.
---@return integer value  Its money.
---@return table<string, integer> items  The rest.
---@return trunkline.items.Stack[] stacks
---@return string signature  For `takeIn`'s `seen`.
function Counter:lying() end

--- Looks at the note of a move which was cut short and tells `problem`. `new` and every move do this.
function Counter:recover() end

--- Everything in the counter goes into the vault. Also the code `changed`.
--- Fails: empty, limit, refused, full, busy
---@param id string  Yours, new for each move.
---@param who string  Whose it is to be.
---@param options biz.counter.TakeInOptions
---@return biz.counter.Taken? taken
---@return string? code
---@return string? message
function Counter:takeIn(id, who, options) end

--- Hands out exactly `want` into the counter: your books first, then the things. An id which is booked does nothing
--- and gives `{}`.
--- Fails: invalid, denied, full, busy
---@param id string
---@param who string
---@param want table<string, integer>  Key to count.
---@param options biz.counter.HandOutOptions
---@return table<string, integer>? took
---@return string? code
---@return string? message
function Counter:handOut(id, who, want, options) end

--- Makes a new number and shows it on the screen: 4 digits, 6 after several wrong tries.
function Counter:show() end

--- A new number when this one is old, or should be longer or shorter.
function Counter:freshen() end

--- Whether the number is right. Wrong tries are counted and slowed.
--- Fails: denied
---@param who string
---@param code string
---@param address? string  Where the try came from. Default: not counted.
---@return true? ok
---@return string? why
---@return string? message
function Counter:check(who, code, address) end

--- The counter is this person's for `LEASE`. The number changes at once.
---@param who string
---@return string token  For `claimed`.
function Counter:claim(who) end

--- Whether that claim still holds.
---@param token string
---@param who string
---@return boolean claimed
function Counter:claimed(token, who) end

--- Ends the claim and shows a new number.
function Counter:release() end

--- Shows the number and keeps it fresh; Enter at the computer dismisses warnings.
---@param scheduler trunkline.net.Scheduler
function Counter:run(scheduler) end

return counter
