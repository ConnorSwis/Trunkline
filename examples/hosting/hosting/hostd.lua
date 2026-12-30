-- Trunkline: rented web space (docs/SHARING.md): name.<domain> for each customer, or a domain of their own.
-- The accounts, space, pages and domains are trunkline.tenants; this adds a control panel and the customer's
-- commands. It takes no payment: a program of your own can sell time with host:extend. A host which had a price
-- keeps serving those who have paid, without end, and takes nobody new while the price stays set.
local http = require("trunkline.http")
local store = require("trunkline.store")
local web = require("trunkline.web")
local limit = require("trunkline.limit")
local layout = require("trunkline.layout")
local tenants = require("hosting.tenants")

local hostd = {}

hostd.CONFIG, hostd.DIR = "/etc/hostd.cfg", "/srv/hostd"
hostd.DEFAULTS = { quota = 24576, maxCustomers = 20, price = 0, days = 30, open = true }
hostd.MAX_FILE, hostd.MAX_FILES, hostd.FILE_COST = tenants.MAX_FILE, tenants.MAX_FILES, tenants.FILE_COST
hostd.MAX_ENTRIES, hostd.MAX_TEXT, hostd.RESERVE = tenants.MAX_ENTRIES, tenants.MAX_TEXT, tenants.RESERVE
hostd.validName, hostd.validPath = tenants.validName, tenants.validPath

local function now() return os.epoch("utc") end

function hostd.config()
  local config, code, message = store.readTable(hostd.CONFIG, {})
  if not config then return nil, code, message end
  for key, value in pairs(hostd.DEFAULTS) do
    if config[key] == nil then config[key] = value end
  end
  return config
end

-- Everything tenants has, with a storefront on top.
local Host = setmetatable({}, { __index = tenants.Host })
Host.__index = Host

function hostd.open(config, dir)
  local host = setmetatable(tenants.open(config, dir or hostd.DIR), Host)
  host.certificateTries = limit.new(10, 60)
  return host
end

local e = http.escapeHtml
local say = tenants.say

---------------------------------------------------------------------------- the control panel
local function tokenField(session) return '<input type="hidden" name="_token" value="' .. e(session.token) .. '">' end

-- A button which posts one value.
local function button(session, action, field, value, label)
  return '<form method="post" action="' .. action .. '">' .. tokenField(session) .. '<input type="hidden" name="'
    .. field .. '" value="' .. e(value) .. '"><input type="submit" value="' .. e(label) .. '"></form>'
end

local function credentials(action, label)
  return '<form method="post" action="' .. action .. '"><p>Name <input name="name"></p>'
    .. '<p>Password <input type="password" name="password"></p><input type="submit" value="' .. label .. '"></form>'
end

function Host:api(request, response)
  local form = request.form
  response:setHeader("Content-Type", "text/plain; charset=utf-8")
  local function refuse(status, message)
    response.status = status
    response:write(message, "\n")
  end
  local name = tostring(form.name or ""):lower()
  if self.users:exists(name) or not self.accounts.members then
    local ok, _, message = self.users:check(name, form.password)
    if not ok then return refuse(403, message) end
  else
    local person, why = self.accounts:check(name, form.password, request.remoteAddress)
    if not person then return refuse(403, why) end
    name = self:owned(person.name, person.since, person.uid)
    if not name then return refuse(403, "You have no site here. Sign in on the web first.") end
  end
  if form.action == "ls" then
    local files, used = self:files(name)
    for _, file in ipairs(files) do response:write(file.path, " ", file.size, "\n") end
    response:write("used ", used, " of ", (self:info(name) or {}).quota or self.config.quota, "\n")
  elseif form.action == "get" then
    local content = self:read(name, form.path)
    if not content then return refuse(404, "no such file") end
    response:write(content)
  elseif form.action == "domains" then
    for _, each in ipairs(self:domains(name)) do response:write(each.domain, " ", each.state, "\n") end
  elseif form.action == "domain" then
    local pub, _, problem = self:domainRequest(name, form.domain)
    if not pub then return refuse(400, problem) end
    response:write("ok\n")
  elseif form.action == "undomain" then
    local done, _, problem = self:domainRemove(name, form.domain)
    if not done then return refuse(400, problem) end
    response:write("ok\n")
  elseif form.action == "put" or form.action == "rm" then
    local done, _, problem
    if form.action == "put" then
      done, _, problem = self:put(name, form.path, form.content or "")
    else
      done, _, problem = self:delete(name, form.path)
    end
    if not done then return refuse(400, problem) end
    response:write("ok\n")
  else
    refuse(400, "unknown action")
  end
end

-- What the owner of a domain reads and sends with 'cert sign'. No account: the certificate is the proof, and
-- only one signed by the domain's own key for a key this host made is taken.
function Host:_signing(request, response)
  response:setHeader("Content-Type", "text/plain; charset=utf-8")
  if request.path == "/domain-requests" then
    for _, each in ipairs(self:domainRequests(request.query.domain)) do
      response:write(each.tenant, " ", each.pub, "\n")
    end
    return
  end
  if not self.certificateTries:take(tostring(request.remoteAddress)) then
    response.status = 429
    return response:write("Wait a minute.\n")
  end
  local form = request.form
  local done, _, message = self:domainInstall(tostring(form.tenant or ""), form.domain, form.cert)
  if not done then
    response.status = 400
    return response:write(tostring(message), "\n")
  end
  response:write("ok\n")
end

-- The customer's own domains, on their page.
function Host:_domainSection(session, name)
  local out = { "<h3>Your own domain</h3>" }
  for _, each in ipairs(self:domains(name)) do
    if each.state == "on" then
      out[#out + 1] = "<p>" .. e(each.domain) .. ": open</p>"
      if (each.expires or 0) - now() < 10 * 86400000 then
        out[#out + 1] = "<p><b>Its padlock ends soon. The owner of the domain must run: cert sign "
          .. e(each.domain) .. " " .. e(self.config.domain) .. "</b></p>"
      end
    else
      out[#out + 1] = "<p>" .. e(each.domain) .. ": waiting. The owner of the domain runs: cert sign "
        .. e(each.domain) .. " " .. e(self.config.domain) .. "</p>"
    end
    out[#out + 1] = button(session, "/undomain", "domain", each.domain, "Remove " .. each.domain)
  end
  out[#out + 1] = '<form method="post" action="/domain">' .. tokenField(session)
    .. '<p>Domain <input name="domain"></p><input type="submit" value="Add"></form>'
  return table.concat(out)
end

function Host:panel(request, response)
  local path, form, domain = request.path, request.form, self.config.domain
  local posted = request.method == "POST"
  if not request.secure then
    return say(response, 403, "Padlock needed", "Use https://www." .. domain)
  end
  if path == "/api" and posted then return self:api(request, response) end
  if path == "/domain-requests" and not posted or path == "/domain-cert" and posted then
    return self:_signing(request, response)
  end
  local sessions = web.sessions({ name = "hostsid" })
  local session = sessions:get(request, response)
  local accounts = self.accounts
  -- Signed in with a domain's account: still a member, and still allowed to be from elsewhere?
  local who = session.data.id
  if who and (session.data.tag and not accounts:person(who, session.data.tag, session.data.uid) or session.data.foreign
      and not accounts.with) then
    session.data.id, session.data.name, who = nil, nil, nil
  end
  local function page(title, ...)
    response:write(layout.top(title, "Web space"), layout.note(session.data.note))
    session.data.note = nil
    response:write(...)
    response:write(layout.bottom(request.host, nil, session.data.name or session.data.id))
  end
  local function back(note, where)
    session.data.note = note
    response:redirect(where or "/")
  end
  ---@type string?
  local name = session.data.name
  -- A password sign-in was for the account of that moment: removed, or opened again by somebody else, it is over.
  if not who and name and (not self.users:exists(name) or self:uid(name) ~= session.data.uid) then
    name, session.data.name, session.data.uid = nil, nil, nil
  end
  local found = name and self:info(name)
  if name and (not found or not tenants.theirs(found, who, session.data.since, session.data.uid)) then
    name, session.data.name = nil, nil
  end
  local function enter(identity, tag, foreign, since, uid)
    sessions:renew(session, request, response)
    session.data.id, session.data.tag, session.data.foreign, session.data.since = identity, tag, foreign, since
    session.data.uid = uid
    session.data.name = self:owned(identity, since, uid)
    return back()
  end

  if path == "/signin/go" and accounts.with then return response:redirect(accounts:go(session)) end
  if path == "/signin/return" and accounts.with then
    local identity, since = accounts:accept(session, request.query.signin)
    if not identity then return back("That sign-in did not work.") end
    return enter(identity, nil, true, since)
  end

  if posted and path == "/signout" then
    if not web.checkToken(session, request) then return back("That form was old. Try again.") end
    sessions:destroy(request, response)
    return response:redirect("/")
  end
  if posted and (path == "/signin" or path == "/signup") then
    local typed = tostring(form.name or ""):lower()
    local ok, _, message
    if path == "/signup" then
      if not self.signups:take(tostring(request.remoteAddress)) then return back("Too many new accounts. Try later.") end
      ok, _, message = self:signup(typed, form.password)
    elseif accounts.members and not self.users:exists(typed) then
      local person, why = accounts:check(typed, form.password, request.remoteAddress)
      if not person then return back(why) end
      return enter(person.name, person.tag, nil, person.since, person.uid)
    else
      ok, _, message = self.users:check(typed, form.password)
    end
    if not ok then return back(message) end
    sessions:renew(session, request, response)
    session.data.name, session.data.id, session.data.since, session.data.uid = typed, nil, nil, self:uid(typed)
    return back()
  end
  if not name then
    if who then
      if posted and path == "/claim" then
        if not web.checkToken(session, request) then return back("That form was old. Try again.") end
        local wanted = tostring(form.name or ""):lower()
        if not self.signups:take(tostring(request.remoteAddress)) then return back("Too many new sites. Try later.") end
        local ok, _, message = self:claimName(wanted, who, session.data.uid)
        if not ok then return back(message) end
        session.data.name = wanted
        return back()
      end
      return page("Name your site", "<p>Your site will be at name.", e(domain), ".</p>",
        '<form method="post" action="/claim">', tokenField(session), '<p>Name <input name="name" value="',
        e(who:match("^[^@]+")), '"></p><input type="submit" value="Create"></form>',
        button(session, "/signout", "bye", "1", "Sign out"))
    end
    return page("Web space", "<p>Your own site at name.", e(domain), ".</p>",
      "<h2>Sign in</h2>", credentials("/signin", "Sign in"), accounts:link(),
      self.config.open and ("<h2>New site</h2>" .. credentials("/signup", "Create")) or "")
  end
  if posted and not web.checkToken(session, request) then return back("That form was old. Try again.") end
  local info = self:info(name)

  if posted then
    if path == "/save" then
      local content = tostring(form.content or ""):gsub("\r\n", "\n")
      local ok, _, message = self:put(name, form.path, content)
      return back(ok and ("Saved " .. form.path) or message, not ok and "/" or nil)
    elseif path == "/delete" then
      local ok, _, message = self:delete(name, form.path)
      return back(ok and "Deleted." or message)
    elseif path == "/unsign" or path == "/unmail" then
      local list = path == "/unsign" and info.guestbook or info.messages
      local i = tonumber(form.i)
      if list and i and list[i] then
        table.remove(list, i)
        self:saveInfo(name, info)
      end
      return back("Removed.")
    elseif path == "/domain" then
      local pub, _, message = self:domainRequest(name, form.domain)
      return back(pub and "Added. Now its owner signs for it." or message)
    elseif path == "/undomain" then
      local ok, _, message = self:domainRemove(name, form.domain)
      return back(ok and "Removed." or message)
    end
    return say(response, 404, "Not found", "No such action.")
  end

  if path == "/edit" then
    local file = tostring(request.query.f or "")
    local content = hostd.validPath(file) and self:read(name, file) or ""
    return page("Edit", '<form method="post" action="/save">', tokenField(session),
      '<p>File <input name="path" value="', e(file), '"></p><textarea name="content" rows="10">', e(content),
      '</textarea><p><input type="submit" value="Save"></p></form>',
      "<p>Add {{counter}}, {{guestbook}} or {{contact}} to your page.</p>",
      '<p><a href="/">Back</a></p>')
  end
  if path ~= "/" then return say(response, 404, "Not found", "No such page.") end

  local files, used = self:files(name)
  local out = { '<p><a href="https://', e(name .. "." .. domain), '/">', e(name .. "." .. domain), "</a></p>" }
  local function add(...)
    for i = 1, select("#", ...) do out[#out + 1] = tostring((select(i, ...))) end
  end
  if info.suspended then
    add("<p>Site suspended by the host.</p>")
  end
  add("<p>Space: ", used, " of ", info.quota or self.config.quota, " bytes</p><h3>Files</h3>")
  for _, file in ipairs(files) do
    add('<p><a href="/edit?f=', e(http.urlencode(file.path)), '">', e(file.path), "</a> ", file.size, "</p>",
      button(session, "/delete", "path", file.path, "Delete " .. file.path))
  end
  add('<p><a href="/edit">New file</a></p>')
  for _, list in ipairs({ { "messages", "Messages", "/unmail" }, { "guestbook", "Guestbook", "/unsign" } }) do
    local entries = info[list[1]] or {}
    if #entries > 0 then
      add("<h3>", list[2], "</h3>")
      for i = #entries, math.max(1, #entries - 9), -1 do
        add("<p><b>", e(entries[i].who), "</b>: ", e(entries[i].text), "</p>",
          button(session, list[3], "i", tostring(i), "Remove"))
      end
    end
  end
  if not info.suspended then add(self:_domainSection(session, name)) end
  add(button(session, "/signout", "bye", "1", "Sign out"))
  page("Your site", table.concat(out))
end

--- The one handler of the web server.
function Host:handle(request, response)
  local domain, host = self.config.domain, request.host or ""
  if host == domain and not request.secure then
    return response:redirect("https://www." .. domain .. "/", 301)
  end
  if host == "www." .. domain or host == domain then return self:panel(request, response) end
  local name = host:sub(-#domain - 1) == "." .. domain and host:sub(1, -#domain - 2)
  if name and hostd.validName(name) then return self:site(name, request, response) end
  local tenant = self:tenantFor(host)
  if tenant then return self:site(tenant, request, response) end
  say(response, 404, "No site here", "Try https://www." .. domain)
end

---------------------------------------------------------------------------- the customer's side
--- Ask a host to list, fetch, store or delete files. fields: name, password, action, path, content.
function hostd.call(provider, fields)
  local response, code, message = http.request({ url = "https://www." .. provider .. "/api", method = "POST",
    body = http.buildQuery(fields), redirects = 0, timeout = 20,
    headers = { ["Content-Type"] = "application/x-www-form-urlencoded" } })
  if not response then return nil, code, message end
  if response.status ~= 200 then
    return nil, "denied", (response.body:gsub("<.->", " "):gsub("%s+$", ""):sub(1, 200))
  end
  return response.body
end

return hostd
