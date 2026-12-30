-- trunkline.content: the files of a site, releases and limited access to edit them (docs/WEB_DEVELOPMENT.md).
-- Only pages, text and pictures: nothing here can write a program. A draft is edited, then published as a
-- numbered release; visitors see the live release. Files are kept once, by their hash, so releases are cheap.
-- Failures return nil, code, message. Codes: denied invalid not_found expired revoked used_up full limit busy
-- rate_limited storage_full quota conflict review.
local http = require("trunkline.http")
local store = require("trunkline.store")
local limit = require("trunkline.limit")

local content = {}

content.EDIT, content.PREVIEW = "/.trunkline/content", "/.trunkline/preview"
content.TYPES = { html = "text/html; charset=utf-8", txt = "text/plain; charset=utf-8", json = "application/json",
  nfp = "image/nfp", bimg = "image/bimg" }
content.ROLES = { viewer = 1, editor = 2, publisher = 3, owner = 4 }
content.MAX_FILE, content.MAX_FILES = 65536, 64
content.RELEASES, content.QUOTA = 5, 262144
content.MAX_GRANTS, content.MAX_CODES, content.MAX_PREVIEWS = 16, 8, 8
content.CODE_SECONDS, content.PREVIEW_SECONDS, content.VIEW_SECONDS = 600, 600, 1800
content.RESERVE = 40000 -- disk kept free for the computer itself

-- No 0, O, 1 or I: they are read wrongly.
local LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
local PREVIEW_COOKIE, EDIT_COOKIE = "trunkline_preview", "trunkline_edit"
local MAX_VIEWERS = 64

local function crypto() return _G.trunkline.crypto end
local function now() return os.epoch("utc") end
local function random(n) return crypto().toHex(crypto().randomBytes(n)) end
local function hash(text) return crypto().toHex(crypto().sha256(text)) end

local function clean(text, max)
  return (tostring(text or ""):gsub("[%z\1-\31\127]", " "):match("^%s*(.-)%s*$"):sub(1, max))
end

local function count(map)
  local n = 0
  for _ in pairs(map) do n = n + 1 end
  return n
end

--- A file of a site: at most one folder, known kinds only, nothing hidden and no code.
function content.validPath(path)
  if type(path) ~= "string" or #path > 64 then return false end
  local folder, file = path:match("^([^/]+)/([^/]+)$")
  if not folder then file = path end
  if folder and (folder == "app" or not folder:match("^[a-z0-9][a-z0-9_%-]*$")) then return false end
  local base, extension = file:match("^([a-z0-9][a-z0-9_%-]*)%.(%a+)$")
  return base ~= nil and content.TYPES[extension] ~= nil
end

-- Who looks at a draft: sessions of this program, so a restart ends them.
local viewers = {}

local Content = {}
Content.__index = Content

--- The content kept in dir. options: releases (5), quota (262144 bytes, draft and releases together), host
-- (the site's name, for links and events).
function content.open(dir, options)
  if type(dir) ~= "string" or dir == "" then return nil, "invalid", "a folder" end
  options = options or {}
  if fs.combine(dir) == "rom" or fs.combine(dir):match("^rom/") then return nil, "invalid", "not a folder to write in" end
  local made = pcall(function()
    fs.makeDir(fs.combine(dir, "blobs"))
    fs.makeDir(fs.combine(dir, "rel"))
  end)
  if not made then return nil, "storage_full", "cannot make " .. dir end
  local self = setmetatable({ dir = fs.combine(dir), host = options.host,
    keep = math.max(1, math.floor(tonumber(options.releases) or content.RELEASES)),
    quota = tonumber(options.quota) or content.QUOTA,
    tries = limit.new(10, 60) }, Content)
  local state, code, message = self:_load()
  if not state then return nil, code, message end
  return self
end

function Content:_path(name) return fs.combine(self.dir, name) end

-- Read every time: the console and the web server work on the same folder, and nothing here yields between
-- reading and writing it.
function Content:_load()
  local data = store.read(self:_path("state"))
  if not data then return { v = 1, next = 1, releases = {}, draft = {}, grants = {}, previews = {} } end
  local state = textutils.unserialise(data)
  if type(state) ~= "table" or type(state.draft) ~= "table" or type(state.releases) ~= "table"
      or type(state.grants) ~= "table" or type(state.next) ~= "number" then
    return nil, "invalid", self:_path("state") .. " is damaged"
  end
  if (state.v or 1) > 1 then return nil, "invalid", "this content was written by a newer version" end
  state.previews = type(state.previews) == "table" and state.previews or {}
  return state
end

function Content:_save(state)
  local ok, _, message = store.writeAtomic(self:_path("state"), textutils.serialise(state, { compact = true }))
  if not ok then return nil, "storage_full", message end
  return true
end

function Content:_manifest(number)
  if self.cached and self.cached.n == number then return self.cached end
  local data = store.read(self:_path("rel/" .. number))
  local value = data and textutils.unserialise(data)
  if type(value) ~= "table" or type(value.files) ~= "table" or value.n ~= number then return nil end
  self.cached = value
  return value
end

-- hash -> size of everything the draft and the releases hold; nil when a release cannot be read, so that
-- nothing is deleted on a guess.
function Content:_refs(state)
  local refs = {}
  for _, file in pairs(state.draft) do refs[file.h] = file.s end
  for _, release in ipairs(state.releases) do
    local manifest = self:_manifest(release.n)
    if not manifest then return nil end
    for _, file in pairs(manifest.files) do refs[file.h] = file.s end
  end
  return refs
end

function Content:_gc(state)
  local refs = self:_refs(state)
  if not refs then return end
  for _, name in ipairs(fs.list(self:_path("blobs"))) do
    if not refs[name] and (name:sub(1, 1) ~= "." or name:match("%.tmp$")) then fs.delete(self:_path("blobs/" .. name)) end
  end
  local listed = {}
  for _, release in ipairs(state.releases) do listed[tostring(release.n)] = true end
  for _, name in ipairs(fs.list(self:_path("rel"))) do
    if name:match("^%d+$") and not listed[name] then fs.delete(self:_path("rel/" .. name)) end
  end
end

---------------------------------------------------------------------------- the draft
--- Write a draft file.
function Content:put(path, data)
  if not content.validPath(path) then
    return nil, "invalid", "File names: small letters, digits, - and _, ending .html .txt .json .nfp or .bimg"
  end
  if type(data) ~= "string" then return nil, "invalid", "the file's text" end
  if #data > content.MAX_FILE then return nil, "limit", "A file holds at most " .. content.MAX_FILE .. " bytes." end
  local state, code, message = self:_load()
  if not state then return nil, code, message end
  local old, digest = state.draft[path], hash(data)
  local blob = self:_path("blobs/" .. digest)
  if old and old.h == digest and fs.exists(blob) then return true end
  if not old and count(state.draft) >= content.MAX_FILES then
    return nil, "limit", "At most " .. content.MAX_FILES .. " files."
  end
  state.draft[path] = { h = digest, s = #data }
  local refs = self:_refs(state)
  if not refs then return nil, "invalid", "a release cannot be read" end
  local used = 0
  for _, size in pairs(refs) do used = used + size end
  if used > self.quota then return nil, "quota", "The space of this site is full (files and releases)." end
  if not fs.exists(blob) then
    local free = fs.getFreeSpace(self.dir)
    if type(free) == "number" and free - #data < content.RESERVE then
      return nil, "storage_full", "The disk of this computer is full."
    end
    local ok
    ok, code, message = store.writeAtomic(blob, data)
    if not ok then return nil, "storage_full", message end
  end
  local ok
  ok, code, message = self:_save(state)
  if not ok then return nil, code, message end
  if old then self:_gc(state) end
  return true
end

--- Remove a draft file.
function Content:delete(path)
  local state, code, message = self:_load()
  if not state then return nil, code, message end
  if not state.draft[path] then return nil, "not_found", "no such file" end
  state.draft[path] = nil
  local ok
  ok, code, message = self:_save(state)
  if not ok then return nil, code, message end
  self:_gc(state)
  return true
end

function Content:_files(state, release)
  if release == nil then return state.draft end
  for _, each in ipairs(state.releases) do
    if each.n == release then
      local manifest = self:_manifest(release)
      if manifest then return manifest.files end
      return nil, "invalid", "release " .. release .. " cannot be read"
    end
  end
  return nil, "not_found", "no release " .. tostring(release)
end

--- {path, size} of the draft, or of a release by number.
function Content:files(release)
  local state, code, message = self:_load()
  if not state then return nil, code, message end
  local files
  files, code, message = self:_files(state, release)
  if not files then return nil, code, message end
  local out = {}
  for path, file in pairs(files) do out[#out + 1] = { path = path, size = file.s } end
  table.sort(out, function(a, b) return a.path < b.path end)
  return out
end

--- One file of the draft, or of a release.
function Content:read(path, release)
  local state, code, message = self:_load()
  if not state then return nil, code, message end
  local files
  files, code, message = self:_files(state, release)
  if not files then return nil, code, message end
  if not files[path] then return nil, "not_found", "no such file" end
  return store.read(self:_path("blobs/" .. files[path].h))
end

---------------------------------------------------------------------------- releases
local function emit(kind, data)
  pcall(function()
    local journal = require("trunkline.events").open()
    if journal then journal:emit(kind, data) end
  end)
end

--- Make the draft the live release. by: who did it (a grant id). Returns the release number.
function Content:publish(note, by)
  local state, code, message = self:_load()
  if not state then return nil, code, message end
  if not next(state.draft) then return nil, "invalid", "There is nothing to publish." end
  local number = state.next
  local manifest = { n = number, files = state.draft }
  local ok
  ok, code, message = store.writeAtomic(self:_path("rel/" .. number), textutils.serialise(manifest, { compact = true }))
  if not ok then return nil, "storage_full", message end
  self.cached = nil
  -- The release exists only once the state names it: a crash before this leaves the old one live.
  state.next, state.live = number + 1, number
  state.releases[#state.releases + 1] = { n = number, at = now(), by = by or "console", note = clean(note, 80) }
  while #state.releases > self.keep do table.remove(state.releases, 1) end
  ok, code, message = self:_save(state)
  if not ok then return nil, code, message end
  self:_gc(state)
  emit("content.published", { host = self.host, release = number, by = by or "console", at = now() })
  return number
end

--- Make an earlier release live again. The draft stays as it is.
function Content:rollback(number, by)
  local state, code, message = self:_load()
  if not state then return nil, code, message end
  local files
  files, code, message = self:_files(state, tonumber(number) or -1)
  if not files then return nil, code, message end
  state.live = tonumber(number)
  local ok
  ok, code, message = self:_save(state)
  if not ok then return nil, code, message end
  emit("content.published", { host = self.host, release = state.live, by = by or "console", at = now() })
  return true
end

--- The releases kept, oldest first: {n, at, by, note, live}.
function Content:releases()
  local state, code, message = self:_load()
  if not state then return nil, code, message end
  local out = {}
  for i, each in ipairs(state.releases) do
    out[i] = { n = each.n, at = each.at, by = each.by, note = each.note, live = each.n == state.live or nil }
  end
  return out
end

---------------------------------------------------------------------------- access
-- Codes nobody used in time make room.
local function lapse(state)
  for id, grant in pairs(state.grants) do
    if not grant.token and (grant.expires or 0) <= now() then state.grants[id] = nil end
  end
end

--- A one-time code, good for 10 minutes, for a role: viewer, editor, publisher or owner. Also returns the id.
function Content:grant(role, label)
  if not content.ROLES[role] then return nil, "invalid", "a role: viewer, editor, publisher or owner" end
  local state, code, message = self:_load()
  if not state then return nil, code, message end
  lapse(state)
  local waiting = 0
  for _, grant in pairs(state.grants) do
    if not grant.token then waiting = waiting + 1 end
  end
  if count(state.grants) >= content.MAX_GRANTS then return nil, "limit", "Too many people have access. Revoke one." end
  if waiting >= content.MAX_CODES then return nil, "limit", "Too many codes are waiting." end
  local bytes, out = crypto().randomBytes(10), {}
  for i = 1, 10 do
    local at = bytes:byte(i) % #LETTERS + 1
    out[i] = LETTERS:sub(at, at)
  end
  local secret, id = table.concat(out), random(4)
  state.grants[id] = { role = role, label = clean(label, 32), at = now(), code = hash(secret),
    expires = now() + content.CODE_SECONDS * 1000 }
  local ok
  ok, code, message = self:_save(state)
  if not ok then return nil, code, message end
  return secret, id
end

--- The token for a code, once. Also returns the grant id and the role.
function Content:redeem(secret)
  if type(secret) ~= "string" or #secret > 24 then return nil, "denied", "That code does not work." end
  local state, code, message = self:_load()
  if not state then return nil, code, message end
  local digest = hash((secret:upper():gsub("[%s%-]", "")))
  for id, grant in pairs(state.grants) do
    if grant.code == digest and grant.expires > now() then
      local token = random(32)
      grant.token, grant.code, grant.expires = hash(token), nil, nil
      local ok
      ok, code, message = self:_save(state)
      if not ok then return nil, code, message end
      return token, id, grant.role
    end
  end
  return nil, "denied", "That code does not work."
end

--- The role of a token, and the grant id.
function Content:role(token)
  local state, code, message = self:_load()
  if not state then return nil, code, message end
  if type(token) == "string" and #token == 64 then
    local digest = hash(token)
    for id, grant in pairs(state.grants) do
      if grant.token == digest then return grant.role, id end
    end
  end
  return nil, "denied", "No access."
end

--- Who has access: {id, role, label, at, waiting}.
function Content:grants()
  local state, code, message = self:_load()
  if not state then return nil, code, message end
  lapse(state)
  local out = {}
  for id, grant in pairs(state.grants) do
    out[#out + 1] = { id = id, role = grant.role, label = grant.label, at = grant.at, waiting = not grant.token or nil }
  end
  table.sort(out, function(a, b)
    if a.at ~= b.at then return a.at < b.at end
    return a.id < b.id
  end)
  return out
end

local function drop(state, id)
  state.grants[id] = nil
  for key, preview in pairs(state.previews) do
    if preview.grant == id then state.previews[key] = nil end
  end
end

--- End somebody's access at once.
function Content:revoke(id)
  local state, code, message = self:_load()
  if not state then return nil, code, message end
  if not state.grants[id] then return nil, "not_found", "no such grant" end
  drop(state, id)
  return self:_save(state)
end

--- Hand the site over: this grant becomes owner and every other one ends, unless keepOthers.
function Content:handoff(id, keepOthers)
  local state, code, message = self:_load()
  if not state then return nil, code, message end
  local grant = state.grants[id]
  if not grant then return nil, "not_found", "no such grant" end
  if not grant.token then return nil, "invalid", "they have not used their code yet" end
  grant.role = "owner"
  if not keepOthers then
    local others = {}
    for other in pairs(state.grants) do
      if other ~= id then others[#others + 1] = other end
    end
    for _, other in ipairs(others) do drop(state, other) end
  end
  return self:_save(state)
end

---------------------------------------------------------------------------- preview
--- A link which shows the draft, once, within 10 minutes. Returns the key of the link and, with a host, the link.
function Content:preview(grant)
  local state, code, message = self:_load()
  if not state then return nil, code, message end
  local oldest
  for key, preview in pairs(state.previews) do
    if preview.expires <= now() then
      state.previews[key] = nil
    elseif not oldest or preview.expires < state.previews[oldest].expires then
      oldest = key
    end
  end
  if oldest and count(state.previews) >= content.MAX_PREVIEWS then state.previews[oldest] = nil end
  local key = random(16)
  state.previews[hash(key)] = { expires = now() + content.PREVIEW_SECONDS * 1000, grant = grant }
  local ok
  ok, code, message = self:_save(state)
  if not ok then return nil, code, message end
  return key, self.host and ("https://" .. self.host .. content.PREVIEW .. "?k=" .. key) or nil
end

function Content:_look(grant)
  local free, oldest = 0, nil
  for id, viewer in pairs(viewers) do
    if viewer.expires <= now() then
      viewers[id] = nil
    else
      free = free + 1
      if not oldest or viewer.expires < viewers[oldest].expires then oldest = id end
    end
  end
  if free >= MAX_VIEWERS and oldest then viewers[oldest] = nil end
  local id = random(16)
  viewers[id] = { dir = self.dir, grant = grant, expires = now() + content.VIEW_SECONDS * 1000 }
  return id
end

--- What answers a GET of path (without the leading "/"): {status, headers, body}, or nil to leave it to the
-- site's folder. slash: the request ended with "/". cookies: the Cookie header, which may hold a preview.
function Content:serve(path, slash, cookies, requestPath)
  local state = self:_load()
  if not state then return nil end
  local id = cookies and cookies:match(PREVIEW_COOKIE .. "=(%x+)")
  local viewer = id and viewers[id]
  local draft = viewer ~= nil and viewer.dir == self.dir and viewer.expires > now()
    and (viewer.grant == nil or state.grants[viewer.grant] ~= nil)
  local files
  if draft then
    files = state.draft
  elseif state.live then
    local manifest = self:_manifest(state.live)
    files = manifest and manifest.files
  end
  if not files then return nil end
  local name = path
  if path == "" then
    name = "index.html"
  elseif slash then
    name = path .. "/index.html"
  elseif not files[name] and files[name .. "/index.html"] and requestPath then
    return { status = 301, headers = { Location = requestPath .. "/" }, body = "" }
  end
  local file = files[name]
  if not file then return nil end
  local data = store.read(self:_path("blobs/" .. file.h))
  if not data then return nil end
  local headers = { ["Content-Type"] = content.TYPES[name:match("%.(%a+)$")] }
  if draft then headers["Cache-Control"] = "no-store" end
  return { status = 200, headers = headers, body = data }
end

---------------------------------------------------------------------------- the web side
local STATUS = { denied = 403, not_found = 404, limit = 409, quota = 409, storage_full = 503, rate_limited = 429 }

-- The least role for each thing which can be asked.
local NEEDS = { list = 1, get = 1, releases = 1, preview = 1, put = 2, rm = 2, publish = 3, rollback = 3,
  grant = 4, grants = 4, revoke = 4, handoff = 4 }

-- What the API writes back, or nil, code, message.
function Content:_do(action, form, who)
  local out = {}
  local done, code, message = true, nil, nil
  if action == "list" then
    local files
    files, code, message = self:files(tonumber(form.release))
    if not files then return nil, code, message end
    for _, file in ipairs(files) do out[#out + 1] = file.path .. " " .. file.size .. "\n" end
  elseif action == "get" then
    return self:read(form.path, tonumber(form.release))
  elseif action == "releases" then
    local releases
    releases, code, message = self:releases()
    if not releases then return nil, code, message end
    for _, each in ipairs(releases) do
      out[#out + 1] = ("%d %s %s %s\n"):format(each.n, each.live and "live" or "-", each.by, each.note)
    end
  elseif action == "preview" then
    local key
    key, code, message = self:preview(who)
    if not key then return nil, code, message end
    out[1] = key .. "\n"
  elseif action == "put" then
    done, code, message = self:put(form.path, form.data or "")
  elseif action == "rm" then
    done, code, message = self:delete(form.path)
  elseif action == "publish" then
    done, code, message = self:publish(form.note, who)
    if done then out[1] = done .. "\n" end
  elseif action == "rollback" then
    done, code, message = self:rollback(form.release, who)
  elseif action == "grant" then
    local secret, id, why = self:grant(form.role, form.label)
    if not secret then return nil, id, why end
    out[1] = secret .. " " .. id .. "\n"
  elseif action == "grants" then
    local grants
    grants, code, message = self:grants()
    if not grants then return nil, code, message end
    for _, each in ipairs(grants) do
      out[#out + 1] = each.id .. " " .. each.role .. " " .. (each.waiting and "waiting" or "used") .. " "
        .. each.label .. "\n"
    end
  elseif action == "revoke" then
    done, code, message = self:revoke(form.id)
  elseif action == "handoff" then
    done, code, message = self:handoff(form.id, form.keep == "1")
  end
  if not done then return nil, code, message end
  if #out == 0 and action ~= "list" and action ~= "releases" and action ~= "grants" then out[1] = "ok\n" end
  return table.concat(out)
end

function Content:_api(request, response)
  local form = request.form
  response:setHeader("Content-Type", "text/plain; charset=utf-8")
  local function refuse(code, message)
    response.status = STATUS[code] or 400
    response:write(code, ": ", tostring(message), "\n")
  end
  local address = tostring(request.remoteAddress)
  if form.action == "redeem" then
    if not self.tries:take(address) then return refuse("rate_limited", "Wait a minute.") end
    local token, code, message = self:redeem(form.code)
    if not token then return refuse(code, message) end
    response:write(token, "\n")
    return
  end
  local role, who = self:role(form.token)
  if not role then return refuse("denied", "No access. Ask for a new code.") end
  local need = NEEDS[form.action]
  if not need then return refuse("invalid", "unknown action") end
  if content.ROLES[role] < need then return refuse("denied", "Your access does not allow that.") end
  local out, code, message = self:_do(form.action, form, who)
  if not out then return refuse(code, message) end
  response:write(out)
end

local e = http.escapeHtml

local function hidden(name, value) return '<input type="hidden" name="' .. name .. '" value="' .. e(value) .. '">' end

-- The editor for people: sign in with a code, then change pages, look and publish.
function Content:_page(request, response)
  local form, posted = request.form, request.method == "POST"
  local token = request.cookies[EDIT_COOKIE]
  local role, who = nil, nil
  if token then role, who = self:role(token) end
  local note = nil
  local function cookie(value, age)
    response:setCookie(EDIT_COOKIE, value, { httpOnly = true, maxAge = age, path = content.EDIT })
  end
  local function signInPage(message)
    response:write("<title>Edit this site</title><h1>Edit this site</h1>")
    if message then response:write("<p><b>", e(message), "</b></p>") end
    response:write('<form method="post" action="', content.EDIT, '">', hidden("action", "signin"),
      '<p>Code <input name="code"></p><input type="submit" value="Open"></form>',
      "<p>The owner of the site gives you a code.</p>")
  end
  if posted and form.action == "signin" then
    if not self.tries:take(tostring(request.remoteAddress)) then return signInPage("Wait a minute, then try again.") end
    local fresh, _, message = self:redeem(form.code)
    if not fresh then return signInPage(message) end
    cookie(fresh, 30 * 86400)
    return response:redirect(content.EDIT)
  end
  if not role then return signInPage() end
  local rank = content.ROLES[role]
  local csrf = hash("csrf:" .. token):sub(1, 32)
  if posted then
    if type(form._token) ~= "string" or not crypto().equals(form._token, csrf) then
      note = "That form was old. Try again."
    elseif form.action == "signout" then
      cookie("", 0)
      return response:redirect(content.EDIT)
    else
      local action = form.action == "save" and "put" or form.action
      local need = NEEDS[action]
      if not need or rank < need then
        note = "Your access does not allow that."
      else
        if action == "put" then form.data = tostring(form.data or ""):gsub("\r\n", "\n") end
        local out, _, message = self:_do(action, form, who)
        if not out then
          note = message
        elseif action == "preview" then
          return response:redirect(content.PREVIEW .. "?k=" .. out:match("%x+"))
        elseif action == "grant" then
          note = "The code, good for 10 minutes: " .. out:match("^%S+")
        else
          note = "Done."
        end
      end
    end
  end
  local function button(action, label, extra)
    return '<form method="post" action="' .. content.EDIT .. '">' .. hidden("_token", csrf) .. hidden("action", action)
      .. (extra or "") .. '<input type="submit" value="' .. e(label) .. '"></form>'
  end
  response:write("<title>Edit this site</title><h1>Edit this site</h1><p>You are ", e(role), ".</p>")
  if note then response:write("<p><b>", e(note), "</b></p>") end
  local file = request.query.f
  if not posted and file and rank >= 2 then
    local data = content.validPath(file) and self:read(file) or ""
    response:write('<form method="post" action="', content.EDIT, '">', hidden("_token", csrf), hidden("action", "save"),
      '<p>File <input name="path" value="', e(file), '"></p><textarea name="data" rows="10">', e(data),
      '</textarea><p><input type="submit" value="Save"></p></form>',
      #data > 2000 and "<p>Too long to save from a phone. Use a computer.</p>" or "",
      '<p><a href="', content.EDIT, '">Back</a></p>')
    return
  end
  response:write("<h2>Draft</h2>")
  for _, each in ipairs(self:files() or {}) do
    if rank >= 2 then
      response:write('<p><a href="', content.EDIT, "?f=", e(http.urlencode(each.path)), '">', e(each.path), "</a> ",
        each.size, "</p>", button("rm", "Delete " .. each.path, hidden("path", each.path)))
    else
      response:write("<p>", e(each.path), " ", each.size, "</p>")
    end
  end
  if rank >= 2 then response:write('<p><a href="', content.EDIT, '?f=">New file</a></p>') end
  response:write(button("preview", "Preview"))
  if rank >= 3 then
    response:write(button("publish", "Publish"), "<h2>Releases</h2>")
    for _, each in ipairs(self:releases() or {}) do
      response:write("<p>", each.n, each.live and " (live) " or " ", e(each.note), "</p>")
      if not each.live then response:write(button("rollback", "Go back to " .. each.n, hidden("release", each.n))) end
    end
  end
  if rank >= 4 then
    response:write("<h2>Access</h2>")
    for _, each in ipairs(self:grants() or {}) do
      response:write("<p>", e(each.role), " ", e(each.label), each.waiting and " (code not used)" or "", "</p>",
        button("revoke", "Remove " .. each.id, hidden("id", each.id)))
    end
    response:write('<form method="post" action="', content.EDIT, '">', hidden("_token", csrf), hidden("action", "grant"),
      '<p>For <input name="label"></p><p><select name="role"><option>editor</option><option>viewer</option>',
      '<option>publisher</option><option>owner</option></select></p><input type="submit" value="New code"></form>')
  end
  response:write(button("signout", "Sign out"))
end

--- The web editing handler: the preview link, the API and the editor. The server calls it for a site with
-- content; request has its query, form and cookies read.
function Content:handle(request, response)
  if not request.secure then
    response.status = 403
    response:write("<title>Padlock needed</title><p>Use https.</p>")
    return true
  end
  self.host = self.host or request.host
  if request.path == content.PREVIEW then
    local state = self:_load()
    local key = request.query.k
    local digest = type(key) == "string" and #key == 32 and hash(key)
    local preview = state and digest and state.previews[digest]
    if preview then state.previews[digest] = nil end
    -- The link is spent before anybody sees the draft.
    if not preview or preview.expires <= now() or not self:_save(state) then
      response.status = 403
      response:write("<title>Preview</title><p>This preview link has run out.</p>")
      return true
    end
    response:setCookie(PREVIEW_COOKIE, self:_look(preview.grant), { httpOnly = true, maxAge = content.VIEW_SECONDS })
    response:redirect("/")
    return true
  end
  local form = request.form
  if request.method == "POST" and (form.token or form.action == "redeem") then
    self:_api(request, response)
  else
    self:_page(request, response)
  end
  return true
end

--- Ask the content API of a site. fields: action, token or code, and the action's own. Returns its answer.
function content.call(host, fields)
  local response, code, message = http.request({ url = "https://" .. host .. content.EDIT, method = "POST",
    body = http.buildQuery(fields), redirects = 0, timeout = 20,
    headers = { ["Content-Type"] = "application/x-www-form-urlencoded" } })
  if not response then return nil, code, message end
  if response.status ~= 200 then
    local said, why = response.body:match("^([%a_]+): ([^\n]*)")
    return nil, said or "denied", why or (host .. " does not take content")
  end
  return response.body
end

return content
