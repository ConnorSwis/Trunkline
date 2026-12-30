-- Trunkline: the owner's desk as https pages (docs/DESK.md). Mounted as app/desk.lua of a secure site.
local desk = require("ownerdesk.desk")
local remote = require("ownerdesk.deskremote")
local http = require("trunkline.http")
local web = require("trunkline.web")
local json = require("trunkline.json")
local limit = require("trunkline.limit")
local store = require("trunkline.store")
local layout = require("trunkline.layout")

local e = http.escapeHtml
local pages = {}
local ROWS = 6
local tries = limit.new(8, 60)
local here -- the host of the request being answered, for the links at the foot
local owned = {}

local function sessions() return web.sessions({ name = "dsid", ttl = 900 }) end

local function page(response, title, ...)
  response:write("<html><head></head><body>", layout.top(title, "Owner's desk"))
  response:write(...)
  response:write(layout.bottom(here), "</body></html>")
end

local function home() return '<p><a href="/desk">Desk</a></p>' end

local function hidden(html, name, value)
  return (html:gsub("</form>$", function()
    return '<input type="hidden" name="' .. name .. '" value="' .. e(value) .. '"></form>'
  end))
end

---------------------------------------------------------------------------- who is asking
local function localUsers(config) return web.users(fs.combine(config.data, "users")) end

local function memberSite()
  local members = require("accounts.members")
  local site = members.site()
  if site.db or site.client then return site end
end

local function roleOf(person)
  local found
  for _, role in ipairs(person.roles or {}) do
    if role == "owner" then return "owner" end
    if role == "staff" then found = "staff" end
  end
  return found
end

-- The signed-in owner or staff member, checked on every request, or nil.
local function user(config, session)
  local who = session.data.user
  if not who then return nil end
  if who.local_ then
    local users = localUsers(config)
    if users:exists(who.name) and (not who.uid or users:uid(who.name) == who.uid) then
      return { name = who.name, uid = who.uid, role = "owner", account = "desk:" .. who.name }
    end
  else
    local site = memberSite()
    local person = site and site:active(who.name)
    if person and (not who.tag or person.tag == who.tag) and (not who.uid or person.uid == who.uid)
        and roleOf(person) then
      return { name = who.name, uid = person.uid, role = roleOf(person), member = who.name, account = who.name }
    end
  end
  session.data.user = nil
end

local function signIn(config, request, name, password)
  if not tries:take(tostring(request.remoteAddress)) then return nil, "Too many attempts. Try again in a minute." end
  name = tostring(name or ""):lower()
  local users = localUsers(config)
  if users:exists(name) then
    local ok, _, message = users:check(name, password)
    if not ok then return nil, message end
    return { name = name, local_ = true, uid = users:uid(name) }
  end
  local site = memberSite()
  if not site then return nil, "Wrong name or password." end
  local person, _, message = site:check(name, password, request.remoteAddress)
  if not person then return nil, message or "Wrong name or password." end
  if not roleOf(person) then return nil, "The desk is for owners and staff." end
  return { name = person.name, tag = person.tag, uid = person.uid }
end

---------------------------------------------------------------------------- confirming on the phone
-- One object for each host the desk is opened under; the key of an account's phone is kept in <data>/keys.
local function confirmer(config, host)
  local key = config.data .. " " .. host
  if not owned[key] then
    owned[key] = assert(require("trunkline.confirm").new(fs.combine(config.data, "confirm"), { host = host }))
  end
  return owned[key]
end

local function keys(config) return fs.combine(config.data, "keys") end

-- A key belongs to the person, not to the name: a successor to a name has none.
local function phoneKey(config, who)
  local entry = (store.readTable(keys(config), {}) or {})[who.account]
  if entry and entry.uid == who.uid then return entry.key end
end

local function setKey(config, who, key)
  return store.update(keys(config), function(all)
    all[who.account] = key and { key = key, uid = who.uid } or nil
    return all
  end, {})
end

--- app/approve.lua of an older desk site.
function pages.approve(_, response)
  response.status = 404
  response:write("Not found")
end

--- app/confirm.lua of a desk site: the phone's calls.
function pages.confirm(request, response)
  local config = desk.config()
  if config and confirmer(config, request.host):handle(request, response) then return end
  response.status = 404
  response:write("Not found")
end

---------------------------------------------------------------------------- showing a section
local function actionUrl(id, name, row)
  return "/desk/s/" .. id .. "/" .. name .. (row and ("?row=" .. http.urlencode(row)) or "")
end

local function formFor(id, name, action, session, row)
  local spec = { action = "/desk/s/" .. id .. "/" .. name, submit = action.confirm and ("Yes, " .. (action.label or name):lower())
    or action.label or name, fields = action.fields or {} }
  local html = web.form(spec, session.token)
  if row then html = hidden(html, "row", row) end
  return html
end

local function showSection(open, id, who, request, response, session, note)
  local ctx = { who = who.name, role = who.role, member = who.member }
  local view, _, problem = open:view(id, ctx)
  if not view then
    response.status = 404
    return page(response, "Desk", "<p>" .. e(problem) .. "</p>", home())
  end
  local section = open:get(id, who.role)
  local out = {}
  local function add(...)
    for i = 1, select("#", ...) do out[#out + 1] = select(i, ...) end
  end
  if note then
    -- An https address in the answer can be followed.
    add(layout.note(note))
    local url = note:match("https://[%w%.%-]+/[%w%.%-_/%?=&%%]*")
    if url then add('<p><a href="', e(url), '">Open it</a></p>') end
  end
  if #view.figures > 0 then
    local lines = {}
    for _, figure in ipairs(view.figures) do lines[#lines + 1] = e(figure.label) .. ": <b>" .. e(figure.value) .. "</b>" end
    add("<p>", table.concat(lines, "<br>"), "</p>")
  end
  for _, text in ipairs(view.notes) do add("<p>", e(text), "</p>") end
  for i, list in ipairs(view.lists) do
    if list.title then add("<h2>", e(list.title), "</h2>") end
    local count = math.max(1, math.ceil(#list.rows / ROWS))
    local at = math.max(1, math.min(count, math.floor(tonumber(request.query["p" .. i]) or 1)))
    if #list.rows == 0 and list.empty then add("<p>", e(list.empty), "</p>") end
    for j = (at - 1) * ROWS + 1, math.min(#list.rows, at * ROWS) do
      local row = list.rows[j]
      add("<p><b>", e(row.text), "</b>")
      if row.note then add("<br>", e(row.note)) end
      local links = {}
      for _, name in ipairs(row.actions) do
        links[#links + 1] = '<a href="' .. e(actionUrl(id, name, row.id)) .. '">'
          .. e(section.actions[name].label or name) .. "</a>"
      end
      if #links > 0 then add("<br>", table.concat(links, " | ")) end
      add("</p>")
    end
    if count > 1 then
      add("<p>")
      if at > 1 then add('<a href="?p', i, "=", at - 1, '">Previous</a> ') end
      if at < count then add('<a href="?p', i, "=", at + 1, '">Next</a> ') end
      add("(", at, "/", count, ")</p>")
    end
    -- Something which needs nothing typed is a button right here; a form gets a page of its own.
    for _, name in ipairs(list.actions) do
      local action = section.actions[name]
      if not action.confirm and #(action.fields or {}) == 0 then
        add(formFor(id, name, action, session))
      else
        add('<p><a href="', e(actionUrl(id, name)), '">', e(action.label or name), "</a></p>")
      end
    end
  end
  page(response, section.title, table.concat(out), home())
end

---------------------------------------------------------------------------- doing an action
local function finish(open, session, response, id, name, form, ctx)
  local done, _, problem = open:perform(id, name, form, ctx)
  session.data.flash = done or problem
  return response:redirect("/desk/s/" .. id)
end

-- A row as the section shows it; its id is for the program, not for reading.
local function rowText(open, id, row, ctx)
  local view = open:view(id, ctx)
  for _, list in ipairs(view and view.lists or {}) do
    for _, one in ipairs(list.rows) do
      if one.id == row then return one.text end
    end
  end
  return row
end

-- How a value stands on the phone's sheet: on one line, and a long one visibly cut short.
local function onSheet(value, most)
  local line = tostring(value):gsub("[%z\1-\31\127]", " ")
  local length = utf8.len(line)
  if not length or length <= most then return line end
  return line:sub(1, utf8.offset(line, most - 29) - 1) .. "... [" .. length .. " characters in all]"
end

local function act(open, config, id, name, who, request, response, session)
  local row = request.method == "POST" and request.form.row or request.query.row
  local ctx = { who = who.name, role = who.role, member = who.member, row = row }
  local section, action, problem = open:find(id, name, ctx)
  if not section then
    response.status = 403
    return page(response, "Desk", "<p>" .. e(problem) .. "</p>", home())
  end
  if request.method ~= "POST" then
    return page(response, action.label or name,
      row and ("<p><b>" .. e(rowText(open, id, row, ctx)) .. "</b></p>") or "",
      action.confirm and ("<p>" .. e(action.confirm) .. "</p>") or "",
      formFor(id, name, action, session, row),
      '<p><a href="/desk/s/' .. id .. '">Back</a></p>')
  end
  local values, wrong = desk.values(action, request.form)
  if not values then
    session.data.flash = wrong
    return response:redirect("/desk/s/" .. id)
  end
  if action.confirm and config.approvals then
    -- What the phone will show and sign, the values typed into the fields among it. A password is not written
    -- out. A text which does not fit on the sheet is refused, and then nothing is done.
    local words = { onSheet((action.label or name) .. "?", 60), section.title,
      row and onSheet(rowText(open, id, row, ctx), 120) or nil }
    for _, field in ipairs(action.fields or {}) do
      local value = values[field.name]
      if value ~= nil then
        words[#words + 1] = onSheet(field.label or field.name, 60) .. ": "
          .. (field.type == "password" and "(not shown)" or onSheet(value, 100))
      end
    end
    local key = phoneKey(config, who)
    local asked, code, message = confirmer(config, request.host):ask(table.concat(words, "\n"),
      { key = key, next = "/desk/wait" })
    if not asked then
      session.data.flash = code == "invalid" and "Not done: this does not fit on the phone's sheet (" .. message .. ")."
        or message
      return response:redirect("/desk/s/" .. id)
    end
    session.data.pending = { confirm = asked, enrol = not key or nil, id = id, name = name, values = values, row = row }
    return response:redirect("/desk/wait")
  end
  return finish(open, session, response, id, name, values, ctx)
end

local function wait(open, config, who, request, response, session)
  local pending = session.data.pending
  if not pending then return response:redirect("/desk") end
  local confirms = confirmer(config, request.host)
  local state = confirms:result(pending.confirm)
  if state == "pending" then
    return page(response, "Check your phone",
      '<p><a href="trunkline:confirm?id=' .. pending.confirm .. '">Confirm on this phone</a></p>',
      "<p>On a computer? Open the desk app on your phone and do it there.</p>",
      '<p><a href="trunkline:install">Put the desk on this phone</a></p>',
      '<p><a href="/desk/wait">Check again</a></p>', home())
  end
  session.data.pending = nil
  local proof = state == "yes" and confirms:take(pending.confirm)
  -- Signed by this person's phone: the one stored by now, or the first one.
  local key = proof and phoneKey(config, who)
  if not proof or key and key ~= proof.key or not key and not pending.enrol then
    session.data.flash = "Not done: the phone did not agree."
    return response:redirect("/desk/s/" .. pending.id)
  end
  if not key and not setKey(config, who, proof.key) then
    session.data.flash = "Not done: the disk is full."
    return response:redirect("/desk/s/" .. pending.id)
  end
  return finish(open, session, response, pending.id, pending.name, pending.values,
    { who = who.name, role = who.role, member = who.member, row = pending.row })
end

---------------------------------------------------------------------------- the pages
local function button(session, path, label)
  return '<form method="post" action="' .. path .. '"><input type="hidden" name="_token" value="' .. e(session.token)
    .. '"><input type="submit" value="' .. e(label) .. '"></form>'
end

local function agent(config, request, response)
  if request.method ~= "POST" then
    response.status = 405
    return response:write("{}")
  end
  local reply = remote.handle(config, request.host, json.decode(request.body, 196608), request.remoteAddress)
  response:setHeader("Content-Type", "application/json")
  response:send(json.encode(reply))
end

function pages.handle(request, response)
  here = request.host
  local config, _, broken = desk.config()
  if not config then
    response.status = 503
    return page(response, "Desk", "<p>The desk settings are damaged: " .. e(broken) .. "</p>")
  end
  if not request.secure then
    response.status = 403
    return page(response, "Desk", "<p>Open the desk over HTTPS.</p>",
      '<p><a href="https://' .. e(request.host) .. '/desk">https://' .. e(request.host) .. "/desk</a></p>")
  end
  if request.path == remote.PATH then return agent(config, request, response) end
  if not config.remote then
    response.status = 403
    return page(response, "Desk", "<p>Remote access is off. On the desk computer, run <b>desk on</b>.</p>")
  end
  local path = request.path:gsub("/+$", "")
  local session = sessions():get(request, response)
  local posted = request.method == "POST"
  if posted and not web.checkToken(session, request) then
    response.status = 403
    return page(response, "Desk", "<p>Form expired. Go back and try again.</p>", home())
  end
  local who = user(config, session)

  if not who then
    local message
    if posted and path == "/desk/signin" then
      local found, why = signIn(config, request, request.form.name, request.form.password)
      if found then
        session = sessions():renew(session, request, response)
        session.data.user = found
        return response:redirect("/desk")
      end
      message = why
    end
    return page(response, "Desk", layout.note(message, true),
      "<p>For owners and staff.</p>", web.form({ action = "/desk/signin", submit = "Sign in", fields = {
        { name = "name", label = "Name" }, { name = "password", label = "Password", type = "password" } } },
        session.token))
  end

  local note = not posted and session.data.flash or nil
  if not posted then session.data.flash = nil end
  if path == "/desk/signout" and posted then
    sessions():destroy(request, response)
    return response:redirect("/desk")
  end
  local open = desk.open({ config = config })
  local id, name = path:match("^/desk/s/([%w_%-]+)/([%w_%-]+)$")
  if id then return act(open, config, id, name, who, request, response, session) end
  id = path:match("^/desk/s/([%w_%-]+)$")
  if id then return showSection(open, id, who, request, response, session, note) end
  if path == "/desk/wait" then return wait(open, config, who, request, response, session) end
  if path == "/desk/activity" then
    local lines = {}
    for _, entry in ipairs(desk.history(config, 20)) do
      lines[#lines + 1] = "<p>" .. e(entry.at and os.date("!%d %b %H:%M", entry.at) or "") .. "<br>" .. e(entry.line)
        .. "</p>"
    end
    return page(response, "Activity", #lines > 0 and table.concat(lines) or "<p>Nothing yet.</p>", home())
  end
  if path == "/desk/phone" then
    -- While the phone confirms, a password alone must not put another phone in its place.
    if posted and request.form.forget and not config.approvals then setKey(config, who, nil) end
    local known = phoneKey(config, who) ~= nil
    return page(response, "Your phone",
      known and "<p>Your phone is known. Dangerous actions are confirmed on it.</p>"
        or "<p>No phone yet: the first one which confirms an action is yours.</p>",
      '<p><a href="trunkline:install">Put the desk on this phone</a></p>',
      not known and "" or config.approvals and "<p>Lost it? At the computer: desk approvals off.</p>"
        or hidden(button(session, "/desk/phone", "Forget my phone"), "forget", "1"), home())
  end
  if path == "/desk/computers" and who.role == "owner" then
    local code, message
    if posted and request.form.drop then
      local ok, _, why = remote.drop(config, request.form.drop, who.name)
      message = ok and "Removed." or why
    elseif posted then
      code = remote.code(config, who.name)
    end
    local out = {}
    for cid, computer in pairs(remote.computers(config)) do
      out[#out + 1] = "<p><b>" .. e(computer.name) .. "</b></p>"
        .. hidden(button(session, "/desk/computers", "Remove"), "drop", cid)
    end
    return page(response, "Computers", layout.note(message),
      #out > 0 and table.concat(out) or "<p>No other computers yet.</p>",
      code and ("<p>On the other computer, within 10 minutes:</p><p><b>desk join " .. e(request.host) .. " "
        .. code .. "</b></p>") or button(session, "/desk/computers", "Add a computer"), home())
  end
  if path ~= "/desk" then
    response.status = 404
    return page(response, "Desk", "<p>Page not found.</p>", home())
  end
  local links = {}
  for _, section in ipairs(open:list(who.role)) do
    links[#links + 1] = '<p><a href="/desk/s/' .. section.id .. '">' .. e(section.title) .. "</a></p>"
  end
  if #links == 0 then links[1] = "<p>No services on this computer yet.</p>" end
  page(response, config.title or "Desk", "<p>Hello " .. e(who.name) .. ".</p>", table.concat(links),
    "<h2>This desk</h2>", '<p><a href="/desk/activity">Activity</a></p>', '<p><a href="/desk/phone">Phone</a></p>',
    who.role == "owner" and '<p><a href="/desk/computers">Other computers</a></p>' or "",
    button(session, "/desk/signout", "Sign out"))
end

--- Write app/desk.lua and app/confirm.lua into a site's folder, and the manifest which lets a phone install the
-- desk (confirming needs the installed app).
local PATH = 'package.path = "/pkg/desk/?.lua;/pkg/members/?.lua;/pkg/mail/?.lua;/pkg/print/?.lua;" .. package.path\n'
function pages.mount(root)
  local made = {}
  local function put(path, text, keep)
    if not fs.exists(path) then
      local ok, why, message = store.writeAtomic(path, text)
      if not ok then return nil, why, message end
      made[#made + 1] = "/" .. path
    else
      local there = store.read(path)
      -- What the mod wrote when the desk was a part of it is replaced.
      if there and there:match('^return require%("trunkline%.deskpages"%)%.%a+\n$') then
        local ok, why, message = store.writeAtomic(path, text)
        if not ok then return nil, why, message end
        made[#made + 1] = "/" .. path
      elseif not keep and there ~= text then
        return nil, "exists", "/" .. path .. " is already something else"
      end
    end
    return true
  end
  local ok, why, message = put(fs.combine(root, "app/desk.lua"), PATH .. 'return require("ownerdesk.deskpages").handle\n')
  -- A site with applications of its own keeps them.
  if ok and not fs.exists(fs.combine(root, "app/_site.lua")) then
    ok, why, message = put(fs.combine(root, "app/confirm.lua"), PATH .. 'return require("ownerdesk.deskpages").confirm\n', true)
    if ok and not fs.exists(fs.combine(root, "app/notify.lua"))
        and not fs.exists(fs.combine(root, "trunkline-app.json")) then
      ok, why, message = put(fs.combine(root, ".well-known/trunkline-app.json"),
        '{"manifest":1,"name":"Desk","start":"/desk","permissions":[]}', true)
    end
  end
  if not ok then return nil, why, message end
  return made
end

return pages
