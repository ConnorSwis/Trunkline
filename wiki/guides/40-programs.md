---
title: Network programs
purpose: Write programs which talk over the network, keep them running, share them,<!-- extras --> and edit them comfortably<!-- /extras -->.
keywords: lua, program, client, server, port, connect, serve, service, restart, events, store, log, pkg, mcp, coding assistant, <!-- extras -->vs code, intellisense<!-- /extras -->
group: Programs
---

A **server** program waits on a **port**, a number which says which program on a computer is meant; a **client**
connects to it. Only one program on a computer can listen on a port. Ordinary work uses `trunkline.net`, whose calls
wait until they have an answer and then return it, or `nil, code, message`.

![A web server computer with a server rack beside it](scene:server-with-rack)

## Two computers talk

On the server, `greeter.lua`:

<!-- file: greeter /greeter.lua -->
```lua
local net = require("trunkline.net")

assert(net.serve(7000, function(conn)
  local name = conn:readLine(10)
  if name then conn:send("Hello " .. name .. "!\n") end
  conn:close()
end)):run()
```

`net.serve` runs the function once for each caller, and `:run()` waits for callers for ever. On the client, `ask.lua`:

<!-- file: greeterclient /ask.lua -->
```lua
local net = require("trunkline.net")

local server, name = ...
if not server then return print("Usage: ask <address> <name>") end

local conn, code, message = net.connect(server, 7000)
if not conn then return printError(message) end

conn:send((name or "you") .. "\n")
print(conn:readLine(10))
conn:close()
```

1. Run `greeter` on the server.
2. On the client run `ask 192.168.1.10 alex` with the server's address (`ip`) or its [name](guide:domains). It prints
   `Hello alex!`.

`connection refused` means `greeter` is not running; `timed out` means a wrong address or a cable.

Give `readLine` a length, `conn:readLine(10, 200)`, so that nobody can fill your memory with one line.
`net.udp(port)` sends single messages which may be lost. The [API pages](api:) list the rest.

## Waiting and doing several things

A program must pause while it waits (CC calls this yielding), or it is stopped with "Too long without yielding".
`os.pullEvent`, `sleep`, `read` and the `trunkline.net` calls do this for you. To run a server beside another job, use
one scheduler:

```lua
local net = require("trunkline.net")
local scheduler = net.scheduler()
assert(net.serve(7000, function(conn)
  conn:send("hello\n")
  conn:close()
end, { scheduler = scheduler }))
scheduler:spawn(function()
  while true do sleep(60); print("still here") end
end)
scheduler:run()
```

Network changes arrive as events such as `trunkline_link` and `trunkline_locker`. Several may be joined into one, so
when you wake, look at the real state.

## Keep it running

A **service** is started again when it stops and after the computer restarts. A restart begins the program from the
top, so save what matters: `store.writeTable` from `trunkline.store` replaces a file as a whole, which means a crash
leaves the old data or the new. This counter does that, as `stock.lua`:

<!-- file: stock /stock.lua -->
```lua
local net = require("trunkline.net")
local store = require("trunkline.store")

local port = tonumber((...)) or 7000
local log = require("trunkline.log").open("/srv/stock.log")
local state = store.readTable("/srv/stock.cfg", { count = 0 })

assert(net.serve(port, function(conn)
  local line = conn:readLine(10)
  if not line then return conn:close() end
  local add = tonumber(line:match("^add (%-?%d+)$"))
  if add then
    state.count = state.count + add
    assert(store.writeTable("/srv/stock.cfg", state))
    log:info("add %d from %s", add, conn.remoteAddress)
  end
  conn:send(state.count .. "\n")
  conn:close()
end)):run()
```

and a client for it, `ask.lua` on the other computer:

<!-- file: stockclient /ask.lua -->
```lua
local net = require("trunkline.net")

local server, word = ...
local conn, code, message = net.connect(server, 7000)
if not conn then return printError(message) end
conn:send((word or "get") .. "\n")
print("Stock: " .. tostring(conn:readLine(10)))
conn:close()
```

1. On the server: `service enable stock /stock.lua`, then `service status`, which shows `stock: running`.
2. On the client run `ask <server address> "add 5"`, then `ask <server address>`. Both print `Stock: 5`.
3. Restart the server (hold Ctrl+R) and ask again: still 5.

`service logs stock` says why it stopped, `service restart stock` picks up your edits, `service disable stock` removes
it. A stopped program is retried after 1, 2, 4 and so on up to 60 seconds. `webd`, `dnsd`, `certd` and `eventd` need
only their names. If you ran the program by hand first, stop it (Ctrl+T), or the service finds the port taken.

A computer only runs while its chunk is loaded: see [server racks](guide:networks#far-places).

## Share it

`pkg publish <folder or file>` shares a program from your own website, which needs [https](guide:https). Others look
at it with `pkg list shop.craft` and install with `pkg install shop.craft/till`, after which they run it by name. A
package is at most 32 files and 256 KiB. The signature says who published it, not that it is safe
.

<!-- mcp -->
## Coding assistants

A coding assistant can look up Trunkline's real functions instead of guessing. This read-only server needs no sign-in:

```
MCP_URL
```

Claude Code:

```sh
claude mcp add --transport http trunkline MCP_URL
```

Cursor, in `.cursor/mcp.json`:

```json
{ "mcpServers": { "trunkline": { "url": "MCP_URL" } } }
```

VS Code, in `.vscode/mcp.json`:

```json
{ "servers": { "trunkline": { "type": "http", "url": "MCP_URL" } } }
```

ChatGPT on the web (not every plan): **Plugins**, **+**, **Add custom MCP server**, paste the address, choose no
authentication.
<!-- /mcp -->

<!-- extras -->
## Writing in VS Code

VS Code then completes Trunkline and CC: Tweaked names, shows what functions take and return, and marks mistakes.

1. Install [VS Code](https://code.visualstudio.com/) and, in its Extensions view, **Lua** by `sumneko`.
2. Unpack `trunkline-lua-types.zip` (from the site's API page, or `docs/api/generated/` in the project), open the
   `trunkline-lua-types` folder, and write your programs there.
3. Get a file onto the computer by dropping it on the computer's screen, or save it in
   `<world>/computercraft/computer/<id>/` (the command `id` prints the number).

To edit in the computer's folder instead, copy the pack's `.luarc.json` there and set `"workspace.library"` to the
full path of the unpacked `library` folder. A wrapped peripheral needs a hint:
`local phone = peripheral.wrap("left") --[[@as trunkline_phone]]`. A call which can fail returns nil, and VS Code only
marks this faintly, so test the result or wrap the call in `assert`.
<!-- /extras -->

