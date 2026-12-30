-- trunkline.notify: notices from a site to the phones which installed it (section 8).
-- A secure site passes notify:handle() the manifest and the requests under /.trunkline/notify/. Phones subscribe
-- themselves; a notice waits at the site until the phone has fetched it or it expires. The wake datagram only says
-- "look now". Failures return nil, code, message. Codes: denied invalid not_found expired revoked used_up full limit
-- busy rate_limited storage_full quota conflict review.
local net = require("trunkline.net")
local json = require("trunkline.json")
local store = require("trunkline.store")
local limit = require("trunkline.limit")

local notify = {}

notify.PREFIX = "trunkline-notify-v1"
notify.PATH = "/.trunkline/notify/"
notify.MANIFEST = "/.well-known/trunkline-app.json"
notify.WAKE_PORT = 5063
notify.CODE_SECONDS = 300
notify.CODE_TRIES = 5
notify.MAX_SUBSCRIBERS = 128
notify.PER_SUBSCRIBER = 8
notify.MAX_PERSONAL = 200
notify.MAX_BROADCASTS = 20
notify.MAX_BROADCAST_BYTES = 8192
notify.MAX_STATE = 49152
notify.TTL = 86400
notify.MAX_TTL = 7 * 86400
notify.REPLY_NOTICES = 8
notify.REPLY_BYTES = 7500
-- A subscriber not heard of for this long may make room for a new one.
notify.STALE_SECONDS = 30 * 86400

-- No 0, O, 1 or I: they are read wrongly.
local LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

local function crypto() return net.raw().crypto end
local function now() return os.epoch("utc") end
local function hex(bytes) return crypto().toHex(bytes) end
local function random(n) return crypto().randomBytes(n) end

--- The text a phone signs: the phone and the site must agree on every byte of it.
function notify.message(host, op, counter, body)
  return table.concat({ notify.PREFIX, host, op, ("%.0f"):format(counter), body }, "\n")
end

local Notify = {}
Notify.__index = Notify

local function line(value, min, max)
  if type(value) ~= "string" or value:find("%c") or value:find("\194\167", 1, true) then return false end
  local length = utf8.len(value)
  if length == nil or length > max then return false end
  return min == 0 or value:match("%S") ~= nil
end

local function sitePath(path)
  return type(path) == "string" and #path <= 128 and path:match("^/[!-~]*$") ~= nil
    and path:sub(1, 2) ~= "//" and not path:find("\\", 1, true)
end

local function validAccount(account)
  return type(account) == "string" and #account >= 1 and #account <= 64 and not account:find("%c")
end

-- What an app may ask of the phone besides notices: the names of its manifest.
local PHONE = { calls = true, texts = true, contacts = true }

-- The given names once each, or nil.
local function phonePermissions(given)
  if given == nil then return {} end
  if type(given) ~= "table" then return nil end
  local out, seen, count = {}, {}, 0
  for _ in pairs(given) do count = count + 1 end
  if count ~= #given then return nil end
  for _, name in ipairs(given) do
    if not PHONE[name] then return nil end
    if not seen[name] then
      seen[name] = true
      out[#out + 1] = name
    end
  end
  return out
end

--- Keeps the links and waiting notices in dir/state. options: host (the site's name, required), name (at most 24
-- characters), version, icon (path of an nfp of at most 16 by 16), start (path, "/"), notices = false for an app
-- which only installs, permissions (a list of "calls", "texts", "contacts" the app asks for), events (a
-- trunkline.events object, for app.subscribed and app.unsubscribed).
function notify.new(dir, options)
  options = options or {}
  local host = type(options.host) == "string" and options.host:lower():gsub("%.$", "")
  if not host or not host:match("^[a-z0-9%-%.]+%.[a-z0-9%-]+$") or net.isAddress(host) then
    return nil, "invalid", "options.host must be the site's host name"
  end
  local name = options.name or host:sub(1, 24)
  if not line(name, 1, 24) then return nil, "invalid", "name: 1 to 24 characters" end
  if options.version ~= nil and not line(options.version, 0, 16) then
    return nil, "invalid", "version: at most 16 characters"
  end
  if options.icon ~= nil and not sitePath(options.icon) then return nil, "invalid", "icon: a path on this site" end
  if options.start ~= nil and not sitePath(options.start) then return nil, "invalid", "start: a path on this site" end
  local asks = phonePermissions(options.permissions)
  if not asks then return nil, "invalid", "permissions: a list of calls, texts and contacts" end
  local self = setmetatable({
    asks = asks,
    host = host, name = name, version = options.version, icon = options.icon, start = options.start or "/",
    notices = options.notices ~= false, events = options.events,
    path = fs.combine(dir, "state"),
    counters = {},
    perAddress = limit.new(10, notify.CODE_SECONDS),
    overall = limit.new(150, notify.CODE_SECONDS),
    perSubscriber = limit.new(10, 60, notify.MAX_SUBSCRIBERS),
    broadcasts = limit.new(3, 3600),
  }, Notify)
  local ok, code, message = self:_load()
  if not ok then return nil, code, message end
  return self
end

local function fresh() return { v = 1, seq = 0, subs = {}, broadcasts = {}, codes = {} } end

-- The stored state, read again when the file changed: another object or program of this computer may have written
-- it. A damaged or newer file is never overwritten.
function Notify:_load()
  local data, code, message = store.read(self.path)
  if not data then
    if code ~= "not_found" then return nil, code, message end
    if self.data ~= nil or not self.state then self.state, self.data = fresh(), nil end
    return true
  end
  if data == self.data then return true end
  local state = textutils.unserialise(data)
  if type(state) ~= "table" or state.v ~= 1 or type(state.subs) ~= "table" or type(state.broadcasts) ~= "table"
      or type(state.seq) ~= "number" then
    return nil, "invalid", self.path .. " is damaged or newer than this computer"
  end
  state.codes = state.codes or {}
  self.state, self.data = state, data
  return true
end

-- Writes the state; on failure what is in memory is read from the disk again. Nothing here may wait between
-- _load and _save, so that no other program writes in between.
function Notify:_save()
  local data = textutils.serialise(self.state, { compact = true })
  if #data > notify.MAX_STATE and #data > #(self.data or "") then
    self.data = false
    return nil, "limit", "too many notices and subscribers are waiting"
  end
  local ok, code, message = store.writeAtomic(self.path, data)
  if not ok then
    self.data = false
    return nil, code, message
  end
  self.data = data
  return true
end

function Notify:_expire()
  local time = now()
  local function keep(list)
    local out = {}
    for _, notice in ipairs(list) do
      if notice.expires > time then out[#out + 1] = notice end
    end
    return out
  end
  for code, entry in pairs(self.state.codes) do
    if entry.expires <= time then self.state.codes[code] = nil end
  end
  self.state.broadcasts = keep(self.state.broadcasts)
  for _, sub in pairs(self.state.subs) do sub.queue = keep(sub.queue) end
end

function Notify:_seq()
  -- Never back, even when an old copy of the state is restored: phones ignore numbers they have seen.
  self.state.seq = math.max(self.state.seq + 1, now())
  return self.state.seq
end

function Notify:_emit(kind, id, account, reason)
  if not self.events then return end
  pcall(self.events.emit, self.events, kind, { host = self.host, subscription = id, account = account,
    reason = reason })
end

--- A one-time code to show a signed-in person, which the page offers as "trunkline:notify?code=" .. code. Pass the
-- account's uid, not its name. A new code for an account replaces its last one.
function Notify:code(account)
  if not validAccount(account) then return nil, "invalid", "an account of 1 to 64 characters" end
  local loaded, why, problem = self:_load()
  if not loaded then return nil, why, problem end
  local time, live, codes = now(), 0, self.state.codes
  for code, entry in pairs(codes) do
    if entry.expires <= time or entry.account == account then codes[code] = nil else live = live + 1 end
  end
  if live >= 256 then return nil, "limit", "too many codes waiting" end
  local bytes, out = random(8), {}
  for i = 1, 8 do
    local at = bytes:byte(i) % #LETTERS + 1
    out[i] = LETTERS:sub(at, at)
  end
  local code = table.concat(out)
  codes[code] = { account = account, expires = time + notify.CODE_SECONDS * 1000, tries = 0 }
  loaded, why, problem = self:_save()
  if not loaded then return nil, why, problem end
  return code
end

local function checkNotice(notice)
  if type(notice) ~= "table" then return nil, "invalid", "a notice is a table" end
  if not line(notice.title, 1, 40) then return nil, "invalid", "title: 1 to 40 characters on one line" end
  local body = notice.body or ""
  if not line(body, 0, 120) then return nil, "invalid", "body: at most 120 characters on one line" end
  local path = notice.path or ""
  if path ~= "" and not sitePath(path) then return nil, "invalid", "path: a path on this site" end
  local ttl = notice.ttl or notify.TTL
  if type(ttl) ~= "number" or not (ttl >= 1 and ttl <= notify.MAX_TTL) then
    return nil, "invalid", "ttl: 1 second to 7 days"
  end
  local time = now()
  return { title = notice.title, body = body, path = path, at = time, expires = time + math.floor(ttl * 1000) }
end

local function copy(notice, seq)
  return { seq = seq, title = notice.title, body = notice.body, path = notice.path, at = notice.at,
    expires = notice.expires }
end

-- Tell phones to look now. The datagram carries nothing they trust and may be lost: they also ask on their own.
function Notify:_wake(targets)
  if not self.udp then self.udp = net.udp() end
  if not self.udp then return end
  for id, sub in pairs(targets) do
    if sub.address then self.udp:send(sub.address, notify.WAKE_PORT, json.encode({ v = 1, notify = id })) end
  end
end

--- A notice for the phones of one account: {title (40), body? (120), path? (on this site), ttl? (seconds, a day, at
-- most 7 days)}. All of its phones get it or none. Returns the notice id.
function Notify:send(account, notice)
  if not validAccount(account) then return nil, "invalid", "an account of 1 to 64 characters" end
  local checked, code, message = checkNotice(notice)
  if not checked then return nil, code, message end
  local loaded, why, problem = self:_load()
  if not loaded then return nil, why, problem end
  self:_expire()
  local targets, count, personal = {}, 0, 0
  for id, sub in pairs(self.state.subs) do
    personal = personal + #sub.queue
    if sub.account == account then
      targets[id], count = sub, count + 1
    end
  end
  if count == 0 then return nil, "not_found", "no phone is subscribed for " .. account end
  if personal + count > notify.MAX_PERSONAL then return nil, "limit", "too many notices are waiting" end
  for _, sub in pairs(targets) do
    if #sub.queue >= notify.PER_SUBSCRIBER then
      return nil, "limit", "this person has not fetched earlier notices yet"
    end
  end
  for id in pairs(targets) do
    local ok, wait = self.perSubscriber:take(id)
    if not ok then return nil, "rate_limited", "try again in " .. wait .. " seconds" end
  end
  local seq = self:_seq()
  for _, sub in pairs(targets) do sub.queue[#sub.queue + 1] = copy(checked, seq) end
  local ok
  ok, code, message = self:_save()
  if not ok then return nil, code, message end
  self:_wake(targets)
  return seq
end

local function weight(notice)
  return #notice.title + #notice.body + #notice.path + 64
end

--- The same for every subscriber; the oldest broadcast gives way. Three an hour. Returns the notice id.
function Notify:broadcast(notice)
  local checked, code, message = checkNotice(notice)
  if not checked then return nil, code, message end
  local allowed, wait = self.broadcasts:take("all")
  if not allowed then return nil, "rate_limited", "try again in " .. wait .. " seconds" end
  local loaded, why, problem = self:_load()
  if not loaded then return nil, why, problem end
  self:_expire()
  local list = self.state.broadcasts
  local seq = self:_seq()
  list[#list + 1] = copy(checked, seq)
  local bytes = 0
  for _, each in ipairs(list) do bytes = bytes + weight(each) end
  while #list > notify.MAX_BROADCASTS or bytes > notify.MAX_BROADCAST_BYTES do
    bytes = bytes - weight(table.remove(list, 1))
  end
  local ok
  ok, code, message = self:_save()
  if not ok then return nil, code, message end
  self:_wake(self.state.subs)
  return seq
end

--- Who is subscribed: {id, account, since, seen}, the oldest first. Times in milliseconds.
function Notify:subscribers()
  self:_load()
  local out = {}
  for id, sub in pairs(self.state.subs) do
    out[#out + 1] = { id = id, account = sub.account, since = sub.since, seen = sub.seen }
  end
  table.sort(out, function(a, b)
    if a.since ~= b.since then return a.since < b.since end
    return a.id < b.id
  end)
  return out
end

--- Ends the subscription with this id, or every one of an account. Returns how many.
function Notify:revoke(idOrAccount)
  local loaded, why, problem = self:_load()
  if not loaded then return nil, why, problem end
  local gone = {}
  for id, sub in pairs(self.state.subs) do
    if id == idOrAccount or sub.account == idOrAccount then gone[id] = sub end
  end
  if not next(gone) then return nil, "not_found", "no such subscription" end
  local count = 0
  for id in pairs(gone) do
    self.state.subs[id] = nil
    count = count + 1
  end
  local ok, code, message = self:_save()
  if not ok then return nil, code, message end
  -- They ask and are told, so the permission goes from the phone too.
  self:_wake(gone)
  for id, sub in pairs(gone) do self:_emit("app.unsubscribed", id, sub.account, "revoked") end
  return count
end

---------------------------------------------------------------------------- the phone's side of HTTP
local function reply(response, status, value)
  response.status = status
  response:setHeader("Content-Type", "application/json")
  response:send(json.encode(value))
  return true
end

local function refuse(response, status, code)
  return reply(response, status, { ok = false, code = code })
end

local function verified(key, message, signature)
  local public, sig = crypto().fromHex(key), crypto().fromHex(signature)
  return public ~= nil and sig ~= nil and crypto().ed25519Verify(public, message, sig) == true
end

function Notify:_manifest(request, response)
  if request.method ~= "GET" and request.method ~= "HEAD" then return refuse(response, 405, "invalid") end
  local permissions = self.notices and { "notify" } or {}
  for _, name in ipairs(self.asks) do permissions[#permissions + 1] = name end
  return reply(response, 200, { manifest = 1, name = self.name, version = self.version, icon = self.icon,
    start = self.start, permissions = json.array(permissions) })
end

-- The entry of a code which may still be used.
function Notify:_entry(code)
  local entry = type(code) == "string" and self.state.codes[code]
  if not entry then return nil end
  if entry.expires <= now() then
    self.state.codes[code] = nil
    return nil
  end
  return entry
end

-- Makes room among subscribers nobody has heard of for a month and who are owed nothing.
function Notify:_reclaim()
  local oldest, found = now() - notify.STALE_SECONDS * 1000, nil
  for id, sub in pairs(self.state.subs) do
    if #sub.queue == 0 and sub.seen <= oldest then oldest, found = sub.seen, id end
  end
  if found then
    local account = self.state.subs[found].account
    self.state.subs[found] = nil
    self:_emit("app.unsubscribed", found, account, "expired")
  end
end

function Notify:_subscribe(request, response, message)
  if not self.notices then return refuse(response, 403, "denied") end
  local address = tostring(request.remoteAddress)
  if not self.perAddress:take(address) or not self.overall:take("all") then
    return refuse(response, 429, "rate_limited")
  end
  local code, key, sig = message.code, message.key, message.sig
  if (code ~= nil and type(code) ~= "string") or type(key) ~= "string" or type(sig) ~= "string"
      or not key:match("^%x+$") or #key ~= 64 or #sig ~= 128 then
    return refuse(response, 400, "invalid")
  end
  local entry
  if code then
    entry = self:_entry(code)
    if not entry then return refuse(response, 403, "code") end
  end
  -- The phone proves it holds the key it offers.
  if not verified(key, notify.message(self.host, "subscribe", 0, (code or "") .. "\n" .. key), sig) then
    if entry then
      entry.tries = entry.tries + 1
      if entry.tries >= notify.CODE_TRIES then self.state.codes[code] = nil end
      self:_save()
    end
    return refuse(response, 403, "bad_signature")
  end
  self:_expire()
  local count = 0
  for _ in pairs(self.state.subs) do count = count + 1 end
  if count >= notify.MAX_SUBSCRIBERS then
    self:_reclaim()
    count = 0
    for _ in pairs(self.state.subs) do count = count + 1 end
    if count >= notify.MAX_SUBSCRIBERS then return refuse(response, 503, "limit") end
  end
  local id, time = hex(random(16)), now()
  local seq = self.state.seq
  self.state.subs[id] = { key = key, account = entry and entry.account, since = time, seen = time, sinceSeq = seq,
    acked = seq, counter = 0, address = request.remoteAddress, queue = {} }
  if code then self.state.codes[code] = nil end
  if not self:_save() then return refuse(response, 503, "limit") end
  self:_emit("app.subscribed", id, entry and entry.account)
  return reply(response, 200, { ok = true, link = id, name = self.name })
end

function Notify:_account(request, response, id, sub, body)
  if not self.perAddress:take(tostring(request.remoteAddress)) then return refuse(response, 429, "rate_limited") end
  local entry = self:_entry(body.code)
  if not entry then return refuse(response, 403, "code") end
  -- What was queued for another account does not follow.
  if sub.account ~= entry.account then sub.queue = {} end
  sub.account = entry.account
  self.state.codes[body.code] = nil
  if not self:_save() then return refuse(response, 503, "limit") end
  self:_emit("app.subscribed", id, entry.account)
  return reply(response, 200, { ok = true })
end

function Notify:_pending(response, sub, body, changed)
  local ack = type(body.ack) == "number" and body.ack % 1 == 0 and body.ack or 0
  self:_expire()
  if ack > sub.acked and ack <= self.state.seq then
    sub.acked = ack
    local rest = {}
    for _, notice in ipairs(sub.queue) do
      if notice.seq > ack then rest[#rest + 1] = notice end
    end
    sub.queue, changed = rest, true
  end
  if changed and not self:_save() then return refuse(response, 503, "limit") end
  local waiting = {}
  for _, notice in ipairs(sub.queue) do
    if notice.seq > sub.acked then waiting[#waiting + 1] = notice end
  end
  for _, notice in ipairs(self.state.broadcasts) do
    if notice.seq > sub.acked and notice.seq > sub.sinceSeq then waiting[#waiting + 1] = notice end
  end
  table.sort(waiting, function(a, b) return a.seq < b.seq end)
  local out, bytes = {}, 0
  for _, notice in ipairs(waiting) do
    local size = #json.encode(notice)
    if #out >= notify.REPLY_NOTICES or bytes + size > notify.REPLY_BYTES then break end
    out[#out + 1], bytes = copy(notice, notice.seq), bytes + size
  end
  return reply(response, 200, { ok = true, name = self.name, notices = json.array(out), more = #waiting > #out })
end

--- Put the manifest and the phone's calls on your own https server: handlers as http.server takes them.
-- Returns handlers.
function Notify:mount(handlers)
  local function serve(request, response) self:handle(request, response) end
  handlers[notify.MANIFEST] = serve
  for _, op in ipairs({ "subscribe", "pending", "unsubscribe" }) do handlers[notify.PATH .. op] = serve end
  return handlers
end

--- Serves the manifest and the requests under /.trunkline/notify/; false for any other path, which the
-- application then handles.
function Notify:handle(request, response)
  local path = request.path or ""
  local manifest = path == notify.MANIFEST
  if not manifest and path:sub(1, #notify.PATH) ~= notify.PATH then return false end
  if request.secure == false then return refuse(response, 403, "insecure") end
  if manifest then return self:_manifest(request, response) end
  local op = path:sub(#notify.PATH + 1)
  if op ~= "subscribe" and op ~= "pending" and op ~= "unsubscribe" then return refuse(response, 404, "invalid") end
  if request.method ~= "POST" then return refuse(response, 405, "invalid") end
  local message = json.decode(request.body, 4096)
  if not message then return refuse(response, 400, "invalid") end
  if not self:_load() then return refuse(response, 503, "limit") end
  if op == "subscribe" and message.link == nil then return self:_subscribe(request, response, message) end

  local id, counter = message.link, message.counter
  local sub = type(id) == "string" and self.state.subs[id]
  -- Said over the proven connection: the phone takes the permission away.
  if not sub then return refuse(response, 403, "revoked") end
  if type(counter) ~= "number" or counter % 1 ~= 0 or counter < 1 or counter > 2 ^ 53
      or type(message.body) ~= "string" or type(message.sig) ~= "string" then
    return refuse(response, 400, "invalid")
  end
  if not verified(sub.key, notify.message(self.host, op, counter, message.body), message.sig) then
    return refuse(response, 403, "bad_signature")
  end
  -- A counter not yet written down is remembered here.
  if counter <= math.max(sub.counter, self.counters[id] or 0) then return refuse(response, 409, "replay") end
  local body = json.decode(message.body, 1024)
  if not body then return refuse(response, 400, "invalid") end
  -- The counter and the time are written with the next change: asking often costs no write.
  local changed = sub.address ~= request.remoteAddress or now() - sub.seen > 86400000
  sub.counter, sub.address = counter, request.remoteAddress
  self.counters[id] = counter
  if changed then sub.seen = now() end
  if op == "unsubscribe" then
    local account = sub.account
    self.state.subs[id] = nil
    if not self:_save() then return refuse(response, 503, "limit") end
    self:_emit("app.unsubscribed", id, account, "phone")
    return reply(response, 200, { ok = true })
  end
  if op == "subscribe" then return self:_account(request, response, id, sub, body) end
  return self:_pending(response, sub, body, changed)
end

return notify
