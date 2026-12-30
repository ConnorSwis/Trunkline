# Protocols for providers

The mod has no provider software. A provider is a program a player writes: it keeps the accounts, sets prices and
decides; the router enforces what the program installed. These are the wire rules its customers and neighbours rely
on. Everything stays on the simulated network; ports are virtual.

| Document | For |
|---|---|
| access.md | A line signing up with its provider (secure stream 7443) |
| peering.md | Two providers exchanging routes (stream 7179) |
| registry.md | Provider numbers and public address blocks (stream 43) |
| phone.md | A telephone company (datagram 5060) |
| basics.md | DNS, registry, HTTP, chat, login, mail and phone signalling |
| secure.md | Site certificates, TLS streams, signed statements, caller identity |
| migration.md | Operators of older ISP portals and exchanges |

Working programs: examples/provider/ (isp.lua, peer.lua) and examples/exchange/.<!-- extras-only -->

## Common framing (access and peering)

One JSON object per line, UTF-8, at most 8192 bytes before the line end. `v` is 1. A request carries `op` (string,
at most 32) and `id` (string, 1..64). A reply carries the same `id`, no `op`, and `ok` true, or `ok` false with `code`
and `message`. Optional fields may be added; a receiver ignores those it does not know. Another major `v` is refused
with `unsupported_version`. A line which cannot be read is answered with id "0". `require("trunkline.wire")` does
this. Large lists come in pages: the request has `after` (0 first), the reply `next` while there is more.

## listen and accept

    local listener = assert(trunkline.listen(9000))
    local sid
    repeat
      sid = trunkline.accept(listener)
      if not sid then os.pullEvent("trunkline_accept") end
    until sid
    trunkline.send(sid, "hello\n")
    trunkline.close(sid)

With the helpers: `require("trunkline.net").serve(9000, function(conn) conn:send(conn:readLine(10) .. "\n") end)`,
and `net.connect("10.0.0.2", 9000)` on the other side. A padlock: `secure.wrapServer(conn, secure.loadCert(name))`
and `secure.connect(name, port)`.

## Datagrams

    local sid, port = trunkline.datagramOpen(5000)
    trunkline.datagramSend(sid, "10.0.0.2", 5000, "ping")
    local address, from, data
    repeat
      address, from, data = trunkline.datagramReceive(sid)
      if not address then os.pullEvent("trunkline_datagram") end
    until address

## Giving service

Beside the router, on a computer its owner allowed `lines` (or unlocked). A house is the device id of its home
router:

    local router = peripheral.find("trunkline_router")
    local house = router.device("10.0.1.20")        -- by address, or by device id
    local done, code, message = router.setDevice(house.deviceId,
      { name = "sam", down = 65536, up = 32768, addSeconds = 3600 }, { requestId = "order-0123" })

Keep the order until an answer comes back and send it again unchanged: the same `requestId` and changes answer the
first result again (`repeated` = true); the same id for anything else is `conflict`.

## replaceRoutes

Beside a border router which has its provider number (`router.set({ provider = asn })`), on a computer allowed
`routes`. The whole set for one neighbour is replaced, or nothing:

    router.replaceRoutes("as64513", os.epoch("utc"), {
      { prefix = "20.0.0.32/27", nextHop = "10.9.0.2", port = "east", originAsn = 64513, path = { 64513 },
        preference = 100, ["until"] = os.epoch("utc") + 90000 } })
    router.replaceRoutes("as64513", os.epoch("utc"), {})   -- withdraw all of them

The revision must be higher than the last (a wall clock in milliseconds does).
