---@meta trunkline.net
--- On: computer, turtle
---
--- Connections, datagrams and servers over Trunkline.
--- The calls here wait until there is an answer. The `trunkline` global under them does not wait.

--- Open a connection, serve a port, send datagrams, ping.
--- A first program:
--- ```lua
--- local net = require("trunkline.net")
--- local conn = assert(net.connect("peer.mc", 7))
--- conn:send("is the farm ripe?\n")
--- print(conn:readLine(5))
--- conn:close()
--- ```
---@class trunkline.net
local net = {}

--- The `trunkline` global. An error if this computer has none.
---@return table api
function net.raw() end

--- Waits until `poll` says it is done. `poll` is called first and then after every event, at least every 0.5 seconds.
--- It returns `false` to go on, or `true` followed by the values `wait` returns.
--- Fails: timeout
--- ```lua
--- local net = require("trunkline.net")
--- local deadline = os.clock() + 1
--- print(net.wait(function()
---   if os.clock() >= deadline then return true, "the furnace is done" end
---   return false
--- end, 5))
--- ```
---@async
---@param poll fun(event?: table): boolean, any  `event` is the packed event which woke it; nil on the first call.
---@param timeout? number  Seconds. Without it there is no limit.
---@return any? result  The values after `true`, or nil.
---@return string? code
---@return string? message
function net.wait(poll, timeout) end

--- Whether `text` is a dotted IPv4 address such as `"10.0.0.2"`.
---@param text any
---@return boolean isAddress
function net.isAddress(text) end

--- The address of a name, asked from DNS. An address is returned as it is.
--- Fails: invalid, not_found, unreachable, timeout, refused
--- ```lua
--- local net = require("trunkline.net")
--- local address, code, message = net.resolve("peer.mc", { timeout = 5 })
--- print(address or ("no address: " .. message))
--- ```
---@async
---@param host string  A name or an address.
---@param options? trunkline.net.ResolveOptions  Default: none set.
---@return string? address
---@return string? code
---@return string? message
function net.resolve(host, options) end

--- The address of the first interface, by name, which is up and has one. The second value is then the interface's
--- name; on failure the second and third are the code and message.
--- Fails: no_address
--- ```lua
--- local net = require("trunkline.net")
--- local address, interface = net.localAddress()
--- print(address and ("sign: reach me at " .. address .. " on " .. interface) or "no network")
--- ```
---@return string? address
---@return string nameOrCode  Interface name such as `"eth0"`, or `"no_address"`.
---@return string? message
function net.localAddress() end

--- A connection object around a stream socket which the `trunkline` global already holds.
---@param sid integer  Socket number.
---@param address string  The other end's address.
---@param port integer  The other end's port.
---@return trunkline.net.Conn conn
function net.wrap(sid, address, port) end

--- Opens a stream to a name or address.
--- Fails: invalid, not_found, unreachable, timeout, refused, reset, closed, limit, no_address, no_route, link_down, restricted, firewall
--- ```lua
--- local net = require("trunkline.net")
--- local conn, code, message = net.connect("peer.mc", 7, 5)
--- if not conn then return print("vault offline: " .. message) end
--- conn:send("open\n")
--- print(conn:readLine(5))
--- conn:close()
--- ```
---@async
---@param host string  A name or an address.
---@param port integer  1 to 65535.
---@param timeout? number  Seconds, for the name and the connection each. Default 10.
---@return trunkline.net.Conn? conn
---@return string? code
---@return string? message
function net.connect(host, port, timeout) end

--- Opens a datagram socket. A datagram may be lost and nothing says so.
--- Fails: invalid, in_use, limit
--- ```lua
--- local net = require("trunkline.net")
--- local socket = assert(net.udp())
--- socket:send("10.0.0.2", 5000, "reactor=412")
--- print(socket:receive(5))
--- socket:close()
--- ```
---@param port? integer  1 to 65535. Without it a free port is picked.
---@return trunkline.net.Udp? socket
---@return string? code
---@return string? message
function net.udp(port) end

--- One echo to a host and back.
--- On failure a fourth value is the address which reported it, when one did.
--- Fails: invalid, not_found, unreachable, timeout, refused, no_address, no_route, link_down, ttl_expired, host_down, limit
--- ```lua
--- local net = require("trunkline.net")
--- local ok, code, message = net.ping("10.0.0.2")
--- redstone.setOutput("top", ok ~= nil) -- a lamp which shows that the other base is reachable
--- print(ok and (ok.rtt .. " ms") or message)
--- ```
---@async
---@param host string  A name or an address.
---@param ttl? integer  Routers the packet may pass, 1 to 255. Without it, the network's own value (32).
---@param timeout? number  Seconds. Default 5.
---@return trunkline.net.Ping? result
---@return string? code
---@return string? message
function net.ping(host, ttl, timeout) end

--- The routers on the way to a host, and the host itself. On failure a fourth value holds the hops found so far.
--- Fails: invalid, not_found, unreachable, timeout, refused, no_address, no_route, link_down, ttl_expired, limit
--- ```lua
--- local net = require("trunkline.net")
--- local hops = assert(net.trace("10.0.0.2"))
--- for index, hop in ipairs(hops) do
---   print(index, hop.address, hop.rttMs .. " ms")
--- end
--- ```
---@async
---@param host string  A name or an address.
---@param timeout? number  Seconds. Default 20.
---@return trunkline.net.Hop[]? hops
---@return string? code
---@return string? message
function net.trace(host, timeout) end

--- Runs several tasks which share the events of the computer, as `parallel` does, and takes new tasks while it runs.
---@param onError? fun(err: any)  Called with the error of a task which failed. Without it the error is printed.
---@return trunkline.net.Scheduler scheduler
function net.scheduler(onError) end

--- Accepts connections on a port and runs `handler(conn)` for each in its own task. The connection is closed
--- when the handler returns. Without `options.scheduler` this call does not return until the program is
--- terminated; with it, the call returns a server object at once.
--- When every slot is taken, a newcomer from an address which holds fewer connections than the busiest one
--- takes the place of that address's longest idle connection.
--- Fails: invalid, in_use, limit
--- ```lua serves
--- local net = require("trunkline.net")
--- net.serve(8080, function(conn)
---   local name = conn:readLine(10)
---   if name then conn:send("welcome to the maze, " .. name .. "\n") end
--- end)
--- ```
---@async
---@param port integer  1 to 65535.
---@param handler fun(conn: trunkline.net.Conn)
---@param options? trunkline.net.ServeOptions  Default: every field's own default.
---@return true|trunkline.net.Server|nil server
---@return string? code
---@return string? message
function net.serve(port, handler, options) end

--- What `net.resolve` passes on to DNS.
---@class trunkline.net.ResolveOptions
---@field timeout? number  Seconds for the question. Without it, the resolver's own.
---@field server? string  Ask this DNS server, not the interface's. Default: the interface's.
---@field noCache? boolean  Do not use a remembered answer. Default false.

--- Settings of `net.serve`.
---@class trunkline.net.ServeOptions
---@field maxClients? integer  Connections at once. Default 8.
---@field maxPerAddress? integer  Of those, from one address. Default: `maxClients` less two, and at least half.
---@field idleTimeout? number  Seconds a handler's call may wait for the other end. Default 60.
---@field onError? fun(err: any)  Told of a handler which failed. Default: nothing is told.
---@field backlog? integer  Connections waiting to be accepted, 1 to 64. Default 32.
---@field scheduler? trunkline.net.Scheduler  Join this scheduler. Without it `serve` runs its own and does not return.

--- The answer to a ping.
--- Example: { ok = true, rtt = 100, from = "10.0.2.10" }
---@class trunkline.net.Ping
---@field ok boolean  Always true.
---@field rtt integer  Milliseconds there and back, in steps of 50.
---@field from string  The address which answered.

--- One step of a trace.
--- Example: { address = "10.0.1.1", rttMs = 100 }
---@class trunkline.net.Hop
---@field address string  The router or host; `"*"` for one which did not answer.
---@field rttMs integer  Milliseconds to it and back; -1 for one which did not answer.

--- A server which runs on somebody else's scheduler.
--- Probe: require("trunkline.net").serve(8001, function() end, { scheduler = require("trunkline.net").scheduler() })
---@class trunkline.net.Server
---@field port integer
local Server = {}

--- Stops accepting and closes every connection it holds. Called with a dot: `server.close()`.
function Server.close() end

--- One stream connection. What is sent arrives whole and in order, without message borders.
--- Probe: require("trunkline.net").wrap(0, "10.0.0.2", 80)
---@class trunkline.net.Conn
---@field sid integer  Socket number of the `trunkline` global.
---@field remoteAddress string
---@field remotePort integer
---@field closed boolean
---@field idleTimeout? number  Seconds used when a call gets no timeout. Missing on a connection you opened.
---@field private buffer string
---@field private active? number
local Conn = {}

---@private
function Conn:_fill(max) end

---@private
function Conn:_await(condition, timeout) end

--- Up to `n` bytes: whatever has arrived, as soon as something has.
--- Fails: timeout, closed, reset
---@async
---@param n? integer  Most bytes to return. Default 8192.
---@param timeout? number  Seconds. Without it, `idleTimeout`; without that, no limit.
---@return string? data
---@return string? code
---@return string? message
function Conn:receive(n, timeout) end

--- One line without its CR LF.
--- Fails: timeout, closed, reset, too_large
---@async
---@param timeout? number  Seconds. Without it, `idleTimeout`; without that, no limit.
---@param max? integer  Longest line in bytes. Default 8192.
---@return string? line
---@return string? code
---@return string? message
function Conn:readLine(timeout, max) end

--- Exactly `n` bytes. The timeout covers the whole read.
--- Fails: timeout, closed, reset
---@async
---@param n integer  Bytes.
---@param timeout? number  Seconds. Without it, `idleTimeout`; without that, no limit.
---@return string? data
---@return string? code
---@return string? message
function Conn:readExactly(n, timeout) end

--- Sends all of `data`, waiting while the other end is full. The timeout starts again whenever bytes go.
--- A value which is not a string is a Lua error.
--- Fails: timeout, closed, reset
---@async
---@param data string
---@param timeout? number  Seconds without progress. Without it, `idleTimeout`; without that, 60.
---@return true? ok
---@return string? code
---@return string? message
function Conn:send(data, timeout) end

--- Ends your side: what was sent is delivered, then the other end sees the end of the stream. You can still read.
--- Fails: closed
---@return true? ok
---@return string? code
---@return string? message
function Conn:shutdown() end

--- Ends your side and lets the connection go.
---@return true ok
function Conn:close() end

--- Ends your side, throws away what still arrives until the other end ends too (at most 1 MiB), then closes.
---@async
---@param timeout? number  Seconds. Default 5.
---@return true ok
function Conn:finish(timeout) end

--- A datagram socket.
--- Probe: require("trunkline.net").udp()
---@class trunkline.net.Udp
---@field sid integer  Socket number of the `trunkline` global.
---@field port integer  Your own port.
---@field closed? boolean  Missing until `close`.
local Udp = {}

--- Sends one datagram. A loss further along is not reported.
--- Fails: invalid, closed, too_large, rate_limited, queue_full, no_address, no_route, link_down
---@param address string  An address, not a name.
---@param port integer  1 to 65535.
---@param data string  At most 8192 bytes (a server setting).
---@return true? ok
---@return string? code
---@return string? message
function Udp:send(address, port, data) end

--- The next datagram. On success the values are the sender's address, its port and the data;
--- on failure nil, a code and, after a timeout, a message.
--- Fails: timeout, closed
---@async
---@param timeout? number  Seconds. Without it there is no limit.
---@return string? address
---@return integer|string portOrCode
---@return string? data
function Udp:receive(timeout) end

--- Closes the socket.
---@return true ok
function Udp:close() end

--- Runs tasks side by side.
--- Probe: require("trunkline.net").scheduler()
---@class trunkline.net.Scheduler
local Scheduler = {}

--- Adds a task. It starts when `run` next gets to it.
--- ```lua
--- local scheduler = require("trunkline.net").scheduler()
--- scheduler:spawn(function(crop)
---   sleep(0.2)
---   print("water the " .. crop)
--- end, "wheat")
--- scheduler:run()
--- ```
---@param fn function
---@param ... any  Passed to `fn`.
function Scheduler:spawn(fn, ...) end

--- Makes `run` return.
function Scheduler:stop() end

--- Runs until every task has ended or `stop` was called. Ctrl+T ends it with the error `Terminated`.
---@async
function Scheduler:run() end

return net
