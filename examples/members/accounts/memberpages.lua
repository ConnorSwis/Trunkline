-- Trunkline: the pages of the members application: invitations, "Sign in with" and the own account.
-- Mounted by members.mount() into a secure webd site, or served by membersd itself.
local members = require("accounts.members")
local http = require("trunkline.http")
local web = require("trunkline.web")
local limit = require("trunkline.limit")
local json = require("trunkline.json")
local setup = require("accounts.setup")
local layout = require("trunkline.layout")
local verify = require("trunkline.verify")

local e = http.escapeHtml
local pages = {}
-- Who can make this computer send: by address after a password, and for confirming by account, by address and all
-- together, so that new accounts cannot use up the codes of every other program here.
local signInSends = limit.new(10, 3600)
local confirmByAccount, confirmByAddress = limit.new(4, 3600), limit.new(6, 3600)
local confirmAll = limit.new(20, 3600)
local STEP_SECONDS = 600 -- after this the password is asked for again

local here -- the host of the request being answered, for the links at the foot

local function page(response, title, ...)
  response:write("<html><head></head><body>", layout.top(title, "Members"))
  response:write(...)
  response:write(layout.bottom(here), "</body></html>")
end

local function note(text) return layout.note(text) end

local function form(spec, session, values)
  return web.form(spec, session.token, values)
end

local function hidden(action, html)
  return (html:gsub(">", '><input type="hidden" name="do" value="' .. action .. '">', 1))
end

-- The members kept here, or an error page. Sign-in is only ever asked for over https.
local function open(request, response)
  here = request.host
  local config = members.loadConfig()
  if not config then
    response.status = 503
    page(response, "Not set up", "<p>Member accounts are disabled here.</p>")
    return nil
  end
  if not request.secure then
    response:redirect("https://" .. config.host .. request.path)
    return nil
  end
  local site = members.site()
  return config, site
end

local function posted(request, response, session)
  if request.method ~= "POST" then return false end
  if web.checkToken(session, request) then return true end
  response.status = 403
  return false
end

---------------------------------------------------------------------------- codes (trunkline.verify)
local WRONG = {
  invalid = "A code is 6 digits.", denied = "That code is wrong.",
  expired = "That code has run out. Send a new one.", not_found = "That code has run out. Send a new one.",
  used_up = "Too many wrong tries. Send a new one.",
}

local function sendCode(config, target, by, signIn)
  return verify.start(target, { name = config.domain:sub(1, 40), by = by, signIn = signIn })
end

-- Why no code left this computer, and what the owner does about it. by: "mail" or "phone".
local function cannotSend(config, by, why, message)
  if why == "rate_limited" then return "Please wait: " .. tostring(message) .. "." end
  local remedy
  if by == "mail" then
    remedy = why == "not_found" and "run 'mail login' on the accounts computer."
  elseif why == "not_found" then
    remedy = "run 'phone signup' on the accounts computer."
  else
    remedy = "check the phone company of " .. config.domain .. "."
  end
  return "No code could be sent. " .. (remedy and ("Owner: " .. remedy) or "Try again later, or tell the owner.")
end

local function signInCode(config, request, target, by)
  if not signInSends:take(tostring(request.remoteAddress)) then return nil, "rate_limited", "try again later" end
  return sendCode(config, target, by, true)
end

local function confirmCode(config, request, account, target, by)
  if not (confirmByAccount:take(account) and confirmByAddress:take(tostring(request.remoteAddress))
      and confirmAll:take("all")) then
    return nil, "rate_limited", "try again later"
  end
  return sendCode(config, target, by)
end

-- Note the new request of a code sent again in the session.
local function again(config, pending, id, why, message)
  if not id then return cannotSend(config, pending.by, why, message) end
  pending.id = id
  return "A new code is on its way."
end

-- The one whose password was given, unchanged since and not too long ago, or nil.
local function stepPerson(site, step)
  if os.epoch("utc") - (step.at or 0) > STEP_SECONDS * 1000 then return nil end
  local found = site:active(step.name)
  if found and found.uid == step.uid and found.tag == step.tag then return found end
end

local function postForm(path, session, what, inner)
  return '<form method="post" action="' .. path .. '"><input type="hidden" name="_token" value="' .. e(session.token)
    .. '"><input type="hidden" name="do" value="' .. what .. '">' .. inner .. "</form>"
end

-- The page with the code box. It has no links at the foot, so that it fits a screen without scrolling.
local function codePage(response, session, path, pending, message)
  response:write("<html><head></head><body><title>Enter your code</title><center><h1>Enter your code</h1>",
    "<p>Sent to your ", pending.by == "mail" and "mail" or "phone", ".</p>", note(message),
    postForm(path, session, "code", '<p><input type="text" name="code" size="12" maxlength="8" '
      .. 'placeholder="6 digits"></p><input type="submit" value="Confirm">'),
    postForm(path, session, "again", '<input type="submit" value="Send again">'),
    postForm(path, session, "cancel", '<input type="submit" value="Cancel">'),
    "</center></body></html>")
end

-- After the right password, when the owner asks for a code too. Returns a message when none can be sent.
local function secondStep(config, request, session, person)
  local by = config.secondStep
  local target = members.target(person, config.domain, by)
  if not target then
    -- Somebody without the one gets it the other way.
    by = by == "mail" and "phone" or "mail"
    target = members.target(person, config.domain, by)
  end
  if not target then return "This account has nowhere to get a code. Ask the owner." end
  local id, why, message = signInCode(config, request, target, by)
  local old = session.data.step
  if id then
    session.data.step = { name = person.name, uid = person.uid, tag = person.tag, by = by, target = target, id = id,
      at = os.epoch("utc") }
  elseif why == "rate_limited" and old and old.name == person.name and old.tag == person.tag
      and old.target == target then
    old.at = os.epoch("utc") -- the password was given again
  else
    session.data.step = nil
    return cannotSend(config, by, why, message)
  end
end

---------------------------------------------------------------------------- sign in
local signInSpec = { submit = "Sign in", fields = {
  { name = "name", label = "Name" },
  { name = "password", label = "Password", type = "password" },
} }

local function question(request)
  local dns = require("trunkline.dns")
  local site, nonce, back = request.query.site, request.query.nonce, request.query.back
  if not site then return nil end
  local host = type(site) == "string" and dns.parseName(site)
  if not host or not host:find(".", 1, true) or type(nonce) ~= "string" or #nonce < 16 or #nonce > 64
      or not nonce:match("^%x+$") or not members.validBack(back) then
    return false
  end
  return { site = host, nonce = nonce, back = back }
end

local function grant(config, response, asked, name)
  local secure = require("trunkline.secure")
  local cert = secure.loadCert(config.host)
  local person = members.open(config):get(name)
  local token = cert and secure.sign(cert, "login", { iss = config.host, sub = name .. "@" .. config.domain,
    aud = asked.site, nonce = asked.nonce, since = person and person.created,
    uid = person and person.uid }, 60)
  if not token then
    response.status = 500
    return page(response, "Sorry", "<p>Signing failed. Contact the server owner.</p>")
  end
  response:redirect("https://" .. asked.site .. asked.back .. (asked.back:find("?", 1, true) and "&" or "?")
    .. "signin=" .. http.urlencode(token))
end

function pages.signin(request, response)
  local config, site = open(request, response)
  if not config then return end
  local person, session = site:user(request, response)
  if person and person.foreign then person = nil end
  local asked = question(request)
  if asked == false then
    response.status = 400
    return page(response, "Sign in", "<p>Invalid sign-in link. Go back and try again.</p>")
  end
  if asked then session.data.ask = asked end
  local message
  local name = tostring(request.form.name or ""):lower()
  if posted(request, response, session) then
    local action = request.form["do"]
    if action == "login" then
      local found, _, why = site.db:check(name, request.form.password, request.remoteAddress)
      if found and config.secondStep ~= "off" then
        message = secondStep(config, request, session, found)
      elseif found then
        local ask = session.data.ask
        session = site:signIn(request, response, found)
        session.data.ask, person = ask, found --[[@as accounts.members.WebPerson]]
      else
        message = why
      end
    elseif action == "code" and session.data.step then
      local step = session.data.step
      local ok, result = verify.check(step.id, request.form.code)
      if not ok then
        message = WRONG[result] or "That could not be checked. Try again."
      else
        session.data.step = nil
        local found = result == step.target and stepPerson(site, step)
        if found then
          local ask = session.data.ask
          session = site:signIn(request, response, found)
          session.data.ask, person = ask, found --[[@as accounts.members.WebPerson]]
        else
          message = "Sign in again."
        end
      end
    elseif action == "again" and session.data.step then
      local step = session.data.step
      if stepPerson(site, step) then
        message = again(config, step, signInCode(config, request, step.target, step.by))
      else
        session.data.step = nil
        message = "Sign in again."
      end
    elseif action == "cancel" then
      session.data.step = nil
    elseif action == "agree" and person and session.data.ask then
      local ask = session.data.ask
      session.data.ask = nil
      if request.form.no then
        return page(response, "Not signed in", "<p>No details shared with " .. e(ask.site) .. ".</p>")
      end
      return grant(config, response, ask, person.name)
    end
  end
  if session.data.step and not person and not stepPerson(site, session.data.step) then
    session.data.step = nil
    message = message or "Sign in again."
  end
  if session.data.step and not person then
    return codePage(response, session, "/signin", session.data.step, message)
  end
  if person then
    session.data.step = nil
    local ask = session.data.ask
    if ask then
      return page(response, "Sign in with " .. config.domain,
        "<p>Sign in to <b>" .. e(ask.site) .. "</b> as " .. e(person.name) .. "@" .. e(config.domain) .. "?</p>",
        "<p>The site sees your name. Your password stays private.</p>",
        hidden("agree", '<form method="post" action="/signin">'),
        '<input type="hidden" name="_token" value="', e(session.token), '">',
        '<input type="submit" name="yes" value="Yes"> <input type="submit" name="no" value="No"></form>')
    end
    return page(response, "Signed in", "<p>Hello " .. e(person.display) .. ".</p>",
      '<p><a href="/account">Your account</a></p>')
  end
  page(response, "Sign in to " .. config.domain, note(message), hidden("login", form(signInSpec, session, { name = name })),
    config.open and '<p><a href="/join">Make an account</a></p>' or "")
end

---------------------------------------------------------------------------- invitations
function pages.join(request, response)
  local config, site = open(request, response)
  if not config then return end
  local _, session = site:user(request, response)
  local text = members.cleanCode(request.form.code or request.query.code or "")
  local entry, why, message
  if text ~= "" then
    entry, why, message = site.db:invitation(text, request.remoteAddress)
    if entry then message = nil end
  end
  if not entry and not config.open then
    return page(response, "Join " .. config.domain, note(message),
      '<p>Type the code of your invitation.</p><form method="get" action="/join">',
      '<input name="code"> <input type="submit" value="Go"></form>')
  end
  if posted(request, response, session) then
    local f = request.form
    local person
    if f.password ~= f.again then
      message = "The passwords differ."
    elseif entry then
      person, why, message = site.db:accept(text, f.name, f.password, request.remoteAddress, f.display)
    else
      person, why, message = site.db:signup(f.name, f.password, request.remoteAddress, f.display)
    end
    if person then
      local signed = site:signIn(request, response, person)
      return page(response, "Welcome", "<p>You are <b>" .. e(person.name) .. "@" .. e(config.domain) .. "</b>.</p>",
        person.services.mail and "<p>Use this address for mail.</p>" or "",
        person.number and ("<p>Your phone number: " .. e(person.number) .. "</p>") or "",
        "<p>Use the same password for all services.</p>", '<p><a href="/account">Your account</a></p>',
        site.db and ('<form method="post" action="/account"><input type="hidden" name="_token" value="'
          .. e(signed.token) .. '"><input type="hidden" name="do" value="setup">'
          .. '<input type="submit" value="Set up my phone"></form>') or "")
    end
  end
  local fields = {}
  if not (entry and entry.name) then fields[#fields + 1] = { name = "name", label = "Name (small letters)" } end
  fields[#fields + 1] = { name = "display", label = "Shown as" }
  fields[#fields + 1] = { name = "password", label = "Password", type = "password" }
  fields[#fields + 1] = { name = "again", label = "Again", type = "password" }
  local html = form({ action = "/join", submit = "Join", fields = fields }, session, request.form)
  if text ~= "" then
    html = html:gsub("</form>$", '<input type="hidden" name="code" value="' .. e(text) .. '"></form>')
  end
  page(response, "Join " .. config.domain, note(message),
    entry and entry.name and ("<p>This invitation is for " .. e(entry.name) .. ".</p>") or "", html)
end

---------------------------------------------------------------------------- the own account
-- The phone's side of "Set up this phone": JSON in, JSON out. The code is the only authority; no cookie counts.
local asking = limit.new(10, 60)
local function exchange(request, response)
  local function reply(status, value)
    response.status = status
    response:setHeader("Content-Type", "application/json")
    response:send(json.encode(value))
  end
  local config = members.loadConfig()
  if not config or request.secure == false then return reply(403, { ok = false, code = "insecure" }) end
  if not asking:take(tostring(request.remoteAddress)) then
    return reply(429, { ok = false, code = "rate_limited" })
  end
  local message = #request.body <= 512 and json.decode(request.body, 512)
  if type(message) ~= "table" or (message.op ~= "look" and message.op ~= "take") then
    return reply(400, { ok = false, code = "invalid" })
  end
  local db = members.open(config)
  local out, why
  if message.op == "look" then
    out, why = setup.look(db, message.code, request.remoteAddress)
  else
    local want = { number = message.number == true }
    out, why = setup.take(db, message.code, want, request.remoteAddress)
  end
  if not out then return reply(403, { ok = false, code = why }) end
  reply(200, out)
end

function pages.account(request, response)
  if request.method == "POST" and type(request.body) == "string" and request.body:sub(1, 1) == "{" then
    return exchange(request, response)
  end
  local config, site = open(request, response)
  if not config then return end
  local person, session = site:user(request, response)
  if not person or person.foreign then return response:redirect("/signin") end
  local message, joining
  if posted(request, response, session) then
    local f, action = request.form, request.form["do"]
    if action == "out" then
      site:signOut(request, response)
      return response:redirect("/signin")
    elseif action == "password" then
      local found, _, why = site.db:check(person.name, f.old, request.remoteAddress)
      if not found then
        message = why
      else
        local changed, _, problem = site.db:setPassword(person.name, f.password, person.name)
        if changed then
          session.data.tag, message = changed.tag, "Password changed."
        else
          message = problem
        end
      end
    elseif action == "setup" and site.db then
      local text, _, problem = setup.code(site.db, person.name)
      joining, message = text, problem
    elseif action == "revoke" and site.db then
      local changed, _, problem = setup.revoke(site.db, person.name, tostring(f.id))
      if changed then
        -- The sign-in tag has changed with it; this visit stays.
        session.data.tag, message = site.db:get(person.name).tag, "Phone removed. It can no longer sign in."
      else
        message = problem
      end
    elseif action == "confirm" and site.db and config.confirm then
      local by = f.by == "phone" and "phone" or "mail"
      local member = site.db:get(person.name)
      local target = member and members.target(member, config.domain, by)
      if target then
        local id, why, problem = confirmCode(config, request, person.name, target, by)
        local old = session.data.confirm
        if id then
          session.data.confirm = { name = person.name, uid = person.uid, by = by, target = target, id = id }
        elseif not (why == "rate_limited" and old and old.target == target and old.uid == person.uid) then
          message = cannotSend(config, by, why, problem)
        end
      end
    elseif action == "code" and site.db and config.confirm and session.data.confirm then
      local pending = session.data.confirm
      local ok, result = verify.check(pending.id, f.code)
      if not ok then
        message = WRONG[result] or "That could not be checked. Try again."
      else
        session.data.confirm = nil
        local done = result == pending.target and pending.uid == person.uid
          and site.db:confirm(person.name, pending.by, pending.target)
        message = done and "Confirmed." or "That could not be confirmed. Try again."
      end
    elseif action == "again" and config.confirm and session.data.confirm then
      local pending = session.data.confirm
      message = again(config, pending, confirmCode(config, request, person.name, pending.target, pending.by))
    elseif action == "cancel" then
      session.data.confirm = nil
    end
  end
  local function button(action, label)
    return '<form method="post" action="/account"><input type="hidden" name="_token" value="' .. e(session.token)
      .. '"><input type="hidden" name="do" value="' .. action .. '"><input type="submit" value="' .. label
      .. '"></form>'
  end
  local phones = {}
  if site.db then
    phones[#phones + 1] = "<h2>Set up a phone</h2>"
    if joining then
      phones[#phones + 1] = '<p><a href="trunkline:join?code=' .. joining .. '">Set up this phone</a></p>'
        .. "<p>Open on your phone. This link works once and expires in 10 minutes.</p>"
    else
      phones[#phones + 1] = button("setup", "Set up my phone")
    end
    for i, device in ipairs(setup.devices(site.db, person.name)) do
      phones[#phones + 1] = "<p>Phone " .. i .. ": number, since "
        .. os.date("!%d %b %H:%M", device.created) .. "</p>"
        .. hidden("revoke", '<form method="post" action="/account">')
        .. '<input type="hidden" name="_token" value="' .. e(session.token) .. '">'
        .. '<input type="hidden" name="id" value="' .. e(device.id) .. '">'
        .. '<input type="submit" value="Remove phone ' .. i .. '"></form>'
    end
  end
  local pending = session.data.confirm
  if pending and config.confirm and site.db then
    if pending.uid == person.uid then
      return codePage(response, session, "/account", pending, message)
    end
    session.data.confirm = nil
  end
  local confirmations = {}
  if config.confirm and site.db then
    local member = site.db:get(person.name)
    for _, by in ipairs({ "mail", "phone" }) do
      local what = by == "mail" and "mail" or "number"
      if member and members.confirmed(member, config.domain, by) then
        confirmations[#confirmations + 1] = "<p>Your " .. what .. " is confirmed.</p>"
      elseif member and members.target(member, config.domain, by) then
        confirmations[#confirmations + 1] = postForm("/account", session, "confirm",
          '<input type="hidden" name="by" value="' .. by .. '"><input type="submit" value="Confirm my ' .. what .. '">')
      end
    end
  end
  page(response, person.name .. "@" .. config.domain, note(message), table.concat(confirmations),
    table.concat(phones),
    "<h2>Password</h2>", hidden("password", form({ action = "/account", submit = "Change", fields = {
      { name = "old", label = "Now", type = "password" }, { name = "password", label = "New", type = "password" },
    } }, session)),
    button("out", "Sign out"))
end

--- app/approve.lua of an older members site.
function pages.approve(_, response)
  response.status = 404
  response:write("Not found")
end

return pages
