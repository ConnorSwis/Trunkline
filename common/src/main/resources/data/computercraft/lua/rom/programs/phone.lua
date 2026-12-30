-- phone: the computer's telephone. Settings, contacts, history and texts are in /.trunkline/phone.cfg.
local ui = require("trunkline.ui")

local argv, flags = ui.args({ ... }, { config = true })
local path = flags.config

if flags.help then
  print("Usage:")
  print(" phone        open")
  print(" phone setup  number")
  print(" phone signup <exchange>")
  print("   get a new number")
  print(" phone send <to> <text>")
  print(" phone texts")
  print(" phone texts del <n>")
  print(" phone off    switch off")
  print(" phone status")
  print(" phone dial <target>")
  print(" phone hangup")
  print(" phone add <name> <to>")
  print(" phone del <name>")
  print(" phone contacts")
  print(" phone history")
  print(" phone directory")
  print("Calls are answered in")
  print("the game prompt.")
  return
end

if not ui.requireNetwork() then return end
local phone = require("trunkline.phone")
local net = require("trunkline.net")

local data, code, message = phone.load(path)
if not data then return ui.fail(message, code, "Fix or delete " .. (path or phone.SETTINGS)) end
-- A password which is not saved is kept only while the program runs.
-- (A number got by signing up has one made by the computer, which is always saved.)
local sessionPassword

local function save()
  local ok, saveCode, saveMessage = phone.save(data, path)
  if not ok then ui.fail("cannot save: " .. tostring(saveMessage), saveCode) end
  return ok
end

-- Another tab may have saved since this one read the file, so every change is made to a fresh copy.
-- Nothing here yields, so no other tab can come between reading and writing.
local function update(change)
  data = phone.load(path) or data
  change(data)
  return save()
end

local function effective()
  local settings = data.settings
  if not settings then return nil end
  local copy = {}
  for key, value in pairs(settings) do copy[key] = value end
  copy.password = copy.password or sessionPassword
  return copy
end

local function ask(prompt, default)
  write(prompt .. (default and (" [" .. default .. "]") or "") .. ": ")
  local text = read()
  if not text then return default end
  text = text:match("^%s*(.-)%s*$")
  if text == "" then return default end
  if text == "-" then return nil end
  return text
end

local function askPassword()
  write("Password (empty: none): ")
  local text = read("*")
  if text == "" then return nil end
  return text
end

local function apply()
  local ok, applyCode, applyMessage = phone.configure(effective())
  if not ok then ui.fail(tostring(applyMessage), applyCode, "Run 'phone setup'.") end
  return ok
end

-- Ask an exchange for a new number and switch the phone on with it.
local function signup(spec, name)
  if not spec then
    print("Which exchange gives")
    print("numbers? e.g. acme.craft")
    spec = ask("Exchange", data.settings and data.settings.domain)
    if not spec then return false end
    name = name or ask("Your name (optional)")
  end
  print("Asking " .. spec .. "...")
  local settings, signCode, signMessage = phone.signup(spec:lower(), { name = name })
  if not settings then
    ui.fail(tostring(signMessage), signCode, "Ask the exchange owner, or run 'phone setup'.")
    return false
  end
  local previous, previousPassword = data.settings, sessionPassword
  data.settings, sessionPassword = settings, settings.password
  if not apply() then
    data.settings, sessionPassword = previous, previousPassword
    return false
  end
  print("Your number is " .. settings.number .. (settings.domain and ("@" .. settings.domain) or ""))
  return update(function(d) d.settings = settings end)
end

local function setup()
  local old = data.settings or {}
  print("Phone setup. Enter keeps")
  print("the value, - clears it.")
  if not old.number then print("Leave blank to get a number.") end
  local number = ask("Number", old.number)
  if not number then return signup() end
  if not phone.isNumber(number) then
    ui.fail("use 1-32 letters, digits or * # + . _ -", "invalid", "Run 'phone setup' again.")
    return false
  end
  local domain = ask("Domain", old.domain)
  local exchange = ask("Exchange address", old.exchange)
  local account = ask("Account", old.account or number)
  local password, keep
  if domain or exchange then
    password = askPassword() or old.password or sessionPassword
    if password then
      keep = (ask("Save password? y/n", old.password and "y" or "n") or "n"):lower() == "y"
    end
  end
  local settings = { number = number, domain = domain and domain:lower(), exchange = exchange,
    account = account ~= number and account or nil, password = keep and password or nil }
  local previous, previousPassword = data.settings, sessionPassword
  data.settings, sessionPassword = settings, password
  if not apply() then
    data.settings, sessionPassword = previous, previousPassword
    return false
  end
  return update(function(d) d.settings = settings end)
end

-- Turns the phone on with the saved settings, unless it is already registered or busy.
local function start(interactive)
  if not data.settings then return interactive and setup() end
  local status = phone.state()
  if status.registered or (status.state ~= "idle" and status.state ~= "ended" and status.state ~= "busy") then
    return true
  end
  local settings = data.settings
  if (settings.domain or settings.exchange) and not settings.password and not sessionPassword and interactive then
    print("Phone " .. settings.number)
    sessionPassword = askPassword()
  end
  return apply()
end

local function printStatus()
  local status = phone.state()
  local settings = data.settings
  if settings then print("Number " .. settings.number .. (settings.domain and ("@" .. settings.domain) or "")) end
  print(phone.registrationText(status, settings))
  for _, line in ipairs(phone.describe(status, data)) do print(line) end
end

local function targetOf(text)
  local contact = phone.findContact(data, text)
  return contact and contact.target or text
end

local function unreadText()
  local count = phone.unread(data)
  if count == 0 then return nil end
  return count .. (count == 1 and " new text" or " new texts")
end

-- Keep a text which has just arrived.
local function receive(entry)
  return update(function(d) phone.addText(d, entry) end)
end

-- Send a text and keep it, with what became of it.
local function send(to, text)
  local settings = effective()
  if settings and settings.domain and not to:find("@", 1, true) then to = to .. "@" .. settings.domain end
  local id = phone.newId()
  local state, sendCode, sendMessage = phone.sendText(settings, to, text, { id = id })
  if sendCode ~= "invalid" and sendCode ~= "too_large" and settings then
    update(function(d)
      phone.addText(d, { id = id, peer = to, text = text, time = math.floor(os.epoch("utc") / 1000),
        direction = "out", state = state or "failed" })
    end)
  end
  return state, sendCode, sendMessage
end

local function sentNote(state)
  return state == "delivered" and "Delivered" or "Waiting at the exchange"
end

-- Log in for a moment and collect what is waiting.
local function collect()
  local settings = effective()
  if not settings or not (settings.domain or settings.exchange) or not settings.password then return end
  local deadline = os.clock() + 3
  phone.receiveTexts(settings, settings.password, function(entry)
    deadline = os.clock() + 2
    return receive(entry)
  end, function() return os.clock() >= deadline end)
end

---------------------------------------------------------------------------- commands
local command = argv[1]
if command == "setup" then
  if setup() then print("Saved. Run 'phone'.") end
  return
elseif command == "signup" then
  if signup(argv[2], argv[3] and table.concat(argv, " ", 3)) then print("Saved. Run 'phone'.") end
  return
elseif command == "send" then
  if not argv[3] then return ui.fail("missing number or message", "invalid", "phone send <number> <text>") end
  if data.settings then start(true) end
  local state, sendCode, sendMessage = send(targetOf(argv[2]), ui.fromDisplay(table.concat(argv, " ", 3)))
  if not state then return ui.fail(tostring(sendMessage), sendCode, "Check 'phone status'.") end
  print(sentNote(state))
  return
elseif command == "texts" then
  if argv[2] == "del" then
    local ok, delCode, delMessage
    local saved = update(function(d) ok, delCode, delMessage = phone.removeText(d, tonumber(argv[3]) or 0) end)
    if not ok then return ui.fail(delMessage, delCode, "phone texts") end
    if saved then print("Removed.") end
    return
  end
  if data.settings then start(true) end
  collect()
  if #data.texts == 0 then print("No texts.") end
  local lines, shown = {}, {}
  for index, entry in ipairs(data.texts) do
    local line, state = phone.textLine(entry, data)
    lines[#lines + 1] = index .. " " .. ui.toDisplay(line)
    if entry.direction == "out" then lines[#lines + 1] = "  (" .. state .. ")" end
    shown[#shown + 1] = entry
  end
  if #lines > 0 then textutils.pagedPrint(table.concat(lines, "\n")) end
  update(function(d)
    for _, entry in ipairs(shown) do
      local found = phone.findText(d, entry.id, entry.peer)
      if found then found.unread = nil end
    end
  end)
  return
elseif command == "off" then
  phone.configure(nil)
  phone.hangup()
  print("Phone switched off.")
  return
elseif command == "status" then
  return printStatus()
elseif command == "dial" or command == "call" then
  if not argv[2] then return ui.fail("missing number", "invalid", "phone dial <number>") end
  if data.settings then
    start(true)
    -- An exchange only lets a registered phone use its number, so give a new login a moment.
    local settings = data.settings
    if settings.domain or settings.exchange then
      net.wait(function()
        local status = phone.state()
        return status.registered or status.reason ~= nil or status.state ~= "idle"
      end, 5)
    end
  end
  local id, dialCode, dialMessage = phone.dial(targetOf(argv[2]))
  if not id then return ui.fail(tostring(dialMessage), dialCode) end
  os.sleep(0.5)
  return printStatus()
elseif command == "hangup" then
  phone.hangup()
  print("Done.")
  return
elseif command == "add" then
  local contact, addCode, addMessage
  local saved = update(function(d) contact, addCode, addMessage = phone.addContact(d, argv[2], argv[3]) end)
  if not contact then return ui.fail(addMessage, addCode, "phone add bob 201") end
  if saved then print("Saved " .. contact.name) end
  return
elseif command == "del" then
  local ok, delCode, delMessage
  local saved = update(function(d) ok, delCode, delMessage = phone.removeContact(d, argv[2] or "") end)
  if not ok then return ui.fail(delMessage, delCode, "phone contacts") end
  if saved then print("Removed " .. argv[2]) end
  return
elseif command == "contacts" then
  if #data.contacts == 0 then print("Add a contact with phone add <name> <number>") end
  for _, contact in ipairs(data.contacts) do print(contact.name .. "  " .. contact.target) end
  return
elseif command == "history" then
  if #data.history == 0 then print("No calls yet. Keep 'phone' open to log calls.") end
  local lines = {}
  for _, entry in ipairs(data.history) do
    local who, result = phone.historyLine(entry, data)
    lines[#lines + 1] = who
    lines[#lines + 1] = "  " .. result
  end
  if #lines > 0 then textutils.pagedPrint(table.concat(lines, "\n")) end
  return
elseif command == "directory" then
  local entries, dirCode, dirMessage = phone.directory(data.settings)
  if not entries then return ui.fail(tostring(dirMessage), dirCode, "Check 'phone status'.") end
  if #entries == 0 then print("Nobody is listed.") end
  for _, entry in ipairs(entries) do print(entry.number .. "  " .. entry.name) end
  return
elseif command then
  return ui.fail("unknown command " .. command, "invalid", "phone --help")
end

---------------------------------------------------------------------------- the screen
if not start(true) and not data.settings then return end

local tracker = phone.tracker(data.history)
local view, selected, notice = "main", 1, nil
local listing = {}
local prompting, running = false, true
-- The message being read, and why texts cannot be received, if they cannot.
local open, textProblem

local function wrap(text, width, rows)
  while #text > width do
    local piece = text:sub(1, width + 1)
    local at = piece:match("^.*() ")
    if not at or at < 2 then at = width + 1 end
    rows[#rows + 1] = text:sub(1, at - 1)
    text = text:sub(at):gsub("^ +", "")
  end
  rows[#rows + 1] = text
end

local function title()
  local settings = data.settings
  if not settings then return "Phone" end
  return "Phone " .. settings.number .. (settings.domain and ("@" .. settings.domain) or "")
end

local function listRows()
  if view == "contacts" then
    local rows = {}
    for _, contact in ipairs(data.contacts) do
      rows[#rows + 1] = { text = contact.name .. " " .. contact.target, target = contact.target, name = contact.name }
    end
    return rows
  elseif view == "texts" then
    local rows = {}
    for _, entry in ipairs(data.texts) do
      local line, state = phone.textLine(entry, data)
      if entry.direction == "out" and state == "failed" then line = "! " .. line:sub(3) end
      rows[#rows + 1] = { text = line, entry = entry }
    end
    return rows
  elseif view == "history" then
    local rows = {}
    for _, entry in ipairs(data.history) do
      local who, result = phone.historyLine(entry, data)
      rows[#rows + 1] = { text = who .. ": " .. result, target = entry.peer }
    end
    return rows
  end
  local rows = {}
  for _, entry in ipairs(listing) do
    rows[#rows + 1] = { text = entry.number .. " " .. entry.name, target = entry.number, name = entry.name }
  end
  return rows
end

local function draw()
  local width, height = term.getSize()
  local status = phone.state()
  if prompting then
    if status.state == "ringing_in" then
      local x, y = term.getCursorPos()
      local fg, bg = term.getTextColour(), term.getBackgroundColour()
      ui.row(1, "INCOMING CALL: Enter", colours.black, colours.yellow)
      term.setCursorPos(x, y)
      term.setTextColour(fg)
      term.setBackgroundColour(bg)
    end
    return
  end
  ui.clear()
  ui.row(1, title(), colours.black, colours.lightGrey)
  ui.row(2, phone.registrationText(status, data.settings), status.registered and colours.lime or colours.orange)
  local foot
  if view == "main" then
    local rows = {}
    for _, line in ipairs(phone.describe(status, data)) do wrap(ui.toDisplay(line), width, rows) end
    local waiting = unreadText()
    if waiting then rows[#rows + 1] = waiting .. ": press T" end
    for i = 1, math.min(#rows, height - 6) do ui.row(3 + i, rows[i]) end
    foot = { "D dial  C contacts  X end", "H history M mute S setup", "P directory T texts Q quit" }
  elseif view == "read" and open then
    local rows = {}
    wrap(ui.toDisplay((open.direction == "in" and "From " or "To ")
      .. phone.callerText(data, open.peer, open.direction, open.verified)), width, rows)
    if open.direction == "out" then rows[#rows + 1] = "(" .. (open.state or "failed") .. ")" end
    rows[#rows + 1] = ""
    for paragraph in (ui.toDisplay(open.text) .. " "):gmatch("[^\n]+") do wrap(paragraph, width, rows) end
    local room = height - 6
    selected = math.max(1, math.min(selected, #rows - room + 1))
    for i = selected, math.min(#rows, selected + room - 1) do ui.row(3 + i - selected, rows[i]) end
    foot = { "R reply   D delete", "Up/Down scroll", "B back" }
  else
    local rows = listRows()
    selected = math.max(1, math.min(selected, #rows))
    local room = height - 6
    local first = math.max(1, selected - room + 1)
    local titles = { contacts = "Contacts", history = "Recent calls", directory = "Directory", texts = "Texts" }
    ui.row(3, titles[view], colours.cyan)
    if #rows == 0 then ui.row(4, "(empty)") end
    for i = first, math.min(#rows, first + room - 1) do
      ui.row(4 + i - first, (i == selected and ">" or " ") .. ui.toDisplay(rows[i].text),
        i == selected and colours.yellow or colours.white)
    end
    foot = { "Up/Down  Enter call", view == "contacts" and "A add  R remove" or "A add to contacts",
      "B back" }
    if view == "contacts" then foot[3] = "T text  B back" end
    if view == "texts" then
      foot = { "Up/Down  Enter read", "N new  D delete", "B back" }
    end
  end
  local notice = view == "texts" and textProblem or notice
  if notice then ui.row(height - 3, ui.toDisplay(notice), colours.yellow) end
  for i, line in ipairs(foot) do ui.row(height - 3 + i, line, colours.black, colours.lightGrey) end
  ui.reset()
end

local function refresh()
  local status = phone.state()
  -- The tracker works on the history as it is on disk; it is saved only when it changes.
  local fresh = phone.load(path)
  if fresh then data, tracker.history = fresh, fresh.history end
  if tracker:update(status, os.epoch("utc") / 1000) then save() end
  if status.state == "ringing_in" then view = "main" end
  draw()
end

local function prompt(work)
  prompting = true
  ui.clear()
  term.setCursorPos(1, 2)
  work()
  prompting = false
  draw()
end

local function call(target)
  view = "main"
  local id, dialCode, dialMessage = phone.dial(target)
  if id then
    notice = nil
  elseif dialCode == "in_use" then
    notice = "Already in a call: X ends it"
  else
    notice = tostring(dialMessage) .. " [" .. tostring(dialCode) .. "]"
  end
  refresh()
end

local function addPrompt(target, name)
  prompt(function()
    local chosen = ask("Name", name)
    local number = ask("Number", target)
    local contact, _, addMessage
    update(function(d) contact, _, addMessage = phone.addContact(d, chosen, number) end)
    notice = contact and ("Saved " .. contact.name) or addMessage
  end)
end

local function show(name)
  view, selected, notice = name, 1, nil
  draw()
end

local function writeText(to)
  prompt(function()
    local target = to
    if not target then
      print("To a number, name or")
      print("number@domain")
      target = ask("To")
      if not target then return end
      target = targetOf(target)
    else
      print("To " .. ui.toDisplay(phone.nameFor(data, target)))
    end
    write("Text: ")
    local text = ui.fromDisplay(read() or "")
    if text:match("^%s*$") then notice = "Nothing sent" return end
    print("Sending...")
    local state, sendCode, sendMessage = send(target, text)
    notice = state and sentNote(state) or ("Not sent: " .. tostring(sendMessage) .. " [" .. tostring(sendCode) .. "]")
  end)
end

local function readText(entry)
  open, view, selected, notice = entry, "read", 1, nil
  if entry.unread then
    entry.unread = nil
    update(function(d)
      local found = phone.findText(d, entry.id, entry.peer)
      if found then found.unread = nil end
    end)
  end
  draw()
end

local function deleteText(entry)
  update(function(d)
    local _, index = phone.findText(d, entry.id, entry.peer)
    if index then phone.removeText(d, index) end
  end)
  view, open, notice = "texts", nil, "Deleted"
  draw()
end

local function directory()
  notice = "Asking the exchange..."
  draw()
  local entries, dirCode, dirMessage = phone.directory(data.settings)
  if entries then
    listing = entries
    show("directory")
  else
    notice = tostring(dirMessage) .. " [" .. tostring(dirCode) .. "]"
    draw()
  end
end

local function onChar(char)
  char = char:lower()
  if view == "read" then
    if char == "b" then show("texts")
    elseif char == "r" and open then writeText(open.peer)
    elseif char == "d" and open then deleteText(open) end
  elseif view == "main" then
    if char == "d" then
      prompt(function()
        print("Number, name,")
        print("number@domain or ip:..")
        local text = ask("Dial")
        if text then call(targetOf(text)) end
      end)
    elseif char == "c" then show("contacts")
    elseif char == "h" then show("history")
    elseif char == "t" then show("texts")
    elseif char == "p" then directory()
    elseif char == "x" then
      phone.hangup()
      notice = nil
      refresh()
    elseif char == "m" then
      phone.mute(not phone.state().muted)
      refresh()
    elseif char == "s" then
      prompt(function() notice = setup() and "Saved" or "Setup not saved" end)
    elseif char == "q" then
      running = false
    end
  else
    local row = listRows()[selected]
    if char == "b" then show("main")
    elseif char == "n" and view == "texts" then writeText()
    elseif char == "d" and view == "texts" and row then deleteText(row.entry)
    elseif char == "t" and view == "contacts" and row then writeText(row.target)
    elseif char == "a" and view ~= "texts" then
      if view == "contacts" then addPrompt()
      elseif row then addPrompt(row.target, row.name) end
    elseif char == "r" and view == "contacts" and row then
      update(function(d) phone.removeContact(d, row.name) end)
      draw()
    end
  end
end

local function keyboard()
  while running do
    local event, value = os.pullEvent()
    if event == "char" then
      onChar(value)
    elseif event == "key" and view ~= "main" then
      if value == keys.up then selected = selected - 1
      elseif value == keys.down then selected = selected + 1
      elseif value == keys.enter and view ~= "read" then
        local row = listRows()[selected]
        if row and row.entry then readText(row.entry)
        elseif row and row.target then call(row.target) end
      elseif value == keys.backspace then view = view == "read" and "texts" or "main" end
      draw()
    end
  end
end

local function watch()
  while true do
    refresh()
    net.wait(function(event)
      return event ~= nil and (event[1] == "trunkline_phone" or event[1] == "term_resize")
    end, 1)
  end
end

-- Texts arrive here while the program is open; otherwise they wait at the exchange.
local function mail()
  while true do
    local settings = effective()
    if settings and (settings.domain or settings.exchange) and settings.password then
      local key = settings.number .. "|" .. tostring(settings.domain or settings.exchange) .. "|" .. settings.password
      phone.receiveTexts(settings, settings.password, function(entry)
        local saved = receive(entry)
        notice = "New text from " .. phone.callerText(data, entry.peer, "in", entry.verified)
        draw()
        return saved
      end, function()
        -- Start again when the phone is set up as something else.
        local now = effective()
        return not now or not now.password
          or now.number .. "|" .. tostring(now.domain or now.exchange) .. "|" .. now.password ~= key
      end, function(ok, problem)
        textProblem = not ok and ("No texts: " .. phone.reasonText(problem)) or nil
      end)
    else
      textProblem = "Texts need a password: S"
      os.sleep(1)
    end
  end
end

parallel.waitForAny(keyboard, watch, mail)
ui.clear()
print("Phone closed. Calls still ring until reboot.")
print("'phone off' switches it off.")
print("Texts wait at the exchange.")
