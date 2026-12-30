---@meta _
--- Kind: global trunkline
--- On: computer, turtle, pocket
---
--- The native network API of a computer. Nothing here waits: results of slow things arrive as events.
--- The global is there without `require`. The modules `trunkline.net`, `trunkline.dns` and the others are built on
--- it and wait for you. A call which fails returns `nil, code, message`; a value of the wrong type is a Lua error.
--- A computer with no interface has no network, and calls which need one fail.
---
--- Byte strings go in and out unchanged. `trunkline.crypto` has its own page; `trunkline.secure` is below.

--- Interfaces, routes, sockets, wireless networks, the computer's own telephone, ping and limits.
--- No probe: the global itself.
---@class trunkline
---@field crypto table  Keys, hashes and random bytes; see the page of `trunkline.crypto`.
---@field secure table  Certificates, secure sockets and signed statements; see `trunkline.NativeSecure` below.
local trunkline = {}

--- The version of this API. It is 1.
--- ```lua
--- print("network API " .. trunkline.apiVersion())
--- ```
---@return integer version
function trunkline.apiVersion() end

---@private
function trunkline.cryptoApi() end

---@private
function trunkline.secureApi() end

--- Every interface of this computer, by name (`eth0`, ...).
--- ```lua
--- for name, info in pairs(trunkline.interfaces()) do
---   print(name, info.kind, info.address or info.reason)
--- end
--- ```
---@return table<string, trunkline.Interface> interfaces
function trunkline.interfaces() end

--- Sets how an interface gets its address.
--- Fails: invalid, not_found, rate_limited, denied, limit
--- ```lua
--- assert(trunkline.configure("eth0", {
---   mode = "static", address = "10.0.0.1/24", dns = { "10.0.0.2" },
--- }))
--- print(trunkline.interfaces().eth0.address)
--- ```
---@param name string  Interface name.
---@param config trunkline.InterfaceConfigOptions  The whole setting; an unknown field is a Lua error.
---@return true? ok
---@return string? code
---@return string? message
function trunkline.configure(name, config) end

--- Asks the DHCP server again. The answer arrives as a `trunkline_link` event.
--- Fails: invalid, not_found, link_down
---@param name string  Interface name; it must be in dhcp mode.
---@return true? ok
---@return string? code
---@return string? message
function trunkline.renew(name) end

--- Gives the DHCP address back. The interface stays without one until `renew`.
--- Fails: invalid, not_found
---@param name string  Interface name; it must be in dhcp mode.
---@return true? ok
---@return string? code
---@return string? message
function trunkline.release(name) end

--- The routes in use: of each interface its own network and gateway, then routes you added.
--- ```lua
--- for _, route in ipairs(trunkline.routes()) do
---   print(route.prefix, route.gateway or "direct", route.source)
--- end
--- ```
---@return trunkline.Route[] routes
function trunkline.routes() end

--- Adds a route. It is lost at a reboot, and when its interface is configured again.
--- `exists`: a route for this prefix is there.
--- Fails: invalid, unreachable, limit, exists
---@param destination string  Network as `"a.b.c.d/len"`.
---@param gateway string  Address on a network this computer is connected to.
---@param metric? integer  0 to 1000; a lower one wins. Default 1.
---@return true? ok
---@return string? code
---@return string? message
function trunkline.addRoute(destination, gateway, metric) end

--- Removes a route added with `addRoute`.
--- Fails: invalid, not_found
---@param destination string  The same `"a.b.c.d/len"`.
---@return true? ok
---@return string? code
---@return string? message
function trunkline.removeRoute(destination) end

--- Opens a datagram socket. A datagram which arrives queues `trunkline_datagram`; read with `datagramReceive`.
--- Fails: invalid, in_use, limit
--- ```lua
--- local socket, port = trunkline.datagramOpen()
--- trunkline.datagramSend(socket, "10.0.0.2", 5000, "cow count: 14")
--- os.pullEvent("trunkline_datagram")
--- local from, fromPort, data = trunkline.datagramReceive(socket)
--- print(from, fromPort, data)
--- trunkline.close(socket)
--- ```
---@param port? integer  1 to 65535. Without it a free port is picked.
---@return integer? sid  Socket number.
---@return integer|string portOrCode  The port; on failure the code.
---@return string? message
function trunkline.datagramOpen(port) end

--- Sends one datagram. Only local failures are reported.
--- Fails: invalid, closed, too_large, rate_limited, queue_full, no_address, no_route, link_down
---@param sid integer  Datagram socket.
---@param address string  Address, not a name.
---@param port integer  1 to 65535.
---@param data string  At most `limits().maxDatagram` bytes.
---@return true? ok
---@return string? code
---@return string? message
function trunkline.datagramSend(sid, address, port, data) end

--- The next waiting datagram. When nothing waits, returns `nil, "empty"`.
--- Fails: closed, invalid, empty
---@param sid integer  Datagram socket.
---@return string? address
---@return integer|string portOrCode
---@return string? data
function trunkline.datagramReceive(sid) end

--- Starts a stream connection. `trunkline_connected` or `trunkline_closed` tells how it went; `net.connect` waits for you.
--- Fails: invalid, limit, no_address, no_route, link_down
--- ```lua
--- local sid = assert(trunkline.connect("10.0.0.2", 7))
--- os.pullEvent("trunkline_connected")
--- trunkline.send(sid, "hello\n")
--- os.pullEvent("trunkline_readable")
--- print(trunkline.receive(sid))
--- trunkline.close(sid)
--- ```
---@param address string  Address, not a name.
---@param port integer  1 to 65535.
---@return integer? sid
---@return string? code
---@return string? message
function trunkline.connect(address, port) end

--- Listens on a port. A waiting connection queues `trunkline_accept`.
--- Fails: invalid, in_use, limit
---@param port integer  1 to 65535.
---@param backlog? integer  Connections which may wait, 1 to 64. Default 32.
---@return integer? sid
---@return string? code
---@return string? message
function trunkline.listen(port, backlog) end

--- Takes one waiting connection. When none waits, returns `nil, "empty"`.
--- Fails: closed, invalid, limit, empty
---@param sid integer  Listening socket.
---@return integer? stream  The new socket number.
---@return string addressOrCode  The other end's address; on failure the code.
---@return integer|string? port  The other end's port; on failure the message.
function trunkline.accept(sid) end

--- Takes as many bytes as there is room for. 0 means full: wait for `trunkline_writable`.
--- Fails: closed, reset, invalid
---@param sid integer  Stream socket.
---@param data string  Bytes to send.
---@return integer? taken  Bytes accepted.
---@return string? code
---@return string? message
function trunkline.send(sid, data) end

--- Bytes which have arrived. When none wait, returns `nil, "empty"`.
--- Fails: closed, reset, invalid, empty
---@param sid integer  Stream socket.
---@param max? integer  Most bytes to return, at least 1. Default: all that is buffered.
---@return string? data
---@return string? code
---@return string? message
function trunkline.receive(sid, max) end

--- Ends your side of a stream; you can still read.
--- Fails: closed, invalid
---@param sid integer  Stream socket.
---@return true? ok
---@return string? code
---@return string? message
function trunkline.shutdown(sid) end

--- Closes any socket and forgets its number.
--- Fails: closed
---@param sid integer  Socket number.
---@return true? ok
---@return string? code
---@return string? message
function trunkline.close(sid) end

--- One socket.
--- Fails: closed
---@param sid integer  Socket number.
---@return trunkline.SocketInfo? info
---@return string? code
---@return string? message
function trunkline.socket(sid) end

--- Every socket of this computer. Each entry also has `id`.
--- ```lua
--- trunkline.listen(8080)
--- for _, socket in ipairs(trunkline.sockets()) do
---   print(socket.id, socket.type, socket.state, socket.localPort)
--- end
--- ```
---@return trunkline.SocketInfo[] sockets
function trunkline.sockets() end

--- Wireless networks in range of a wireless interface, nearest first.
--- Fails: invalid, not_found
---@param name string  A wireless interface.
---@return trunkline.WirelessNetwork[]? networks
---@return string? code
---@return string? message
function trunkline.networks(name) end

--- Uses one wireless network from now on.
--- Fails: invalid, not_found, denied, rate_limited, carrier_denied
--- ```lua norun: needs a wireless interface and an access point in range
--- local ok, code, message = trunkline.join("wlan0", "base-wifi", "s3cretkey")
--- print(ok and "joined" or message)
--- ```
---@param name string  A wireless interface.
---@param ssid string  Network name, 1 to 32 bytes.
---@param key? string  At most 64 bytes. Omitted for an open network.
---@return true? ok
---@return string? code
---@return string? message
function trunkline.join(name, ssid, key) end

--- Back to the nearest open network.
--- Fails: invalid, not_found, rate_limited
---@param name string  A wireless interface.
---@return true? ok
---@return string? code
---@return string? message
function trunkline.leave(name) end

--- Gives this computer a telephone number, or takes it away.
--- Fails: invalid
--- ```lua norun: needs a headset and an exchange to be of use
--- assert(trunkline.phoneConfigure({ number = "1001" }))
--- print(trunkline.phoneState().state)
--- assert(trunkline.phoneConfigure())
--- ```
---@param config? trunkline.PhoneConfigOptions  Omitted, the telephone is removed.
---@return true? ok
---@return string? code
---@return string? message
function trunkline.phoneConfigure(config) end

--- The state of this computer's telephone.
--- ```lua
--- local state = trunkline.phoneState()
--- redstone.setOutput("back", state.state == "ringing_in")
--- print(state.state, state.voice)
--- ```
---@return trunkline.PhoneState state
function trunkline.phoneState() end

--- Calls a number. A person must answer; no program can.
--- Fails: invalid, denied, busy, not_found
---@param target string  A number, `number@domain` or `ip:address`.
---@return string? callId
---@return string? code
---@return string? message
function trunkline.phoneDial(target) end

--- Every call of the phone, read only.
---@return trunkline.PhoneCall[] calls
function trunkline.phoneCalls() end

--- Holds a call. Only the person at the phone can resume it.
--- Fails: not_found
---@param call string  Call id.
---@return true? ok
---@return string? code
---@return string? message
function trunkline.phoneHold(call) end

--- Hangs up.
--- Fails: not_found
---@param call? string  Call id. Without it, the call in front.
---@return true? ok
---@return string? code
---@return string? message
function trunkline.phoneHangup(call) end

--- Mutes or unmutes this side's microphone.
--- Fails: invalid
---@param muted boolean  True to mute.
---@return true? ok
---@return string? code
---@return string? message
function trunkline.phoneMute(muted) end

--- Sends one echo. The answer is the event `trunkline_ping`; `net.ping` waits for you.
--- Fails: invalid, limit, no_address, no_route, link_down
--- ```lua
--- local id = assert(trunkline.ping("10.0.0.2"))
--- local _, answered, ok, result = os.pullEvent("trunkline_ping")
--- print(answered == id and ok and (result .. " ms") or result)
--- ```
---@param address string  Address, not a name.
---@param ttl? integer  Routers the packet may pass, 1 to 255. Default 32.
---@return integer? id
---@return string? code
---@return string? message
function trunkline.ping(address, ttl) end

--- Finds the routers on the way. The answer is the event `trunkline_trace`.
--- Fails: invalid, limit, no_address, no_route, link_down
---@param address string  Address, not a name.
---@return integer? id
---@return string? code
---@return string? message
function trunkline.trace(address) end

--- What an operator of the world prepared for this computer, or nil.
--- ```lua
--- local prepared = trunkline.provision()
--- print(prepared and ("role: " .. prepared.role) or "nothing prepared")
--- ```
---@return trunkline.Provision? provision
function trunkline.provision() end

--- The limits of this server which matter to programs.
--- ```lua
--- print("largest datagram: " .. trunkline.limits().maxDatagram)
--- ```
---@return trunkline.Limits limits
function trunkline.limits() end

--- Certificates, secure sockets and signed statements, in bytes and JSON text. The module `trunkline.secure`
--- does the same with tables and finds the owner keys for you.
--- Probe: trunkline.secure
---@class trunkline.NativeSecure
local NativeSecure = {}

--- Signs a certificate for a site key with a domain's owner key.
--- Fails: invalid
---@param ownerSeed string  32 bytes.
---@param sitePublic string  32 bytes.
---@param name string  Host name the certificate is for.
---@param days number  Above 0, at most 30.
---@return string? der
---@return string? code
---@return string? message
function NativeSecure.issue(ownerSeed, sitePublic, name, days) end

--- Checks a certificate against an owner key and a name. Returns the site's public key.
--- Fails: invalid, untrusted, expired
---@param der string  Certificate bytes.
---@param ownerPublic string  32 bytes.
---@param name string  Host name expected.
---@return string? sitePublic
---@return string? code
---@return string? message
function NativeSecure.verify(der, ownerPublic, name) end

--- Turns a connected socket into the connecting end of TLS. Wait until `trunkline.socket(sid).secure` is `"open"`.
--- Fails: invalid, closed, limit, exists
---@param sid integer  Stream socket.
---@param name string  Host name the certificate must be for.
---@param ownerPublic string  32 bytes.
---@return true? ok
---@return string? code
---@return string? message
function NativeSecure.client(sid, name, ownerPublic) end

--- The accepting end of TLS. With a list of certificates, the one for the name the client asks for is used.
--- Fails: invalid, closed, limit
---@param sid integer  Accepted stream socket.
---@param certificate string|table  Certificate bytes, or a list of `{certificate=, key=}`.
---@param siteSeed? string  The site key, 32 bytes. Omitted with a list.
---@return true? ok
---@return string? code
---@return string? message
function NativeSecure.server(sid, certificate, siteSeed) end

--- What a certificate says, without trusting it.
--- Fails: invalid
---@param der string  Certificate bytes.
---@return trunkline.CertificateInfo? info
---@return string? code
---@return string? message
function NativeSecure.info(der) end

--- Signs a statement with a site key. `payload` is the JSON text of an object.
--- Fails: invalid, too_large
---@param siteSeed string  32 bytes.
---@param der string  The site's certificate.
---@param purpose string  What the statement is for; the verifier must give the same.
---@param payload string  JSON object.
---@param seconds number  How long it holds; a value out of range means no expiry.
---@return string? token
---@return string? code
---@return string? message
function NativeSecure.sign(siteSeed, der, purpose, payload, seconds) end

--- Who a token says it is from. Not checked.
--- Fails: invalid
---@param token string  Signed statement.
---@return string? issuer
---@return string? code
---@return string? message
function NativeSecure.tokenIssuer(token) end

--- Checks a token with an owner key.
--- Fails: invalid, untrusted, expired
---@param token string  Signed statement.
---@param purpose string  The purpose it was signed for.
---@param ownerPublic string  32 bytes.
---@return string? payload  JSON text.
---@return string issuerOrCode
---@return string? message
function NativeSecure.verifySigned(token, purpose, ownerPublic) end

--- How an interface is set. `dhcp` takes no other field.
---@class trunkline.InterfaceConfigOptions
---@field mode "dhcp"|"static"
---@field address? string  `"a.b.c.d/len"`, len 8 to 30. Missing in dhcp mode; static mode needs it.
---@field gateway? string  An address in the same network. Missing: only the own network.
---@field dns? string[]  Up to 4 name servers. Default none.

--- A telephone's settings.
---@class trunkline.PhoneConfigOptions
---@field number string  2 to 15 digits.
---@field domain? string  Missing without an exchange domain.
---@field exchange? string  Address or name of the exchange. Missing for direct calls.
---@field account? string  Account at the exchange. Missing without one.
---@field password? string  Its password. Missing without one.

--- One interface.
--- Example: { drops = 0, dns = { "10.255.0.53" }, up = true, prefix = 24, rxBytes = 80, leaseExpires = 3600, deviceId = "02:f5:51:30:7f:32", rxPackets = 2, txPackets = 2, name = "eth0", address = "10.0.1.10", gateway = "10.0.1.1", mode = "dhcp", txBytes = 80, kind = "wired" }
---@class trunkline.Interface
---@field name string
---@field kind "wired"|"wireless"
---@field up boolean
---@field deviceId string  The id of its network card, as a MAC address is written.
---@field mode "dhcp"|"static"
---@field address? string  Missing until it has one.
---@field prefix? integer  Bits of the network part. Missing without an address.
---@field gateway? string  Missing when there is none.
---@field portal? string  Address of the provider's page, from DHCP. Missing when the network names none.
---@field restricted? boolean  True while the router lets this computer reach only the free addresses. Missing otherwise.
---@field service? "blocked"|"waiting"|"ended"|"used_up"|"active"|"closed"|"open"  What the network's router gives this computer, behind a home router else the provider's line. Missing when nothing is kept of it.
---@field downLimit? integer  Speed limit towards this computer, bytes a second. Missing without one.
---@field upLimit? integer  Speed limit from it, bytes a second. Missing without one.
---@field dns string[]  Name servers.
---@field leaseExpires? number  Seconds left of the DHCP lease. Missing without one.
---@field rxPackets integer
---@field txPackets integer
---@field rxBytes integer
---@field txBytes integer
---@field drops integer  Packets dropped.
---@field reason? string  Why it is down or has no address, such as `no_link`. Missing when all is well.
---@field suggest? trunkline.InterfaceSuggest  What the network suggests to programs. Missing when nothing.

--- Pages a network suggests.
--- No example: it needs a router whose owner set them.
---@class trunkline.InterfaceSuggest
---@field home string  Start page, or "".
---@field search string  Search engine, or "".
---@field directory string  Directory page, or "".

--- One route.
--- Example: { metric = 100, source = "dhcp", prefix = "0.0.0.0/0", gateway = "10.0.1.1", interface = "eth0" }
---@class trunkline.Route
---@field prefix string  `"a.b.c.d/len"`.
---@field gateway? string  Missing for a network you are on.
---@field interface string
---@field metric integer
---@field source "connected"|"dhcp"|"static"

--- One socket.
--- Example: { type = "stream", state = "established", writable = true, remotePort = 8100, readable = false, remoteAddress = "10.0.1.10", localAddress = "10.0.1.10", localPort = 49152 }
---@class trunkline.SocketInfo
---@field id? integer  Socket number. Missing in the answer of `socket`, which you asked by number.
---@field type "datagram"|"listener"|"stream"
---@field state string  `open`, `listening`, `connecting`, `established`, `closing` or `closed`.
---@field localAddress string
---@field localPort integer
---@field remoteAddress? string  Missing unless a stream.
---@field remotePort? integer  Missing unless a stream.
---@field readable boolean
---@field writable boolean
---@field secure? "handshaking"|"open"|"closed"  Missing on a plain socket and after a failed handshake.
---@field serverName? string  The name the client asked for, on a secure server socket. Missing otherwise.

--- A network which can be joined.
--- No example: no run here has a wireless interface.
---@class trunkline.WirelessNetwork
---@field ssid string  Network name.
---@field kind "ap"|"tower"
---@field locked boolean  A key is needed, or the device is not admitted.
---@field distance number  Blocks to the nearest base.
---@field joined boolean
---@field signal integer  1 to 4.
---@field carrier? string  Missing when the base names none.

--- The telephone's state.
--- Example: { state = "idle", muted = false, registered = false, awaitingConsent = false, voice = "no_voice_mod" }
---@class trunkline.PhoneState
---@field state "idle"|"dialing"|"ringing_out"|"ringing_in"|"active"|"ended"|"busy"
---@field call? string  Call id. Missing when there is no call.
---@field peer? string  The other side. Missing when there is no call.
---@field verified? boolean  Whether the caller's number was checked. Missing when there is no call.
---@field peerAddress? string  Missing when unknown.
---@field direction? string  Missing when there is no call.
---@field registered boolean  Registered at an exchange.
---@field muted boolean
---@field awaitingConsent boolean  Waiting for a person to allow the microphone.
---@field voice "ready"|"no_voice_mod"|"disconnected"
---@field reason? string  Missing unless a call ended or failed for a reason.

--- One call of `phoneCalls`.
--- No example: it needs a call between two phones.
---@class trunkline.PhoneCall
---@field call string  Call id.
---@field state string
---@field peer string
---@field verified boolean
---@field held boolean
---@field heldByPeer boolean
---@field waiting boolean  A second call waiting.
---@field conference boolean

--- What an operator prepared for a computer.
--- No example: it needs an operator command in a world.
---@class trunkline.Provision
---@field role string
---@field config table

--- What a certificate says.
--- Example: { expires = 1800934932000, notBefore = 1798342932000, name = "arcade.craft" }
---@class trunkline.CertificateInfo
---@field name string
---@field notBefore number  Milliseconds since 1970.
---@field expires number  Milliseconds since 1970.

--- The server's limits.
--- Example: { maxDatagram = 8192, defaultBacklog = 32, packetBurst = 80, retries = 6, datagramQueue = 64, datagramQueueBytes = 131072, maxProbes = 16, maxSockets = 64, maxRandomBytes = 4096, maxHostRoutes = 16, maxPasswordIterations = 200000, pingTimeout = 5, broadcastPerSecond = 5, maxBacklog = 64, packetsPerTick = 40, window = 32768, mss = 4096, connectTimeout = 10, ttl = 32 }
---@class trunkline.Limits
---@field maxDatagram integer  Bytes.
---@field maxSockets integer
---@field datagramQueue integer  Datagrams waiting per socket.
---@field datagramQueueBytes integer
---@field defaultBacklog integer
---@field maxBacklog integer
---@field mss integer  Bytes of a stream segment.
---@field window integer  Bytes a stream buffers.
---@field connectTimeout number  Seconds.
---@field retries integer
---@field ttl integer
---@field pingTimeout number  Seconds.
---@field maxProbes integer  Pings and traces at once.
---@field maxHostRoutes integer
---@field packetsPerTick integer
---@field packetBurst integer
---@field broadcastPerSecond integer
---@field maxRandomBytes integer
---@field maxPasswordIterations integer

return trunkline
