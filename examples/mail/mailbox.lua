-- mailbox: read and write mail. Messages are data: nothing in them is executed, and attachments are only
-- written where the user says.
local ui = require("trunkline.ui")
local mail = require("trunkline.mail")

local argv, flags = ui.args({ ... }, { server = true })
if flags.help then
  print("Usage: mailbox [address]")
  print(" --server <host>")
  print(" --forget  remove login")
  print("Lists: arrows, enter,")
  print(" c write, d delete,")
  print(" r refresh, b back")
  print("Reading: r reply, a all,")
  print(" f forward, d delete,")
  print(" m move, u unread,")
  print(" s save attachment")
  print("Tab cancels a prompt.")
  print("Writing: Ctrl opens")
  print(" Send/Attach/Cancel.")
  return
end
if flags.forget then
  mail.forgetAccount()
  print("Forgotten.")
  return
end
if not ui.requireNetwork() then return end

local width, height = term.getSize()
local account = mail.loadAccount() or {}
local session, secret
local notice = ""
local running = true

---------------------------------------------------------------------------- drawing
local function header(text)
  width, height = term.getSize()
  term.setCursorBlink(false)
  ui.row(1, text, colours.white, colours.blue)
end

local function footer(text)
  ui.row(height, text, colours.black, colours.lightGrey)
  ui.reset()
end

-- The keys of a screen, wrapped over as many bottom rows as they need. A notice takes the last one.
-- Returns the number of rows used.
local function keyBar(labels, message)
  local rows = { "" }
  for _, label in ipairs(labels) do
    if rows[#rows] == "" then rows[#rows] = label
    elseif #rows[#rows] + 1 + #label <= width then rows[#rows] = rows[#rows] .. " " .. label
    else rows[#rows + 1] = label end
  end
  if message ~= "" then rows[#rows] = message end
  for i, text in ipairs(rows) do ui.row(height - #rows + i, text, colours.black, colours.lightGrey) end
  ui.reset()
  return #rows
end

local function blank(from, to)
  for y = from, to do ui.row(y, "") end
end

local function status(text)
  width, height = term.getSize()
  footer(text)
end

local function describe(code, message)
  return tostring(message or code) .. (code and (" [" .. code .. "]") or "")
end

---------------------------------------------------------------------------- line editing
-- A field holds display bytes (Latin-1); ui.fromDisplay turns it into UTF-8.
local function field(value, mask)
  value = value or ""
  return { value = value, cursor = #value + 1, mask = mask }
end

local function insert(f, text)
  text = text:gsub("[%c]", " ")
  f.value = f.value:sub(1, f.cursor - 1) .. text .. f.value:sub(f.cursor)
  if #f.value > 1024 then f.value = f.value:sub(1, 1024) end
  f.cursor = math.min(f.cursor + #text, #f.value + 1)
end

local function editKey(f, key)
  if key == keys.left then f.cursor = math.max(1, f.cursor - 1)
  elseif key == keys.right then f.cursor = math.min(#f.value + 1, f.cursor + 1)
  elseif key == keys.home then f.cursor = 1
  elseif key == keys["end"] then f.cursor = #f.value + 1
  elseif key == keys.backspace then
    if f.cursor > 1 then
      f.value = f.value:sub(1, f.cursor - 2) .. f.value:sub(f.cursor)
      f.cursor = f.cursor - 1
    end
  elseif key == keys.delete then
    f.value = f.value:sub(1, f.cursor - 1) .. f.value:sub(f.cursor + 1)
  end
end

-- Draw a labelled field on one row; returns where the cursor belongs.
local function drawField(y, label, f, active)
  local room = math.max(1, width - #label)
  local first = math.max(1, f.cursor - room + 1)
  local shown = f.value:sub(first, first + room - 1)
  if f.mask then shown = ("*"):rep(#shown) end
  ui.row(y, label .. shown, active and colours.yellow or colours.white)
  return #label + f.cursor - first + 1, y
end

local function placeCursor(x, y)
  term.setCursorPos(math.min(x, width), y)
  term.setTextColour(colours.white)
  term.setCursorBlink(true)
end

local function isEnter(key) return key == keys.enter or key == keys.numPadEnter end

--- Ask for one line at the bottom of the screen; nil when cancelled with tab.
local function ask(label, default)
  local f = field(default)
  while true do
    width, height = term.getSize()
    ui.row(height - 1, label .. " (tab: cancel)", colours.black, colours.lightGrey)
    placeCursor(drawField(height, "> ", f, true))
    local event, a = os.pullEvent()
    if event == "char" or event == "paste" then insert(f, a)
    elseif event == "key" then
      if isEnter(a) then
        term.setCursorBlink(false)
        return f.value
      elseif a == keys.tab then
        term.setCursorBlink(false)
        return nil
      end
      editKey(f, a)
    end
  end
end

local function confirm(question)
  status(question .. " y/n")
  while true do
    local event, a = os.pullEvent()
    if event == "char" then return a == "y" or a == "Y" end
    if event == "key" and (a == keys.tab or a == keys.backspace) then return false end
  end
end

---------------------------------------------------------------------------- scrolling list
--- Show rows until the user acts. Returns the action name and the selected index.
local function menu(title, rows, labels, commands, selected)
  selected = math.max(1, math.min(selected or 1, #rows))
  local top = 1
  while true do
    header(title)
    local bar = keyBar(labels, notice)
    local view = height - 1 - bar
    if selected < top then top = selected end
    if selected >= top + view then top = selected - view + 1 end
    for i = 0, view - 1 do
      local index = top + i
      local row = rows[index]
      if row then
        local active = index == selected
        ui.row(2 + i, (active and ">" or " ") .. row.text, row.colour or colours.white,
          active and colours.grey or colours.black)
      else
        ui.row(2 + i, "")
      end
    end
    local event, a, _, y = os.pullEvent()
    if event == "key" then
      notice = ""
      if a == keys.up then selected = math.max(1, selected - 1)
      elseif a == keys.down then selected = math.min(#rows, selected + 1)
      elseif a == keys.pageUp then selected = math.max(1, selected - view)
      elseif a == keys.pageDown then selected = math.min(#rows, selected + view)
      elseif isEnter(a) or a == keys.right then return "open", selected
      elseif a == keys.backspace or a == keys.left then return "back", selected
      elseif a == keys.delete then return "delete", selected
      end
    elseif event == "char" then
      notice = ""
      local action = commands[a]
      if action then return action, selected end
    elseif event == "mouse_scroll" then
      selected = math.max(1, math.min(#rows, selected + a))
    elseif event == "mouse_click" then
      local index = top + y - 2
      if y >= 2 and y <= height - bar and rows[index] then
        if index == selected then return "open", selected end
        selected = index
      end
    end
  end
end

---------------------------------------------------------------------------- the connection
local function disconnect()
  if session then session:close() end
  session = nil
end

local function connect(using)
  disconnect()
  status("Connecting...")
  local opened, code, message = mail.open(account.address, { server = account.server })
  if not opened then return nil, code, message end
  local login
  login, code, message = opened:login(using)
  if not login then
    opened:close()
    return nil, code, message
  end
  session, secret = opened, login
  return true
end

local lost = { closed = true, reset = true }

-- Run a request, logging in again once if the server has dropped the connection.
local function call(work)
  local result, code, message
  if session then
    result, code, message = work(session)
    if result or not lost[code] then return result, code, message end
  end
  local ok
  ok, code, message = connect(secret)
  if not ok then return nil, code, message end
  return work(session)
end

---------------------------------------------------------------------------- composing
local function splitLines(text)
  local lines = {}
  for line in (text .. "\n"):gmatch("([^\n]*)\n") do lines[#lines + 1] = ui.toDisplay(line) end
  return lines
end

-- The body as it appears on screen: each line wrapped, preferably after a space.
local function wrapRows(lines, room)
  local rows = {}
  for index, line in ipairs(lines) do
    local from = 1
    while #line - from + 1 >= room do
      local cut = from + room - 2
      for i = cut, from, -1 do
        if line:sub(i, i) == " " then
          cut = i
          break
        end
      end
      rows[#rows + 1] = { line = index, from = from, to = cut, last = false }
      from = cut + 1
    end
    rows[#rows + 1] = { line = index, from = from, to = #line, last = true }
  end
  return rows
end

local function cursorRow(rows, line, column)
  for i, row in ipairs(rows) do
    if row.line == line and column >= row.from and (column <= row.to or (row.last and column <= row.to + 1)) then
      return i
    end
  end
  return #rows
end

local function sizeOf(attachment)
  local data = mail.base64Decode(attachment.data)
  return data and #data or 0
end

local function attachFile(draft)
  local path = ask("File to attach")
  if not path or path == "" then return end
  path = shell.resolve(path)
  if not fs.exists(path) or fs.isDir(path) then
    notice = "No such file: /" .. path
    return
  end
  local total = fs.getSize(path)
  for _, item in ipairs(draft.attachments) do total = total + sizeOf(item) end
  if total > mail.MAX_ATTACHMENTS or #draft.attachments >= mail.MAX_ATTACHMENT_COUNT then
    notice = "Attachment limit: 16 KiB total"
    return
  end
  local handle = fs.open(path, "rb")
  if not handle then
    notice = "Cannot read /" .. path
    return
  end
  local data = handle.readAll() or ""
  handle.close()
  draft.attachments[#draft.attachments + 1] = mail.attachment(fs.getName(path), data)
  notice = "Attached " .. fs.getName(path)
end

local composeMenu = { { "s", "Send" }, { "a", "Attach" }, { "r", "Remove" }, { "c", "Cancel" } }

--- Edit and send a draft. True when it was sent.
local function compose(draft)
  draft.attachments = draft.attachments or {}
  local to, subject = field(draft.to), field(ui.toDisplay(draft.subject or ""))
  local lines = splitLines(draft.body or "")
  local line, column = 1, 1
  local focus = to.value == "" and 1 or 3
  local top = 1
  local menuAt = nil
  local changed = false
  notice = ""

  local function send()
    status("Sending...")
    local body = {}
    for i, text in ipairs(lines) do body[i] = ui.fromDisplay(text) end
    -- Make sure of the connection first: a submission is never sent twice.
    local reply, code, message = call(function(s) return s:folders() end)
    if reply then
      reply, code, message = session:submit({
        to = to.value, subject = ui.fromDisplay(subject.value), body = table.concat(body, "\n"),
        headers = draft.headers, attachments = draft.attachments,
      })
    end
    if reply then
      notice = "Sent."
      return true
    end
    notice = describe(code, message)
    return false
  end

  local function choose(item)
    menuAt = nil
    if item == "s" then
      return send() and "sent" or nil
    elseif item == "a" then
      attachFile(draft)
      changed = true
    elseif item == "r" then
      local removed = table.remove(draft.attachments)
      notice = removed and ("Removed " .. ui.toDisplay(removed.name)) or "No attachments."
    elseif item == "c" then
      if not changed or confirm("Discard this message?") then
        notice = ""
        return "cancel"
      end
    end
  end

  local function typeText(text)
    changed = true
    if focus == 1 then insert(to, text)
    elseif focus == 2 then insert(subject, text)
    else
      text = text:gsub("\r\n", "\n"):gsub("\t", "  ")
      local parts = {}
      for part in (text .. "\n"):gmatch("([^\n]*)\n") do parts[#parts + 1] = part:gsub("%c", "") end
      local rest = lines[line]:sub(column)
      lines[line] = lines[line]:sub(1, column - 1) .. parts[1]
      column = column + #parts[1]
      for i = 2, #parts do
        line = line + 1
        table.insert(lines, line, parts[i])
        column = #parts[i] + 1
      end
      lines[line] = lines[line] .. rest
    end
  end

  local function bodyKey(key, rows, view)
    local at = cursorRow(rows, line, column)
    local x = column - rows[at].from
    local function moveTo(index)
      local row = rows[index]
      line = row.line
      column = math.min(row.from + x, row.last and row.to + 1 or row.to)
    end
    if key == keys.up then
      if at > 1 then moveTo(at - 1) else focus = 2 end
    elseif key == keys.down then
      if at < #rows then moveTo(at + 1) end
    elseif key == keys.pageUp then moveTo(math.max(1, at - view))
    elseif key == keys.pageDown then moveTo(math.min(#rows, at + view))
    elseif key == keys.left then
      if column > 1 then column = column - 1
      elseif line > 1 then
        line = line - 1
        column = #lines[line] + 1
      end
    elseif key == keys.right then
      if column <= #lines[line] then column = column + 1
      elseif line < #lines then line, column = line + 1, 1 end
    elseif key == keys.home then column = 1
    elseif key == keys["end"] then column = #lines[line] + 1
    elseif isEnter(key) then
      changed = true
      table.insert(lines, line + 1, lines[line]:sub(column))
      lines[line] = lines[line]:sub(1, column - 1)
      line, column = line + 1, 1
    elseif key == keys.backspace then
      changed = true
      if column > 1 then
        lines[line] = lines[line]:sub(1, column - 2) .. lines[line]:sub(column)
        column = column - 1
      elseif line > 1 then
        column = #lines[line - 1] + 1
        lines[line - 1] = lines[line - 1] .. table.remove(lines, line)
        line = line - 1
      end
    elseif key == keys.delete then
      changed = true
      if column <= #lines[line] then
        lines[line] = lines[line]:sub(1, column - 1) .. lines[line]:sub(column + 1)
      elseif line < #lines then
        lines[line] = lines[line] .. table.remove(lines, line + 1)
      end
    end
  end

  while true do
    header("New message")
    local x, y = drawField(2, "To: ", to, focus == 1)
    local x2, y2 = drawField(3, "Su: ", subject, focus == 2)
    local names = {}
    for _, item in ipairs(draft.attachments) do names[#names + 1] = ui.toDisplay(item.name) end
    ui.row(4, #names > 0 and ("Att: " .. table.concat(names, ", ")) or ("-"):rep(width), colours.lightGrey)
    local view = height - 5
    local rows = wrapRows(lines, width)
    local at = cursorRow(rows, line, column)
    if at < top then top = at end
    if at >= top + view then top = at - view + 1 end
    for i = 0, view - 1 do
      local row = rows[top + i]
      ui.row(5 + i, row and lines[row.line]:sub(row.from, row.to) or "")
    end
    if menuAt then
      local x0 = 1
      footer("")
      for i, item in ipairs(composeMenu) do
        term.setCursorPos(x0, height)
        -- Black on light, reversed for the choice, which also shows without colour.
        term.setBackgroundColour(i == menuAt and colours.black or ui.colour(colours.lightGrey, true))
        term.setTextColour(i == menuAt and colours.white or colours.black)
        term.write(item[2])
        x0 = x0 + #item[2] + 1
      end
      ui.reset()
    else
      footer(notice ~= "" and notice or "Ctrl: send/attach")
      if focus == 1 then placeCursor(x, y)
      elseif focus == 2 then placeCursor(x2, y2)
      else placeCursor(column - rows[at].from + 1, 5 + at - top) end
    end

    local event, a, b, c = os.pullEvent()
    local result
    if event == "key" and (a == keys.leftCtrl or a == keys.rightCtrl) then
      menuAt = not menuAt and 1 or nil
      notice = ""
    elseif menuAt then
      if event == "key" then
        if a == keys.left then menuAt = (menuAt - 2) % #composeMenu + 1
        elseif a == keys.right or a == keys.tab then menuAt = menuAt % #composeMenu + 1
        elseif isEnter(a) then result = choose(composeMenu[menuAt][1])
        end
      elseif event == "char" then
        for _, item in ipairs(composeMenu) do
          if a:lower() == item[1] then result = choose(item[1]) end
        end
      elseif event == "paste" then
        menuAt = nil
        typeText(a)
      elseif event == "mouse_click" and c == height then
        local x0 = 1
        for _, item in ipairs(composeMenu) do
          if b >= x0 and b < x0 + #item[2] then result = choose(item[1]) end
          x0 = x0 + #item[2] + 1
        end
      end
    elseif event == "char" or event == "paste" then
      notice = ""
      typeText(a)
    elseif event == "key" then
      if a == keys.tab then focus = focus % 3 + 1
      elseif focus == 3 then bodyKey(a, rows, view)
      elseif isEnter(a) or a == keys.down then focus = focus + 1
      elseif a == keys.up then focus = math.max(1, focus - 1)
      else
        if a == keys.backspace or a == keys.delete then changed = true end
        editKey(focus == 1 and to or subject, a)
      end
    elseif event == "mouse_click" then
      if c == 2 then focus = 1
      elseif c == 3 then focus = 2
      elseif c >= 5 and c < height then
        focus = 3
        local row = rows[top + c - 5]
        if row then
          line = row.line
          column = math.min(row.from + b - 1, row.last and row.to + 1 or row.to)
        end
      end
    end
    if result then
      term.setCursorBlink(false)
      return result == "sent"
    end
  end
end

---------------------------------------------------------------------------- reading
local function wrap(text, room, out)
  for line in (text .. "\n"):gmatch("([^\n]*)\n") do
    line = ui.toDisplay(line)
    while #line > room do
      local cut = room
      for i = room + 1, math.floor(room / 2), -1 do
        if line:sub(i, i) == " " then
          cut = i
          break
        end
      end
      out[#out + 1] = line:sub(1, cut)
      line = line:sub(cut + 1)
    end
    out[#out + 1] = line
  end
  return out
end

local function when(date)
  local ok, text = pcall(os.date, "!%d %b %H:%M", date)
  return ok and text or "?"
end

local function saveAttachment(message)
  local list = message.attachments or {}
  if #list == 0 then
    notice = "No attachments."
    return
  end
  ---@type integer?
  local index = 1
  if #list > 1 then
    local answer = ask("Which attachment? 1-" .. #list)
    index = tonumber(answer)
    if not index or not list[index] then
      notice = answer and "Attachment not found." or ""
      return
    end
  end
  local item = list[index]
  local data = mail.base64Decode(item.data)
  if not data then
    notice = "Damaged attachment."
    return
  end
  -- The sender's name is only a suggestion, stripped of any path, inside a folder which runs nothing.
  local answer = ask("Save as", "downloads/" .. mail.safeName(item.name))
  if not answer or answer == "" then return end
  local path = shell.resolve(answer)
  if fs.isDir(path) then
    notice = "/" .. path .. " is a directory"
    return
  end
  if fs.isReadOnly(path) then
    notice = "/" .. path .. " is read only"
    return
  end
  if fs.exists(path) and not confirm("Replace /" .. path .. "?") then return end
  local ok = pcall(function()
    local dir = fs.getDir(path)
    if dir ~= "" and not fs.exists(dir) then fs.makeDir(dir) end
    local handle = assert(fs.open(path, "wb"))
    local written, err = pcall(handle.write, data)
    handle.close()
    if not written then error(err, 0) end
  end)
  notice = ok and ("Saved /" .. path) or "Save failed. Check space."
end

local function read(folder, uid)
  status("Loading...")
  local message, code, problem = call(function(s) return s:fetch(folder, uid) end)
  if not message then
    notice = describe(code, problem)
    return
  end
  local top, laidOut, lines = 1, nil, nil
  notice = ""
  while true do
    header(ui.toDisplay(message.subject ~= "" and message.subject or "(no subject)"))
    if laidOut ~= width then
      lines = {}
      wrap("From: " .. message.from, width, lines)
      wrap("To: " .. table.concat(message.to or {}, ", "), width, lines)
      wrap("Date: " .. when(message.date), width, lines)
      wrap("Subject: " .. message.subject, width, lines)
      for i, item in ipairs(message.attachments or {}) do
        wrap(("[%d] %s (%d bytes)"):format(i, item.name, sizeOf(item)), width, lines)
      end
      lines[#lines + 1] = ""
      wrap(message.body or "", width, lines)
      laidOut = width
    end
    local bar = keyBar({ "r:reply", "a:all", "f:forward", "d:delete", "m:move", "u:unread", "s:save", "b:back" }, notice)
    local view = height - 1 - bar
    top = math.max(1, math.min(top, #lines - view + 1))
    for i = 0, view - 1 do ui.row(2 + i, lines[top + i] or "") end

    local event, a = os.pullEvent()
    if event == "key" then
      notice = ""
      if a == keys.up then top = top - 1
      elseif a == keys.down then top = top + 1
      elseif a == keys.pageUp then top = top - view
      elseif a == keys.pageDown then top = top + view
      elseif a == keys.home then top = 1
      elseif a == keys["end"] then top = #lines
      elseif a == keys.backspace or a == keys.left then return
      end
    elseif event == "mouse_scroll" then
      top = top + a * 3
    elseif event == "char" then
      notice = ""
      if a == "b" then return
      elseif a == "r" then compose(mail.reply(message, account.address, false))
      elseif a == "a" then compose(mail.reply(message, account.address, true))
      elseif a == "f" then compose(mail.forward(message))
      elseif a == "s" then saveAttachment(message)
      elseif a == "u" then
        local ok, markCode, markMessage = call(function(s) return s:mark(folder, uid, false) end)
        if not ok then notice = describe(markCode, markMessage) else return end
      elseif a == "d" then
        if folder ~= "trash" or confirm("Delete for good?") then
          local ok, failCode, failMessage = call(function(s) return s:delete(folder, uid) end)
          if ok then
            notice = folder == "trash" and "Deleted." or "Moved to trash."
            return
          end
          notice = describe(failCode, failMessage)
        end
      elseif a == "m" then
        -- Out of the trash, or back into the inbox from sent.
        local target = folder == "inbox" and "trash" or "inbox"
        local ok, failCode, failMessage = call(function(s) return s:move(folder, uid, target) end)
        if ok then
          notice = "Moved to " .. target .. "."
          return
        end
        notice = describe(failCode, failMessage)
      end
    end
  end
end

local function browse(folder)
  local offset, selected = 0, 1
  while true do
    status("Loading...")
    local reply, code, message = call(function(s) return s:list(folder, offset) end)
    if not reply then
      notice = describe(code, message)
      return
    end
    local messages = reply.messages or {}
    if #messages == 0 and offset > 0 then
      offset = 0
    else
      local nameWidth = width >= 40 and 16 or 8
      local rows = {}
      for i, item in ipairs(messages) do
        local who = folder == "sent" and (item.to and item.to[1] or "") or item.from
        who = who:match("^[^@]*") or who
        who = ui.clip(ui.toDisplay(who), nameWidth)
        rows[i] = {
          text = (item.read and " " or "*") .. who .. (" "):rep(nameWidth - #who + 1)
            .. ui.toDisplay(item.subject or ""),
          colour = item.read and colours.lightGrey or colours.white,
        }
      end
      if #rows == 0 then rows[1] = { text = " (no messages)", colour = colours.lightGrey } end
      local action, index = menu(("%s %d/%d"):format(folder, #messages == 0 and 0 or offset + 1, reply.total or 0),
        rows, { "enter:open", "d:delete", "c:write", "r:refresh", "n:next", "p:prev", "b:back" }, { c = "compose", r = "refresh", b = "back", d = "delete",
          n = "next", p = "previous", q = "back" }, selected)
      selected = index
      local item = messages[index]
      if action == "back" then return
      elseif action == "compose" then compose({})
      elseif action == "next" then
        if offset + #messages < reply.total then offset, selected = offset + #messages, 1 end
      elseif action == "previous" then
        offset, selected = math.max(0, offset - 25), 1
      elseif action == "open" and item then
        read(folder, item.uid)
      elseif action == "delete" and item then
        if folder ~= "trash" or confirm("Delete for good?") then
          local ok, failCode, failMessage = call(function(s) return s:delete(folder, item.uid) end)
          notice = ok and (folder == "trash" and "Deleted." or "Moved to trash.") or describe(failCode, failMessage)
        end
      end
    end
  end
end

local function mailboxes()
  local selected = 1
  while session do
    status("Loading...")
    local reply, code, message = call(function(s) return s:folders() end)
    if not reply then
      notice = describe(code, message)
      return
    end
    local rows = {}
    for i, folder in ipairs(reply.folders or {}) do
      local label = folder.name:sub(1, 1):upper() .. folder.name:sub(2)
      rows[i] = { text = ("%-6s %3d%s"):format(label, folder.total,
        folder.unread > 0 and (" (" .. folder.unread .. " new)") or "") }
    end
    local folderCount = #rows
    rows[#rows + 1] = { text = "Write a message" }
    rows[#rows + 1] = { text = "Refresh" }
    rows[#rows + 1] = { text = "Log out" }
    rows[#rows + 1] = { text = "Quit" }
    rows[#rows + 1] = { text = ("Using %d of %d KiB"):format(math.ceil((reply.used or 0) / 1024),
      math.floor((reply.quota or 0) / 1024)), colour = colours.lightGrey }
    local action, index = menu(account.address, rows, { "enter:open", "c:write", "r:refresh", "q:quit" },
      { c = "compose", r = "refresh", q = "quit" }, selected)
    selected = index
    if action == "open" then
      if index <= folderCount then browse(reply.folders[index].name)
      elseif index == folderCount + 1 then action = "compose"
      elseif index == folderCount + 3 then action = "logout"
      elseif index == folderCount + 4 then action = "quit"
      end
    end
    if action == "compose" then compose({})
    elseif action == "quit" then
      running = false
      return
    elseif action == "logout" then
      disconnect()
      secret, account.login = nil, nil
      mail.saveAccount(account)
      notice = "Logged out."
      return
    end
  end
end

---------------------------------------------------------------------------- logging in
local function loginScreen()
  local address = field(account.address)
  local password = field("", true)
  local server = field(account.server)
  local remember = true
  local focus = account.address and 2 or 1
  local fields = { address, password, server }
  while true do
    header("Mail: log in")
    blank(2, height - 1)
    local cursors = {}
    cursors[1] = { drawField(3, "Address: ", address, focus == 1) }
    cursors[2] = { drawField(5, "Password: ", password, focus == 2) }
    cursors[3] = { drawField(7, "Server: ", server, focus == 3) }
    ui.row(8, " (empty: from MX)", colours.lightGrey)
    ui.row(10, "[" .. (remember and "x" or " ") .. "] stay logged in", focus == 4 and colours.yellow)
    ui.row(12, "< Log in >", focus == 5 and colours.yellow)
    ui.row(13, "< Quit >", focus == 6 and colours.yellow)
    footer(notice ~= "" and notice or "tab/arrows, enter")
    -- A long error gets the rows above the footer as well.
    if #notice > width then
      local wrapped = wrap(notice, width, {})
      for i = 1, math.min(#wrapped, 3) do ui.row(height - math.min(#wrapped, 3) + i, wrapped[i], colours.red) end
    end
    if focus <= 3 then placeCursor(cursors[focus][1], cursors[focus][2]) else term.setCursorBlink(false) end

    local event, a, _, y = os.pullEvent()
    local submit = false
    if event == "char" or event == "paste" then
      if focus <= 3 then insert(fields[focus], a)
      elseif focus == 4 and a == " " then remember = not remember end
    elseif event == "mouse_click" then
      local row = ({ [3] = 1, [5] = 2, [7] = 3, [10] = 4, [12] = 5, [13] = 6 })[y]
      if row then focus = row end
      if row == 4 then remember = not remember
      elseif row == 5 then submit = true
      elseif row == 6 then
        running = false
        return
      end
    elseif event == "key" then
      if a == keys.tab or a == keys.down then focus = focus % 6 + 1
      elseif a == keys.up then focus = (focus - 2) % 6 + 1
      elseif isEnter(a) then
        if focus == 4 then remember = not remember
        elseif focus == 6 then
          running = false
          return
        elseif focus == 2 or focus == 5 then submit = true
        else focus = focus + 1 end
      elseif focus <= 3 then
        editKey(fields[focus], a)
      end
    end

    if submit then
      local full = mail.parseAddress(ui.fromDisplay(address.value))
      if not full then
        notice, focus = "Use name@domain", 1
      else
        account.address = full
        account.server = server.value ~= "" and server.value or nil
        notice = ""
        local ok, code, message = connect(ui.fromDisplay(password.value))
        if ok then
          account.login = remember and secret or nil
          if not mail.saveAccount(account) then notice = "Disk full. Login not saved" end
          return
        end
        notice, password.value, password.cursor, focus = describe(code, message), "", 1, 2
      end
    end
  end
end

---------------------------------------------------------------------------- main
if argv[1] then
  local full = mail.parseAddress(argv[1])
  if not full then
    ui.fail(argv[1] .. " is not an address", "invalid", "Use name@domain.craft")
    return
  end
  if full ~= account.address then account = { address = full } end
end
if flags.server then account.server = flags.server end

local ok, err = pcall(function()
  if account.address and account.login then
    local connected, code, message = connect(account.login)
    if not connected then
      notice = describe(code, message)
      if code == "denied" then account.login = nil end
    end
  end
  while running do
    if session then mailboxes() else loginScreen() end
    -- A lost server returns to the login screen with the reason.
    if running and session and notice ~= "" then disconnect() end
  end
end)

disconnect()
term.setCursorBlink(false)
ui.clear()
if not ok and err ~= "Terminated" then ui.fail(tostring(err), nil, "Run 'mailbox' again.") end
