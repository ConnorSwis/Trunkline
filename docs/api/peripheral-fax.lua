---@meta _
--- Kind: peripheral trunkline_fax
--- On: computer, turtle
---
--- A fax machine. It gives each computer the rights its owner ticked on the machine's screen: send, receive, read,
--- admin. The owner's password (`unlock`) counts as admin only, so it never opens faxes. A reset needs admin or the
--- password. Failures are `nil, code, message`; `denied` means a right is missing. Events: `trunkline_fax_received`,
--- `trunkline_fax_sent`, `trunkline_fax_supply`, `trunkline_fax_printed`, each only to computers with the right.

--- A fax machine as a peripheral. Also has the methods of every block: `access` answers this computer's rights and,
--- with the password, those of others; `removeAccess` takes every right of a computer away.
--- ```lua norun: needs a fax machine standing in a world
--- local fax = peripheral.find("trunkline_fax")
--- local id = assert(fax.send({ to = "300", title = "Harvest", text = "64 wheat ready" }))
--- sleep(5)
--- print(fax.sendStatus(id).state)
--- ```
---@class trunkline_fax : trunkline.Device
local Fax = {}

--- `info` of this block.
--- Fails: not_found, unreachable
---@async
---@return trunkline.FaxInfo? info
---@return string? code
---@return string? message
function Fax.info() end

--- Sends a fax. Needs send. With a `ref` used before, nothing is sent again and the first id is returned.
--- Fails: denied, invalid, empty, too_long, too_large, no_address, in_use, limit, full, review, rate_limited, storage_full, not_found, unreachable
---@async
---@param message trunkline.FaxMessage
---@return string? id
---@return string? code
---@return string? message
function Fax.send(message) end

--- How a sent fax stands. Needs send.
--- Fails: denied, not_found, unreachable
---@async
---@param idOrRef string  The id from `send`, or your `ref`.
---@return trunkline.FaxSent? sent
---@return string? code
---@return string? message
function Fax.sendStatus(idOrRef) end

--- The sent list, newest first, at most 20. Needs send.
--- Fails: denied, not_found, unreachable
---@async
---@return trunkline.FaxSent[]? sent
---@return string? code
---@return string? message
function Fax.sent() end

--- Received faxes, oldest first, at most 20. Needs receive.
--- Fails: denied, not_found, unreachable
---@async
---@param options? trunkline.FaxInboxOptions  Default: from the start.
---@return trunkline.FaxReceived[]? faxes
---@return string? code
---@return string? message
function Fax.inbox(options) end

--- The text of one page. Needs read.
--- Fails: denied, not_found, unreachable
---@async
---@param seq integer  Number in the inbox.
---@param page? integer  From 1. Default 1.
---@return string? text
---@return string? code
---@return string? message
function Fax.read(seq, page) end

--- Marks a fax as dealt with. Needs receive.
--- Fails: denied, not_found, unreachable
---@async
---@param seq integer
---@return true? ok
---@return string? code
---@return string? message
function Fax.ack(seq) end

--- Prints a received fax on the machine, one page at a time. Needs receive.
--- Fails: denied, not_found, unreachable
---@async
---@param seq integer
---@return true? ok
---@return string? code
---@return string? message
function Fax.print(seq) end

--- Removes a received fax. Needs admin.
--- Fails: denied, not_found, unreachable
---@async
---@param seq integer
---@return true? ok
---@return string? code
---@return string? message
function Fax.delete(seq) end

--- Blocks a number. Needs admin.
--- Fails: denied, invalid, limit, not_found, unreachable
---@async
---@param number string
---@return true? ok
---@return string? code
---@return string? message
function Fax.block(number) end

--- Unblocks a number. Needs admin.
--- Fails: denied, invalid, not_found, unreachable
---@async
---@param number string
---@return true? ok
---@return string? code
---@return string? message
function Fax.unblock(number) end

--- The machine's contacts. Needs admin.
--- Fails: denied, not_found, unreachable
---@async
---@return trunkline.FaxContact[]? contacts
---@return string? code
---@return string? message
function Fax.contacts() end

--- Adds or replaces a contact. Needs admin.
--- Fails: denied, invalid, limit, not_found, unreachable
---@async
---@param name string  1 to 32 characters.
---@param number string
---@return true? ok
---@return string? code
---@return string? message
function Fax.saveContact(name, number) end

--- Removes a contact. Needs admin.
--- Fails: denied, invalid, not_found, unreachable
---@async
---@param name string
---@return true? ok
---@return string? code
---@return string? message
function Fax.deleteContact(name) end

--- A fax to send: `pages` or `text`, not both.
--- Example: { to = "300", title = "Harvest", text = "64 wheat ready", ref = "harvest-12" }
---@class trunkline.FaxMessage
---@field to string  Number, `number@domain` or `ip:address`.
---@field title? string  Default "".
---@field pages? string[]  At most 16 pages of 8 KiB; the last may not be blank. Without it, `text`.
---@field text? string  Split into pages by the machine. Without it, `pages`.
---@field ref? string  Your own id, 1 to 64 plain characters. Default: none.

--- Options of `inbox`.
--- Example: { unacked = true, limit = 5 }
---@class trunkline.FaxInboxOptions
---@field after? integer  Only faxes with a higher `seq`. Default 0.
---@field unacked? boolean  Only those not acked. Default false.
---@field limit? integer  1 to 20. Default 20.

--- What a fax machine adds to `set`. Needs admin.
--- Example: { autoPrint = false }
---@class trunkline.FaxSettingsChanges : trunkline.DeviceSettings
---@field registration? trunkline.NumberOptions|false  Its number; false removes it.  Default: unchanged.
---@field autoPrint? boolean  Print each fax as it arrives. Default: unchanged.
---@field knownOnly? boolean  Take faxes only from contacts. Default: unchanged.

--- What a fax machine adds to `info`. A computer with no right here needs the password, if there is one.
--- Example: { type = "trunkline_fax", deviceId = "02:8b:f1:71:37:80", unlocked = true, linked = true, number = "300", registered = false, printer = "ready", paper = 3, ink = 3, outputFree = 5, stored = 1, unacked = 0, capacity = 16, autoPrint = false, knownOnly = false, grants = { receive = true, read = true, admin = true, send = true }, counters = { rxPackets = 0, txPackets = 0, rxBytes = 0, txBytes = 0, drops = 0 } }
---@class trunkline.FaxInfo : trunkline.DeviceInfo
---@field autoPrint? boolean  Missing without the admin right.
---@field knownOnly? boolean  Missing without the admin right.
---@field number? string  Missing without a number.
---@field registered boolean  Whether the exchange knows the number.
---@field printer "ready"|"printing"|"no_paper"|"no_ink"|"output_full"
---@field paper? integer  Sheets in the machine. Missing without the receive right.
---@field ink? integer  Ink items. Missing without the receive right.
---@field outputFree? integer  Free output slots. Missing without the receive right.
---@field stored? integer  Faxes kept. Missing without the receive right.
---@field unacked? integer  Missing without the receive right.
---@field capacity? integer  Most faxes kept. Missing without the receive right.
---@field grants trunkline.FaxGrants
---@field document? trunkline.FaxSlotDocument  What lies in the slot. Missing when it is empty.
---@field signup? string  `pending`, or why the exchange refused. Missing otherwise, and without the admin right.

--- This computer's rights.
--- Example: { send = true, receive = true, read = true, admin = true }
---@class trunkline.FaxGrants
---@field send boolean
---@field receive boolean
---@field read boolean
---@field admin boolean

--- A sent fax. An old one known only by its `ref` has just id, ref and state.
--- Example: { id = "182d900d-7e2d-4913-8f52-5564919b1913", ref = "shape-1", to = "ip:10.0.6.10", state = "delivered", pages = 1, at = 1798347177240, hash = "3bd5c353d0503366159eb2df26c5bf21dd175b08fddcc2aca8d37ec901fe1808" }
---@class trunkline.FaxSent
---@field id string
---@field ref? string  Missing when you gave none.
---@field to? string  Missing on an old entry.
---@field state string  `sending`, `delivered` (no signed receipt), `receipt`, `interrupted`, or an error code.
---@field pages? integer  Missing on an old entry.
---@field at? integer  Milliseconds since 1970. Missing on an old entry.
---@field hash? string  Hash of the document. Missing on an old entry.
---@field receiptToken? string  Signed receipt. Missing without one.

--- A received fax.
--- Example: { seq = 1, id = "182d900d-7e2d-4913-8f52-5564919b1913", from = "301", verified = false, at = 1798347177350, title = "Harvest", pages = 1, hash = "3bd5c353d0503366159eb2df26c5bf21dd175b08fddcc2aca8d37ec901fe1808", printed = 0, acked = false }
---@class trunkline.FaxReceived
---@field seq integer  Number in the inbox.
---@field id string
---@field from string
---@field verified boolean  Whether the sender was proved.
---@field at integer  Milliseconds since 1970.
---@field title string
---@field pages integer
---@field hash string
---@field printed integer  Pages printed so far.
---@field acked boolean

--- A contact of the machine.
--- Example: { name = "Mill", number = "301" }
---@class trunkline.FaxContact
---@field name string
---@field number string

--- Sends the document lying in the machine's slot, as the screen's Send does. Needs the send right.
--- Fails: denied, invalid, not_found, rate_limited
--- ```lua norun: needs the block standing in a world
--- local fax = peripheral.find("trunkline_fax")
--- local id = assert(fax.sendDocument("300"))
--- ```
---@async
---@param number string  Number, `number@domain` or `ip:address`.
---@return string? id
---@return string? code
---@return string? message
function Fax.sendDocument(number) end

--- Gets the machine a number from an exchange. `info` shows what came of it. Needs admin.
--- Fails: denied, exists, in_use, invalid, rate_limited, unreachable
--- ```lua norun: needs the block standing in a world
--- local fax = peripheral.find("trunkline_fax")
--- assert(fax.unlock("password"))
--- assert(fax.signUp("tel.mc"))
--- sleep(5)
--- print(fax.info().number)
--- ```
---@async
---@param exchange string
---@return true? ok
---@return string? code
---@return string? message
function Fax.signUp(exchange) end

--- The numbers whose faxes are refused. Needs admin.
--- Fails: denied
--- ```lua norun: needs the block standing in a world
--- local fax = peripheral.find("trunkline_fax")
--- assert(fax.unlock("password"))
--- print(table.concat(assert(fax.blocked()), " "))
--- ```
---@async
---@return string[]? numbers
---@return string? code
---@return string? message
function Fax.blocked() end

--- The document in the slot.
--- Example: { title = "Harvest", pages = 1 }
---@class trunkline.FaxSlotDocument
---@field title? string  Missing when it cannot be sent.
---@field pages? integer  Missing when it cannot be sent.
---@field problem? string  Why it cannot be sent, as a code. Missing otherwise.
