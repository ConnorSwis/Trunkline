-- irc: chat client with channel tabs. Saved servers are kept in /.trunkline/irc.cfg.
-- Its modules lie in the folder beside this program.
if shell then package.path = "/" .. fs.combine(shell.getRunningProgram(), "../?.lua") .. ";" .. package.path end
local ui = require("trunkline.ui")
local store = require("trunkline.store")

local SAVE = "/.trunkline/irc.cfg"
local argv, flags = ui.args({ ... }, { port = true, nick = true })

if flags.help then
  print("Usage:")
  print(" irc [server] [nick]")
  print(" irc <saved name>")
  print(" irc servers")
  print(" irc forget <name>")
  print(" --port <n>")
  print(" --login     ask password")
  print(" --register  new account")
  print(" --pass      server pass")
  print("Inside: /help")
  return
end

local saved, _, problem = store.readTable(SAVE, { servers = {} })
if not saved then
  ui.fail(tostring(problem), "invalid", "Fix or delete " .. SAVE)
  return
end
saved.servers = saved.servers or {}

local function savedNames()
  local names = {}
  for name in pairs(saved.servers) do names[#names + 1] = name end
  table.sort(names)
  return names
end

local function writeSaved()
  return store.writeTable(SAVE, saved)
end

if argv[1] == "servers" then
  for _, name in ipairs(savedNames()) do
    local entry = saved.servers[name]
    print(name .. ": " .. entry.nick .. "@" .. entry.server)
  end
  if #savedNames() == 0 then print("None. In irc: /server save") end
  return
elseif argv[1] == "forget" then
  if not saved.servers[argv[2] or ""] then return ui.fail("no saved server of that name", "not_found", "irc servers") end
  saved.servers[argv[2]] = nil
  writeSaved()
  print("Forgot " .. argv[2])
  return
end

if not ui.requireNetwork() then return end
local irc = require("chatd.irc")
local net = require("trunkline.net")

local target = argv[1]
if not target then
  local names = savedNames()
  if #names > 0 then print("Saved: " .. table.concat(names, " ")) end
  write("Server: ")
  target = read()
  if not target or target == "" then return ui.fail("no server given", "invalid", "irc <server> <nick>") end
end
---@type string?
local savedName = saved.servers[target] and target or nil
local entry = savedName and saved.servers[savedName] or {}
local nick = flags.nick or argv[2] or entry.nick
while not irc.validNick(nick) do
  if nick then print("Use 1-16 letters, digits or _-") end
  write("Nick: ")
  nick = read()
  if not nick or nick == "" then return end
end

local password, serverPassword
if flags.login or flags.register then
  write(flags.register and "New password: " or "Password: ")
  password = read("*")
elseif entry.askLogin and not entry.login then
  -- A saved server whose nick is an account asks until one sign-in has worked.
  write("Password of " .. nick .. " (Enter: guest): ")
  password = read("*")
  if password == "" then password = nil end
end
if flags.pass then
  write("Server password: ")
  serverPassword = read("*")
end

---------------------------------------------------------------------------- buffers
local width, height = term.getSize()
local buffers, byKey = {}, {}
local active = 1
local dirty = true

local function newBuffer(name)
  local key = name:lower()
  if byKey[key] then return byKey[key] end
  local buffer = { name = name, key = key, lines = {}, unread = 0, scroll = 0 }
  buffers[#buffers + 1] = buffer
  byKey[key] = buffer
  dirty = true
  return buffer
end
local status = newBuffer("status")

local function current() return buffers[active] end

local function show(buffer)
  for i, other in ipairs(buffers) do
    if other == buffer then active = i end
  end
  buffer.unread, buffer.mention, buffer.scroll = 0, false, 0
  dirty = true
end

local function closeBuffer(buffer)
  if buffer == status then return end
  for i, other in ipairs(buffers) do
    if other == buffer then
      table.remove(buffers, i)
      byKey[buffer.key] = nil
      if active > i or active > #buffers then active = active - 1 end
      break
    end
  end
  dirty = true
end

local function add(buffer, text, colour, label, labelColour)
  local lines = buffer.lines
  lines[#lines + 1] = { text = ui.toDisplay(text), colour = colour,
    label = label and ui.toDisplay(label), labelColour = labelColour }
  if #lines > 200 then table.remove(lines, 1) end
  if buffer ~= current() then buffer.unread = buffer.unread + 1
  elseif buffer.scroll > 0 then buffer.scroll = buffer.scroll + 1 end
  dirty = true
end

local nickColours = { colours.orange, colours.magenta, colours.lightBlue, colours.yellow, colours.lime,
  colours.pink, colours.cyan, colours.purple, colours.green }

local function nickColour(name)
  local sum = 0
  for i = 1, #name do sum = sum + name:byte(i) end
  return nickColours[sum % #nickColours + 1]
end

---------------------------------------------------------------------------- client events
local client

local function rememberChannels()
  if not savedName then return end
  local list, names = {}, {}
  for key in pairs(client.wanted) do names[#names + 1] = key end
  table.sort(names)
  for _, key in ipairs(names) do list[#list + 1] = { client.wanted[key].name, client.wanted[key].key } end
  saved.servers[savedName].channels = list
  writeSaved()
end

local function where(name)
  if name and byKey[name:lower()] then return byKey[name:lower()] end
  return status
end

local function mentions(text)
  local own = client.nick:lower():gsub("%p", "%%%0")
  return (" " .. text:lower() .. " "):find("[^%w_]" .. own .. "[^%w_]") ~= nil
end

local function onMessage(event, notice)
  local buffer
  if event.server then
    buffer = status
  elseif notice and event.private and not event.mine then
    buffer = current()
  elseif event.buffer then
    buffer = newBuffer(event.buffer)
  else
    buffer = status
  end
  local label, colour = "<" .. event.nick .. ">", nickColour(event.nick)
  local textColour
  if event.action then label = "* " .. event.nick
  elseif notice then label = "-" .. event.nick .. "-" end
  if event.mine then colour = colours.lightGrey
  elseif not notice and (event.private or mentions(event.text)) then
    textColour = colours.yellow
    if buffer ~= current() then buffer.mention = true end
  end
  add(buffer, event.text, textColour, label, colour)
end

local onEvent = {}

function onEvent.message(event) onMessage(event, false) end
function onEvent.notice(event) onMessage(event, true) end

function onEvent.state() add(status, "Connecting...", colours.lightGrey) end
function onEvent.ready(event)
  add(status, "Connected as " .. client.nick .. ". /join #channel", colours.lime)
end
function onEvent.disconnected(event)
  for _, buffer in ipairs(buffers) do
    add(buffer, "Disconnected: " .. tostring(event.text) .. " [" .. tostring(event.code) .. "]", colours.red)
  end
  if event.code == "not_found" then add(status, "Check the server name: /reconnect after fixing DNS.", colours.lightGrey) end
end
function onEvent.waiting(event)
  add(status, ("Trying again in %ds (/reconnect: now)"):format(math.ceil(event.delay)), colours.lightGrey)
end
function onEvent.failed(event)
  add(status, "Gave up: " .. event.text, colours.red)
  add(status, "Fix it (/login, /nick) then /reconnect", colours.lightGrey)
  show(status)
end
function onEvent.note(event)
  add(where(event.buffer), event.text, event.level == "error" and colours.red or colours.lightGrey)
end
function onEvent.error(event)
  add(current(), event.text, colours.red)
  if event.numeric == "433" and event.text:find("registered", 1, true) then
    add(current(), "Yours? /quit, then: irc --login " .. (savedName or target), colours.lightGrey)
  end
end
function onEvent.login(event)
  add(current(), event.text or "Logged in", colours.lime)
  if savedName and client.credential then
    saved.servers[savedName].login = client.credential
    saved.servers[savedName].account = client.account
    writeSaved()
  end
end

function onEvent.join(event)
  local mine = event.nick:lower() == client.nick:lower()
  if mine then
    local buffer = newBuffer(event.buffer)
    show(buffer)
    rememberChannels()
  end
  add(where(event.buffer), event.nick .. " joined " .. event.buffer, colours.lightGrey)
end

function onEvent.part(event)
  if event.me then
    local buffer = byKey[event.buffer:lower()]
    if buffer then closeBuffer(buffer) end
    add(status, "You left " .. event.buffer, colours.lightGrey)
    rememberChannels()
  else
    add(where(event.buffer), event.nick .. " left" .. (event.text and (": " .. event.text) or ""), colours.lightGrey)
  end
end

function onEvent.kick(event)
  local text = (event.me and "You were" or (event.nick .. " was")) .. " kicked by " .. event.by
    .. (event.text and (": " .. event.text) or "")
  add(where(event.buffer), text, event.me and colours.red or colours.lightGrey)
  if event.me then rememberChannels() end
end

function onEvent.quit(event)
  local text = event.nick .. " quit" .. (event.text and (": " .. event.text) or "")
  for _, name in ipairs(event.buffers) do add(where(name), text, colours.lightGrey) end
  local private = byKey[event.nick:lower()]
  if private then add(private, text, colours.lightGrey) end
end

function onEvent.nick(event)
  local text = (event.me and "You are" or (event.nick .. " is")) .. " now " .. event.new
  for _, name in ipairs(event.buffers) do add(where(name), text, colours.lightGrey) end
  if event.me and #event.buffers == 0 then add(current(), text, colours.lightGrey) end
  local private = byKey[event.nick:lower()]
  if private and not byKey[event.new:lower()] then
    byKey[private.key] = nil
    private.name, private.key = event.new, event.new:lower()
    byKey[private.key] = private
  end
end

function onEvent.topic(event)
  add(where(event.buffer), (event.nick and (event.nick .. " set the topic: ") or "Topic: ") .. event.text,
    colours.cyan)
end
function onEvent.mode(event)
  add(where(event.buffer), (event.nick or "?") .. " sets mode " .. event.text, colours.lightGrey)
end
function onEvent.names(event)
  if not byKey[(event.buffer or ""):lower()] then add(current(), event.buffer .. ": " .. event.text) end
end
function onEvent.invite(event)
  add(current(), event.nick .. " invites you: /join " .. event.channel, colours.yellow)
end
function onEvent.numeric(event)
  if event.quiet then return end
  add(event.buffer and where(event.buffer) or current(), event.text, event.problem and colours.red or nil)
end

client = irc.new({
  server = entry.server or target, port = tonumber(flags.port) or entry.port, nick = nick,
  password = password, register = flags.register, account = entry.account,
  credential = not flags.register and not password and entry.login or nil,
  serverPassword = serverPassword or entry.serverPassword, channels = entry.channels,
  onEvent = function(event)
    local handler = onEvent[event.type]
    if handler then handler(event) end
  end,
})

---------------------------------------------------------------------------- drawing
local input, cursor = "", 0
local history, historyAt = {}, nil
local completion

local function channelOf(buffer)
  return client.channels[buffer.key]
end

local function listWidth()
  if width >= 40 and channelOf(current()) then return 13 end
  return 0
end

local function wrap(line, room)
  local prefix = line.label and (line.label .. " ") or ""
  local text = prefix .. line.text
  local rows = {}
  repeat
    local piece = text:sub(1, room)
    if #text > room then
      local space = piece:match("^.*() ")
      if space and space > room / 2 then piece = piece:sub(1, space) end
    end
    rows[#rows + 1] = piece
    text = text:sub(#piece + 1)
  until text == ""
  return rows, #prefix
end

local tabSpans = {}

local function drawTabs()
  ui.row(1, "", colours.white, colours.grey)
  local labels = {}
  for i, buffer in ipairs(buffers) do
    local name = ui.clip(ui.toDisplay(buffer.name), 10)
    if i ~= active and buffer.unread > 0 then name = name .. (buffer.mention and "!" or "+") end
    labels[i] = " " .. name .. " "
  end
  -- Start far enough right that the active tab is on screen.
  local first, used = active, #labels[active]
  while first > 1 and used + #labels[first - 1] <= width - 1 do
    first = first - 1
    used = used + #labels[first]
  end
  tabSpans = {}
  local x = 1
  if first > 1 then
    term.setCursorPos(1, 1)
    term.write("<")
    x = 2
  end
  for i = first, #buffers do
    if x > width then break end
    term.setCursorPos(x, 1)
    term.setTextColour(ui.colour(buffers[i].mention and colours.yellow or colours.white))
    term.setBackgroundColour(ui.colour(i == active and colours.blue or colours.grey, true))
    local text = labels[i]
    if not term.isColour() and i == active then text = "[" .. text:sub(2, -2) .. "]" end
    term.write(text:sub(1, width - x + 1))
    tabSpans[#tabSpans + 1] = { from = x, to = x + #text - 1, buffer = buffers[i] }
    x = x + #text
  end
end

local function drawMessages()
  local buffer = current()
  local side = listWidth()
  local room, rows = width - side, height - 3
  local collected = {}
  local needed = rows + buffer.scroll
  for i = #buffer.lines, 1, -1 do
    local line = buffer.lines[i]
    local wrapped, prefix = wrap(line, room)
    for j = #wrapped, 1, -1 do
      collected[#collected + 1] = { text = wrapped[j], line = line, prefix = j == 1 and prefix or 0 }
    end
    if #collected >= needed then break end
  end
  if buffer.scroll > math.max(0, #collected - rows) then buffer.scroll = math.max(0, #collected - rows) end
  for row = 1, rows do
    local item = collected[rows - row + 1 + buffer.scroll]
    term.setCursorPos(1, row + 1)
    term.setBackgroundColour(colours.black)
    term.setTextColour(colours.white)
    term.write((" "):rep(room))
    if item then
      term.setCursorPos(1, row + 1)
      if item.prefix > 0 then
        term.setTextColour(ui.colour(item.line.labelColour or colours.white))
        term.write(item.text:sub(1, item.prefix))
      end
      term.setTextColour(ui.colour(item.line.colour or colours.white))
      term.write(item.text:sub(item.prefix + 1))
    end
  end
  if side > 0 then
    local members = {}
    for _, member in pairs(channelOf(buffer).members) do members[#members + 1] = member end
    local function rank(m) return m.op and 0 or m.voice and 1 or 2 end
    table.sort(members, function(a, b)
      if rank(a) ~= rank(b) then return rank(a) < rank(b) end
      return a.nick:lower() < b.nick:lower()
    end)
    for row = 1, rows do
      local member = members[row]
      term.setCursorPos(room + 1, row + 1)
      term.setTextColour(ui.colour(colours.grey))
      term.write("|")
      local text = ""
      if member then
        text = (member.op and "@" or member.voice and "+" or " ") .. member.nick
        term.setTextColour(ui.colour(nickColour(member.nick)))
      end
      if row == rows and #members > rows then text = "+" .. (#members - rows + 1) .. " more" end
      text = ui.clip(ui.toDisplay(text), side - 1)
      term.write(text .. (" "):rep(side - 1 - #text))
    end
  end
end

-- Passwords are never shown or kept in the input history.
local function secretStart(text)
  local _, stop = text:find("^/register%s+")
  if not stop then _, stop = text:find("^/login%s+") end
  if not stop then _, stop = text:find("^/oper%s+%S+%s+") end
  if not stop then _, stop = text:find("^/serverpass%s+") end
  return stop
end

local function draw()
  dirty = false
  term.setCursorBlink(false)
  drawTabs()
  drawMessages()
  local buffer, channel = current(), channelOf(current())
  local state = client.state == "ready" and client.nick or (client.nick .. " (" .. client.state .. ")")
  local info = state
  if buffer.scroll > 0 then info = "-- scrolled -- " .. state
  elseif channel and channel.topic then info = state .. " | " .. ui.toDisplay(channel.topic) end
  ui.row(height - 1, info, colours.black, colours.lightGrey)

  local shown = input
  local stop = secretStart(input)
  if stop then shown = input:sub(1, stop) .. ("*"):rep(#input - stop) end
  local room = width - 2
  local offset = math.max(0, cursor - room)
  ui.row(height, "> " .. shown:sub(offset + 1, offset + room + 1))
  ui.reset()
  term.setCursorPos(3 + cursor - offset, height)
  term.setCursorBlink(true)
end

---------------------------------------------------------------------------- commands
local exiting, restart, running = false, false, false
local scheduler

local function report(ok, code, message)
  if not ok then add(current(), tostring(message or code), colours.red) end
end

local function channelArgument(rest)
  local first, after = rest:match("^(#%S+)%s*(.*)$")
  if first then return first, after end
  if channelOf(current()) then return current().name, rest end
  add(current(), "Do this in a channel tab, or name one.", colours.red)
  return nil
end

local function connected()
  if client.state == "ready" then return true end
  add(current(), "Not connected. Wait or /reconnect", colours.red)
  return false
end

local function send(command, middle, trailing)
  if connected() then report(client:sendCommand(command, middle, trailing)) end
end

local help = {
  "/join #chan [key]  /part  /close",
  "/msg nick text     /query nick",
  "/me does  /notice nick text",
  "/nick name  /away [why]",
  "/topic [text]  /names  /list",
  "/who  /whois nick  /motd",
  "/register pass  /login pass",
  "/chanreg  /chandrop",
  "Ops: /op /deop /voice /devoice",
  " /kick nick [why] /invite nick",
  " /ban mask /unban mask /bans",
  " /mode +imnst  +k key  +l n",
  "/server save [name]",
  "/reconnect /disconnect /quit",
  "Tab: complete or next tab",
  "PgUp/PgDn: scroll",
}

local commands = {}

function commands.help()
  for _, line in ipairs(help) do add(current(), line, colours.lightBlue) end
end

function commands.join(rest)
  local name, key = rest:match("^(%S+)%s*(%S*)")
  if not name then return add(current(), "Usage: /join #channel [key]", colours.red) end
  report(client:join(name, key ~= "" and key or nil))
end

function commands.part(rest)
  local name, reason = channelArgument(rest)
  if name then report(client:part(name, reason ~= "" and reason or nil)) end
end

function commands.close()
  local buffer = current()
  if channelOf(buffer) then return commands.part("") end
  if buffer.name:sub(1, 1) == "#" then client:part(buffer.name) end
  closeBuffer(buffer)
end

function commands.clear()
  current().lines = {}
end

function commands.query(rest)
  local name = rest:match("^(%S+)")
  if name then show(newBuffer(name)) end
end

function commands.msg(rest)
  local name, text = rest:match("^(%S+)%s+(.+)$")
  if not name then return add(current(), "Usage: /msg nick text", colours.red) end
  report(client:say(name, text))
end

function commands.notice(rest)
  local name, text = rest:match("^(%S+)%s+(.+)$")
  if not name then return add(current(), "Usage: /notice nick text", colours.red) end
  report(client:say(name, text, true))
end

function commands.me(rest)
  if current() == status then return add(status, "Do this in a channel or query tab.", colours.red) end
  report(client:action(current().name, rest))
end

function commands.nick(rest)
  local name = rest:match("^(%S+)")
  if not irc.validNick(name) then return add(current(), "Usage: /nick name (1-16)", colours.red) end
  if client.state == "ready" then
    send("NICK", { name })
  else
    client.wantedNick, client.nick = name, name
    add(current(), "Nick set to " .. name, colours.lightGrey)
  end
end

function commands.topic(rest)
  local name, text = channelArgument(rest)
  if name then send("TOPIC", { name }, text ~= "" and text or nil) end
end

function commands.mode(rest)
  local name, flags_ = channelArgument(rest)
  if not name then return end
  local middle = { name }
  for word in flags_:gmatch("%S+") do middle[#middle + 1] = word end
  send("MODE", middle)
end

local function memberMode(flag)
  return function(rest)
    local name, who = channelArgument(rest)
    local target_ = who and who:match("^(%S+)")
    if not name then return end
    if not target_ then return add(current(), "Name a nick or mask.", colours.red) end
    send("MODE", { name, flag, target_ })
  end
end
commands.op, commands.deop = memberMode("+o"), memberMode("-o")
commands.voice, commands.devoice = memberMode("+v"), memberMode("-v")
commands.ban, commands.unban = memberMode("+b"), memberMode("-b")

function commands.bans()
  local name = channelArgument("")
  if name then send("MODE", { name, "b" }) end
end

function commands.kick(rest)
  local name, after = channelArgument(rest)
  if not name then return end
  local who, reason = after:match("^(%S+)%s*(.*)$")
  if not who then return add(current(), "Usage: /kick nick [why]", colours.red) end
  send("KICK", { name, who }, reason ~= "" and reason or nil)
end

function commands.invite(rest)
  local who, name = rest:match("^(%S+)%s*(%S*)")
  if name == "" then name = channelOf(current()) and current().name end
  if not (who and name) then return add(current(), "Usage: /invite nick #chan", colours.red) end
  send("INVITE", { who, name })
end

function commands.away(rest) send("AWAY", nil, rest ~= "" and rest or nil) end
function commands.who(rest) send("WHO", { rest ~= "" and rest or current().name }) end
function commands.whois(rest) send("WHOIS", { rest ~= "" and rest or current().name }) end
function commands.list() send("LIST") end
function commands.motd() send("MOTD") end

function commands.names()
  local channel = channelOf(current())
  if not channel then return send("LIST") end
  local out = {}
  for _, member in pairs(channel.members) do
    out[#out + 1] = (member.op and "@" or member.voice and "+" or "") .. member.nick
  end
  table.sort(out)
  add(current(), "Here: " .. table.concat(out, " "), colours.lightBlue)
end

function commands.register(rest)
  report(client:registerAccount(rest))
end

function commands.login(rest)
  if rest == "" then return add(current(), "Usage: /login password", colours.red) end
  if client.state == "ready" then return report(client:login(rest, client.nick)) end
  client.password, client.account, client.credential = rest, client.wantedNick, nil
  add(current(), "Password set. /reconnect", colours.lightGrey)
end

function commands.serverpass(rest)
  client.serverPassword = rest ~= "" and rest or nil
  add(current(), "Server password set. /reconnect", colours.lightGrey)
end

function commands.oper(rest)
  local name, pass = rest:match("^(%S+)%s+(.+)$")
  if not name then return add(current(), "Usage: /oper name password", colours.red) end
  send("OPER", { name }, pass)
end

function commands.kill(rest)
  local who, reason = rest:match("^(%S+)%s*(.*)$")
  if who then send("KILL", { who }, reason) end
end

function commands.chanreg()
  local name = channelArgument("")
  if name then send("CHANNEL", { "REGISTER", name }) end
end

function commands.chandrop()
  local name = channelArgument("")
  if name then send("CHANNEL", { "DROP", name }) end
end

function commands.server(rest)
  local action, name = rest:match("^(%S*)%s*(%S*)")
  if action == "save" then
    if name == "" then name = savedName or client.server end
    savedName = name
    saved.servers[name] = { server = client.server, port = client.port, nick = client.nick,
      account = client.account, login = client.credential, serverPassword = client.serverPassword }
    rememberChannels()
    if writeSaved() then add(current(), "Saved. Next time: irc " .. name, colours.lime)
    else add(current(), "Could not save: disk full?", colours.red) end
  elseif action == "forget" and saved.servers[name] then
    saved.servers[name] = nil
    if savedName == name then savedName = nil end
    writeSaved()
    add(current(), "Forgot " .. name, colours.lightGrey)
  else
    add(current(), "Saved: " .. table.concat(savedNames(), " "), colours.lightBlue)
    add(current(), "/server save|forget <name>", colours.lightBlue)
  end
end

function commands.reconnect()
  if not running then restart = true end
  client:reconnectNow()
end

function commands.disconnect()
  client:quit("Disconnected")
  add(current(), "Disconnected. /reconnect to return.", colours.lightGrey)
end

function commands.quit(rest)
  exiting = true
  client:quit(rest ~= "" and rest or nil)
end

function commands.raw(rest)
  if connected() then report(client:raw(rest)) end
end

function commands.win(rest)
  local buffer = buffers[tonumber(rest) or 0] or byKey[rest:lower()]
  if buffer then show(buffer) end
end

local function submit()
  local text = input
  input, cursor, historyAt, completion = "", 0, nil, nil
  if text == "" then return end
  if not secretStart(text) then
    history[#history + 1] = text
    if #history > 50 then table.remove(history, 1) end
  end
  current().scroll = 0
  if text:sub(1, 1) == "/" and text:sub(1, 2) ~= "//" then
    local command, rest = text:match("^/(%S*)%s*(.*)$")
    local run = commands[command:lower()]
    if run then run(ui.fromDisplay(rest))
    else add(current(), "Unknown command /" .. command .. " (see /help)", colours.red) end
    return
  end
  if text:sub(1, 2) == "//" then text = text:sub(2) end
  if current() == status then
    return add(status, "Join a channel first: /join #name", colours.red)
  end
  report(client:say(current().name, ui.fromDisplay(text)))
end

local function nextTab(step)
  show(buffers[(active - 1 + step) % #buffers + 1])
end

local function complete()
  if not completion then
    local start, word = input:sub(1, cursor):match("()([^%s]*)$")
    local channel = channelOf(current())
    if word == "" or not channel then return false end
    local matches = {}
    for _, member in pairs(channel.members) do
      if member.nick:lower():sub(1, #word) == word:lower() then matches[#matches + 1] = member.nick end
    end
    if #matches == 0 then return true end
    table.sort(matches)
    completion = { start = start, matches = matches, index = 0, tail = input:sub(cursor + 1) }
  end
  completion.index = completion.index % #completion.matches + 1
  local name = completion.matches[completion.index]
  if completion.start == 1 then name = name .. ": " end
  input = input:sub(1, completion.start - 1) .. name
  cursor = #input
  input = input .. completion.tail
  return true
end

local function insert(text)
  text = text:gsub("[%z\1-\31]", " ")
  if #input + #text > 1500 then return end
  input = input:sub(1, cursor) .. text .. input:sub(cursor + 1)
  cursor = cursor + #text
  completion = nil
end

local function recall(step)
  if #history == 0 then return end
  historyAt = (historyAt or #history + 1) + step
  if historyAt > #history then
    historyAt, input = nil, ""
  else
    historyAt = math.max(1, historyAt)
    input = history[historyAt]
  end
  cursor, completion = #input, nil
end

local function scroll(amount)
  current().scroll = math.max(0, current().scroll + amount)
end

local function onKey(key)
  if key == keys.enter or key == keys.numPadEnter then submit()
  elseif key == keys.tab then
    if not complete() then nextTab(1) end
  elseif key == keys.backspace then
    if cursor > 0 then
      input = input:sub(1, cursor - 1) .. input:sub(cursor + 1)
      cursor, completion = cursor - 1, nil
    end
  elseif key == keys.delete then input = input:sub(1, cursor) .. input:sub(cursor + 2)
  elseif key == keys.left then
    if input == "" then nextTab(-1) else cursor, completion = math.max(0, cursor - 1), nil end
  elseif key == keys.right then
    if input == "" then nextTab(1) else cursor, completion = math.min(#input, cursor + 1), nil end
  elseif key == keys.home then cursor = 0
  elseif key == keys["end"] then cursor = #input
  elseif key == keys.up then recall(-1)
  elseif key == keys.down then recall(1)
  elseif key == keys.pageUp then scroll(height - 4)
  elseif key == keys.pageDown then scroll(-(height - 4))
  end
end

local function uiTask()
  add(status, "Type /help for commands.", colours.lightBlue)
  while not exiting do
    if dirty then draw() end
    local event, a, b, c = os.pullEvent()
    if event == "key" then onKey(a); dirty = true
    elseif event == "char" then insert(a); dirty = true
    elseif event == "paste" then insert(a); dirty = true
    elseif event == "mouse_click" and c == 1 then
      for _, span in ipairs(tabSpans) do
        if b >= span.from and b <= span.to then show(span.buffer) end
      end
    elseif event == "mouse_scroll" then scroll(-a * 3); dirty = true
    elseif event == "term_resize" then width, height = term.getSize(); dirty = true
    end
  end
  -- Give the goodbye a moment to leave; a connection attempt in progress is abandoned.
  net.wait(function() return not running end, 3)
  scheduler:stop()
end

local function clientTask()
  while not exiting do
    running = true
    client:run()
    running = false
    dirty = true
    os.queueEvent(irc.WAKE)
    net.wait(function()
      if exiting or restart then return true end
      return false
    end)
    if not exiting then
      restart = false
      client:reset()
    end
  end
end

scheduler = net.scheduler(function(err)
  if err ~= "Terminated" then add(status, "Internal error: " .. tostring(err), colours.red) end
end)
scheduler:spawn(clientTask)
scheduler:spawn(uiTask)
local ok, err = pcall(scheduler.run, scheduler)
if client.sid then
  client:quit("Leaving")
  client:_flush() ---@diagnostic disable-line: invisible
  trunkline.close(client.sid)
end
term.setCursorBlink(false)
ui.clear()
if not ok and err ~= "Terminated" then ui.fail(tostring(err), nil, "Run 'irc' again.") end
