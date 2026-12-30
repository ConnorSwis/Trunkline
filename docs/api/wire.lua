---@meta trunkline.wire
--- On: computer, turtle, pocket
---
--- The framing of the provider protocols: one JSON object a line, at most 8 KiB, on a stream.
--- Every message has `v = 1`; a request has `op` and `id`; its reply repeats the id and says `ok`, or
--- `ok = false` with `code` and `message`. It holds no accounts and decides nothing. See docs/protocols.

--- Lines, ids, pages and the two ends of a stream.
--- ```lua
--- local net = require("trunkline.net")
--- local wire = require("trunkline.wire")
--- local peer = wire.new(assert(net.connect("peer.mc", 7)))
--- peer:send({ id = "1", op = "status" })
--- print(peer:receive().op)
--- peer:close()
--- ```
---@class trunkline.wire
---@field VERSION integer  1.
---@field MAX integer  Bytes of one line without its end, 8192.
---@field TIMEOUT number  Seconds to wait for a reply, 10.
local wire = {}

--- A new request id: 16 random hex characters. Also good as an order id.
---@return string id
function wire.newId() end

--- The line for a message, without the line end. Sets `v` when it is missing.
--- Fails: bad_request, too_large
--- ```lua
--- local wire = require("trunkline.wire")
--- print(wire.encode({ id = "1", op = "offer" }))
--- ```
---@param message table
---@return string? line
---@return string? code
---@return string? message
function wire.encode(message) end

--- The message of a line, checked: `v` 1, an id of 1 to 64 characters, `op` at most 32 characters.
--- Fails: bad_request, unsupported_version
--- ```lua
--- local wire = require("trunkline.wire")
--- print(select(2, wire.decode('{"v":2,"id":"1"}')))
--- ```
---@param line string
---@return table? message
---@return string? code
---@return string? message
function wire.decode(line) end

--- A peer on a connection of `trunkline.net` or `trunkline.secure`.
---@param conn table
---@param options? trunkline.wire.Options  Default: 10 seconds.
---@return trunkline.wire.Peer peer
function wire.new(conn, options) end

--- One page of a list for a reply: the entries after number `after` which fit about 6 KiB, at most `limit`.
--- ```lua
--- local wire = require("trunkline.wire")
--- local part, next = wire.page({ "a", "b", "c" }, 0, 2)
--- print(#part, next)
--- ```
---@param list table
---@param after? integer  0 to start. Default 0.
---@param limit? integer  Default 50.
---@return table entries
---@return integer? next  The number to ask with next; nil at the end.
function wire.page(list, after, limit) end

--- Every page of a request whose replies hold `field` and `next`, at most 100 pages.
--- ```lua norun: needs a server which answers in pages
--- local wire = require("trunkline.wire")
--- local net = require("trunkline.net")
--- local peer = wire.new(assert(net.connect("isp.mc", 7179)))
--- local routes = wire.collect(peer, "routes", {}, "routes")
--- ```
---@async
---@param peer trunkline.wire.Peer
---@param op string
---@param fields? table  Sent with each request. Default none.
---@param field string  Name of the list in a reply.
---@return table? all
---@return string? code
---@return string? message
function wire.collect(peer, op, fields, field) end

--- Settings of `wire.new`.
---@class trunkline.wire.Options
---@field timeout? number  Seconds. Default 10.

--- One end of a stream.
--- Probe: require("trunkline.wire").new({})
---@class trunkline.wire.Peer
---@field conn table
---@field timeout number
local Peer = {}

--- Sends a message as one line. Fails also with the codes of the connection.
--- Fails: bad_request, too_large, closed, reset, timeout
---@async
---@param message table
---@return true? ok
---@return string? code
---@return string? message
function Peer:send(message) end

--- The next message. A line which cannot be read gives nil and why; answer it with `refuse` and close.
--- Fails: bad_request, unsupported_version, closed, reset, timeout
---@async
---@param timeout? number  Seconds. Default the peer's.
---@return table? message
---@return string? code
---@return string? message
function Peer:receive(timeout) end

--- Sends a request and waits for its reply. A reply with `ok = false` gives nil, its code and message.
--- Fails: timeout, closed, reset, bad_request
---@async
---@param op string
---@param fields? table  Default none; `id` repeats an earlier one.
---@param timeout? number  Seconds. Default the peer's.
---@return table? reply
---@return string? code
---@return string? message
function Peer:request(op, fields, timeout) end

--- Answers a request.
---@async
---@param request table  The message received.
---@param fields? table  Default none.
---@return true? ok
---@return string? code
---@return string? message
function Peer:reply(request, fields) end

--- Refuses a request.
---@async
---@param request table
---@param code string
---@param message string
---@return true? ok
---@return string? code
---@return string? message
function Peer:fail(request, code, message) end

--- Answers a line which could not be read; id "0" stands for the unknown one.
---@async
---@param code string
---@param message string
---@return true? ok
---@return string? code
---@return string? message
function Peer:refuse(code, message) end

--- Closes the connection.
---@async
function Peer:close() end
