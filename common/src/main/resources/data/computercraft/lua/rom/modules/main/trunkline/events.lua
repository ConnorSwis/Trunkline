-- Trunkline: things which happened, told to your own programs and to other computers (docs/PAYMENTS.md,
-- "Events"). One journal file per emitting program and a cursor per subscriber: no file per event. An event is a
-- hint; the record it talks about is the truth. When the journal had to drop events which a subscriber had not
-- taken, the subscriber is told there is a gap and looks at the records.
--
-- Envelope: {v = 1, id, src, seq, type, at (ms), class = "critical"|"status", subject?, data}. "critical" is
-- written to the journal, numbered per src and never renumbered. "status" lives in memory only (the latest per
-- key, at most one per 5 s) and has numbers of its own. Failures return nil, code, message.
local http = require("trunkline.http")
local json = require("trunkline.json")
local store = require("trunkline.store")

local events = {}

events.DIR = "/srv/events"
events.MAX_RECORDS, events.MAX_BYTES = 512, 98304
events.MAX_RECORD = 1024      -- bytes of one event; custom ones (hooks) may be MAX_CUSTOM
events.MAX_CUSTOM = 4608
events.MAX_BODY = 6144        -- the largest signed request a receiver reads
events.MAX_SUBSCRIBERS, events.MAX_STATUS, events.MAX_SOURCES, events.MAX_SEEN = 16, 64, 64, 500
events.MIN_FREE = 32768
events.STATUS_EVERY = 5000    -- ms
events.PER_CALL = 16          -- events sent to one subscriber by one deliver()
events.PULL_MAX = 64
events.WINDOW = 600           -- seconds a signature stays good
events.BACKOFF = { 5, 15, 60, 300, 600, 3600 }
events.PAUSE_AFTER = 7 * 86400 -- a subscriber which failed this long is paused, not removed
events.KEEPER_STALE = 10      -- s without a sign of life after which the program keeping a journal is gone
events.BUSY_STALE = 60        -- s after which a delivery which never came back no longer holds the others off

local function set(text)
  local out = {}
  for name in text:gmatch("%S+") do out[name] = true end
  return out
end

-- The mod names what its own parts and any program meet; a program's own kinds of event are "custom.<name>". An
-- example which brings more names adds them to these sets in its own modules (examples/business/biz/events.lua).
events.CRITICAL = set([[service.activated
  service.expired service.revoked customer.service customer.used_up customer.ended call.answered call.ended
  text.accepted text.delivered fax.received fax.sent print.completed print.failed app.subscribed app.unsubscribed
  content.published cert.expiring transit.changed lease.changed]])
events.STATUS = set([[call.attempted print.progress link.down link.up link.congested device.changed]])
-- Never in an event: what somebody wrote or saw, and what would let somebody act.
local PRIVATE = { "text", "body", "page", "title", "password", "token", "secret" }

local function crypto() return _G.trunkline.crypto end
local function now() return os.epoch("utc") end
local function seconds() return math.floor(os.epoch("utc") / 1000) end
local function random(n) return crypto().toHex(crypto().randomBytes(n)) end

--- HMAC-SHA256 over "trunkline-hook-v1", id, time, event and body, one per line, in hex.
function events.signature(key, id, time, event, body)
  return crypto().toHex(crypto().hmacSha256(key, table.concat({ "trunkline-hook-v1", id, time, event, body }, "\n")))
end

--- Whether a name is an event of the list, or "custom.<name>".
function events.valid(kind)
  if type(kind) ~= "string" then return false end
  if events.CRITICAL[kind] or events.STATUS[kind] then return true end
  local own = kind:match("^custom%.([%w_%.%-]+)$")
  return own ~= nil and #own <= 32
end

local function validPattern(pattern)
  if pattern == "*" or events.valid(pattern) then return true end
  return type(pattern) == "string" and #pattern <= 40 and pattern:match("^[%w_%-]+%.%*$") ~= nil
end

local function matches(patterns, kind)
  if not patterns then return true end
  for _, pattern in ipairs(patterns) do
    if pattern == "*" or pattern == kind
        or pattern:sub(-2) == ".*" and kind:sub(1, #pattern - 1) == pattern:sub(1, -2) then
      return true
    end
  end
  return false
end
events.matches = matches

local function copy(value)
  if type(value) ~= "table" then return value end
  local out = {}
  for k, v in pairs(value) do out[k] = copy(v) end
  return out
end

local Events = {}
Events.__index = Events

---------------------------------------------------------------------------- the journal
local function stamp(path)
  if not fs.exists(path) then return "none" end
  local attributes = fs.attributes(path)
  return attributes.modified .. ":" .. attributes.size
end

function Events:_text(records)
  local lines = { assert(json.encode({ head = true, src = self.src, next = self.next, lost = self.lost,
    dropped = self.dropped })) }
  for _, record in ipairs(records) do lines[#lines + 1] = assert(json.encode(record)) end
  return table.concat(lines, "\n") .. "\n"
end

function Events:_rewrite(records)
  local text = self:_text(records)
  local ok, code, message = store.writeAtomic(self.path, text)
  if not ok then return nil, code, message end
  self.records, self.size, self.stamp = records, #text, stamp(self.path)
  return true
end

function Events:_load()
  local text = store.read(self.path)
  self.records, self.lost, self.dropped = {}, 0, 0
  if not text then
    -- A journal made anew starts at the clock, so that numbers an earlier one used are not used again.
    self.src = self.wantedSrc or self.src or ("c" .. os.getComputerID() .. "-" .. random(4))
    self.next = math.max(self.next or 0, seconds())
    return self:_rewrite({})
  end
  local torn = text:sub(-1) ~= "\n"
  if torn then text = text:match("^(.*\n)[^\n]*$") or "" end
  local head, holes = nil, false
  local highest = 0
  for line in text:gmatch("[^\n]+") do
    local record = json.decode(line, 16384)
    if record and record.head then
      head = record
    elseif record and type(record.seq) == "number" and type(record.type) == "string" then
      if holes then
        self.lost, holes = math.max(self.lost, record.seq - 1), false
      end
      self.records[#self.records + 1] = record
      highest = math.max(highest, record.seq)
    else
      holes = true
    end
  end
  self.src = self.wantedSrc or head and head.src or self.src or ("c" .. os.getComputerID() .. "-" .. random(4))
  self.next = math.max(head and head.next or seconds(), highest + 1)
  self.lost = math.max(self.lost, head and head.lost or 0, holes and self.next - 1 or 0)
  self.dropped = head and head.dropped or 0
  self.size = #text
  -- A half written last line was never acknowledged: it goes.
  if torn or holes then return self:_rewrite(self.records) end
  self.stamp = stamp(self.path)
  return true
end

-- Another program of this computer may have written meanwhile.
function Events:_sync()
  if self.stamp ~= stamp(self.path) then return self:_load() end
  return true
end

function Events:_compact()
  local records, size = self.records, self.size
  local first, lost, dropped = 1, self.lost, self.dropped
  -- Down to three quarters, so that this is not done at every event.
  while first < #records and (#records - first + 1 > events.MAX_RECORDS * 3 / 4 or size > events.MAX_BYTES * 3 / 4) do
    size = size - #(json.encode(records[first]) or "") - 1
    lost = math.max(lost, records[first].seq)
    dropped, first = dropped + 1, first + 1
  end
  if first == 1 then return end
  local keep = {}
  for i = first, #records do keep[#keep + 1] = records[i] end
  local beforeLost, beforeDropped = self.lost, self.dropped
  self.lost, self.dropped = lost, dropped
  if not self:_rewrite(keep) then self.lost, self.dropped = beforeLost, beforeDropped end
end

---------------------------------------------------------------------------- emitting
-- A critical event which cannot be written still takes its number, so that subscribers are told of a gap. The
-- mark is written beside the records at once when the disk takes a line, else with the next rewrite.
function Events:_drop()
  local first = not self.unwritten
  self.lost, self.next, self.dropped = self.next, self.next + 1, self.dropped + 1
  self.unwritten = true
  if first or fs.getFreeSpace(self.dir) >= 4096 then
    local line = json.encode({ head = true, src = self.src, next = self.next, lost = self.lost,
      dropped = self.dropped }) .. "\n"
    local written = pcall(function()
      local file = assert(fs.open(self.path, "a"))
      file.write(line)
      file.close()
    end)
    if written then
      self.unwritten, self.size, self.stamp = nil, self.size + #line, stamp(self.path)
    end
  end
end

function Events:_tell(envelope)
  os.queueEvent("trunkline_event", envelope.type, copy(envelope))
  for _, one in ipairs(self.handlers) do
    if matches({ one.pattern }, envelope.type) then pcall(one.handler, copy(envelope)) end
  end
end

function Events:_status(envelope, key)
  local slot = self.status[key]
  if not slot then
    local count, oldest = 0, nil
    for other, one in pairs(self.status) do
      count = count + 1
      if not oldest or one.envelope.seq < self.status[oldest].envelope.seq then oldest = other end
    end
    if count >= events.MAX_STATUS then self.status[oldest] = nil end
    slot = { told = -events.STATUS_EVERY }
    self.status[key] = slot
  end
  slot.envelope = envelope
  self.fresh = true
  if envelope.at - slot.told >= events.STATUS_EVERY then
    slot.told, slot.waiting = envelope.at, false
    self:_tell(envelope)
  else
    slot.waiting = true
  end
end

--- Record that something happened. options: subject (who it concerns), key (status events: what it is about).
-- data is a table without contents anybody wrote. Returns the number and the id of the event.
function Events:emit(kind, data, options)
  options = options or {}
  if not events.valid(kind) then return nil, "invalid", "no such event: " .. tostring(kind) end
  if data ~= nil and type(data) ~= "table" then return nil, "invalid", "the data is a table" end
  local custom = kind:sub(1, 7) == "custom."
  if not custom then
    for _, name in ipairs(PRIVATE) do
      if data and data[name] ~= nil then return nil, "invalid", "an event carries no " .. name end
    end
  end
  local envelope = { v = 1, id = random(8), src = self.src, type = kind, at = now(),
    class = events.STATUS[kind] and "status" or "critical", subject = options.subject, data = copy(data or {}) }
  if envelope.class == "status" then
    self.statusSeq = math.max(self.statusSeq + 1, envelope.at)
    envelope.seq = self.statusSeq
    if not json.encode(envelope) then return nil, "invalid", "that data cannot be sent" end
    self:_status(envelope, kind .. "|" .. tostring(options.key or options.subject or ""))
    return envelope.seq, envelope.id
  end
  local ok, code, message = self:_sync()
  if not ok then return nil, code, message end
  if fs.getFreeSpace(self.dir) < events.MIN_FREE then
    self:_drop()
    return nil, "limit", "the disk is nearly full"
  end
  if self.unwritten and self:_rewrite(self.records) then self.unwritten = nil end
  envelope.seq, envelope.src = self.next, self.src
  if options.id then envelope.id = options.id end
  local line = json.encode(envelope)
  if not line then return nil, "invalid", "that data cannot be written" end
  if #line > (custom and events.MAX_CUSTOM or events.MAX_RECORD) then return nil, "limit", "the event is too large" end
  local written = pcall(function()
    local file = assert(fs.open(self.path, "a"))
    file.write(line .. "\n")
    file.close()
  end)
  if not written then
    self:_drop()
    return nil, "limit", "the journal cannot be written"
  end
  self.next = self.next + 1
  self.records[#self.records + 1] = envelope
  self.size, self.stamp = self.size + #line + 1, stamp(self.path)
  if #self.records > events.MAX_RECORDS or self.size > events.MAX_BYTES then self:_compact() end
  self:_tell(envelope)
  return envelope.seq, envelope.id
end

--- handler(envelope) in this program for types matching the pattern ("*", "call.*" or a name).
function Events:on(pattern, handler)
  if not validPattern(pattern) or type(handler) ~= "function" then
    return nil, "invalid", "an event pattern and a function"
  end
  self.handlers[#self.handlers + 1] = { pattern = pattern, handler = handler }
  return true
end

--- Events after number seq (0: from the start), at most max (64). types: patterns, or nil for all.
-- Returns list, the number to ask after next time, and gap: true when something after seq was dropped.
function Events:since(seq, types, max)
  seq = tonumber(seq) or 0
  max = math.min(tonumber(max) or events.PULL_MAX, events.PULL_MAX)
  local ok, code, message = self:_sync()
  if not ok then return nil, code, message end
  local list, last, cut = {}, seq, false
  for _, record in ipairs(self.records) do
    if record.seq > seq then
      if matches(types, record.type) then
        if #list >= max then cut = true break end
        list[#list + 1] = copy(record)
      end
      last = record.seq
    end
  end
  -- What was dropped is skipped only when nothing kept is left to hand out before it.
  return list, cut and last or math.max(last, seq < self.lost and self.lost or 0), seq < self.lost
end

---------------------------------------------------------------------------- devices
-- What a device queued for this computer, told to those who follow the events. The program which keeps the
-- journal hands over what os.pullEvent() gave it; a computer which follows from elsewhere needs such a program.
local ALERTS = { down = "link.down", up = "link.up", congested = "link.congested" }
local CHANGES = { config = true, client_joined = true, client_left = true, provider_conflict = true,
  provider_conflict_ended = true, two_dhcp = true, two_dhcp_ended = true }

local DEVICE = {}

local function deviceId(ask, name)
  local info = ask(name, "info")
  return info and info.deviceId
end

local CUSTOMER = { service = "customer.service", ended = "customer.ended", used_up = "customer.used_up" }

function DEVICE.trunkline_device(ask, name, change)
  if type(change) ~= "table" then return nil end
  if change.carrier then
    return "lease.changed", { base = change.deviceId, carrier = change.carrier, state = change.state }
  end
  if change.action == "neighbour" then
    return "transit.changed", { router = deviceId(ask, name), peer = change.deviceId, state = change.state }
  end
  local kind = CUSTOMER[change.action]
  if not kind then return nil end
  local data = { router = deviceId(ask, name), device = change.deviceId }
  local record = ask(name, "device", change.deviceId)
  if record then
    data.name, data.bytes, data.ends, data.state = record.name, record.bytes, record.ends, record.state
  end
  return kind, data
end

function DEVICE.trunkline_link_alert(ask, name, subject, what)
  local device = deviceId(ask, name) or name
  if ALERTS[what] then
    return ALERTS[what], { device = device, port = subject, reason = what }, device .. " " .. tostring(subject)
  end
  if CHANGES[what] then
    return "device.changed", { device = device, what = what, client = subject ~= device and subject or nil },
      device .. " " .. what .. " " .. tostring(subject)
  end
end

function DEVICE.trunkline_fax_received(ask, name, seq, id)
  local data = { id = id }
  local entry = (ask(name, "inbox", { after = seq - 1, limit = 1 }) or {})[1]
  if entry and entry.id == id then
    data.from, data.pages, data.hash, data.verified = entry.from, entry.pages, entry.hash, entry.verified
  end
  data.to = (ask(name, "info") or {}).number
  return "fax.received", data
end

function DEVICE.trunkline_fax_sent(ask, name, id, state, ref)
  local sent = ask(name, "sendStatus", id) or {}
  return "fax.sent", { id = id, state = state, ref = ref, to = sent.to, pages = sent.pages, hash = sent.hash }
end

--- Whether device() makes something of the computer event of this name.
function events.deviceEvent(name)
  return DEVICE[name] ~= nil
end

--- events:device(os.pullEvent()): emits what a device's event means. nil for every other event.
-- Returns what emit returns.
function Events:device(event, name, ...)
  local read = DEVICE[event]
  if not read or type(name) ~= "string" then return nil end
  local function ask(...)
    local ok, value = pcall(self.call, ...)
    if ok then return value end
  end
  local kind, data, key = read(ask, name, ...)
  if not kind then return nil end
  return self:emit(kind, data, { key = key })
end

---------------------------------------------------------------------------- subscribers
local function subscriberTypes(entry)
  if entry.types then return entry.types, false end
  -- An entry made by trunkline.hooks: its event names, and no events of the mod's own.
  if not entry.events then return { "custom.*" }, true end
  local out = {}
  for _, name in ipairs(entry.events) do out[#out + 1] = "custom." .. tostring(name) end
  return out, true
end

function Events:_subscribers()
  return store.readTable(self.subscribersPath, {}) or {}
end

function Events:_states()
  return store.readTable(self.statePath, {}) or {}
end

function Events:_saveStates(states)
  self.due = nil
  return store.writeTable(self.statePath, states)
end

-- Give a new subscriber its cursor now, so that what happens from here on reaches it.
function Events:_follow(url, fresh)
  self:_sync()
  local states = self:_states()
  local old = states[url]
  if old and not fresh then return true end
  -- Subscribing again starts the tries anew; what still waits is not skipped.
  states[url] = { cursor = old and old.cursor or self.next - 1, gap = old and old.gap, at = 0, tries = 0 }
  return self:_saveStates(states)
end

--- Send events to a web address from now on, signed with a key of 16 characters or more which you share with
-- it. types: a list of names or patterns; "*" only when you write it.
function Events:subscribe(url, key, types)
  if not http.parseUrl(url) or type(key) ~= "string" or #key < 16 then
    return nil, "invalid", "give an address and the key of the other computer"
  end
  if type(types) ~= "table" or #types == 0 then return nil, "invalid", "say which events" end
  for _, pattern in ipairs(types) do
    if not validPattern(pattern) then return nil, "invalid", "no such event: " .. tostring(pattern) end
  end
  local list = self:_subscribers()
  for i = #list, 1, -1 do
    if list[i].url == url then table.remove(list, i) end
  end
  if #list >= events.MAX_SUBSCRIBERS then return nil, "limit", "too many subscribers" end
  list[#list + 1] = { url = url, key = key, types = copy(types) }
  local ok, code, message = store.writeTable(self.subscribersPath, list)
  if not ok then return nil, code, message end
  return self:_follow(url, true)
end

function Events:unsubscribe(url)
  local list = self:_subscribers()
  for i = #list, 1, -1 do
    if list[i].url == url then table.remove(list, i) end
  end
  local ok, code, message = store.writeTable(self.subscribersPath, list)
  if not ok then return nil, code, message end
  local states = self:_states()
  states[url] = nil
  return self:_saveStates(states)
end

---------------------------------------------------------------------------- one delivery loop per journal
-- Kept in the computer's memory, which all its programs and tabs share, so that a restart forgets it.
local function slotOf(dir)
  local all = rawget(_G, "__trunkline_delivery")
  if not all then
    all = {}
    rawset(_G, "__trunkline_delivery", all)
  end
  local name = fs.combine(dir)
  all[name] = all[name] or {}
  return all[name]
end

local function held(holder, at, stale)
  return holder ~= nil and os.clock() - at < stale
end

--- Take over delivering this journal from the other programs of this computer (eventd does). Call it again at
-- least every KEEPER_STALE seconds, and leave() at the end. nil, "in_use" when another program has it.
function Events:keep()
  local slot = slotOf(self.dir)
  if slot.keeper ~= self and held(slot.keeper, slot.keptAt, events.KEEPER_STALE) then
    return nil, "in_use", "another program delivers this journal"
  end
  slot.keeper, slot.keptAt = self, os.clock()
  return true
end

function Events:leave()
  local slot = slotOf(self.dir)
  if slot.keeper == self then slot.keeper, slot.keptAt = nil, nil end
end

---------------------------------------------------------------------------- delivery
local function defaultPost(url, body, headers)
  return (http.request({ url = url, method = "POST", body = body, headers = headers, timeout = 5 }))
end

local function send(post, subscriber, legacy, record, gap)
  local kind, body = record.type, nil
  if legacy then
    kind = record.type:sub(8)
    body = json.encode(next(record.data or {}) and record.data or { ok = true })
  else
    body = json.encode(record)
  end
  if not body then return true end -- it can never be sent
  local time = tostring(seconds())
  local headers = { ["Content-Type"] = "application/json", ["X-Trunkline-Event"] = kind,
    ["X-Trunkline-Id"] = record.id, ["X-Trunkline-Time"] = time,
    ["X-Trunkline-Signature"] = events.signature(subscriber.key, record.id, time, kind, body) }
  if gap then headers["X-Trunkline-Gap"] = "1" end
  local ok, reply = pcall(post, subscriber.url, body, headers)
  return ok and reply ~= nil and reply.status >= 200 and reply.status < 300
end

function Events:_waiting(entry, state)
  local types = subscriberTypes(entry)
  local count, first = 0, nil
  for _, record in ipairs(self.records) do
    if record.seq > state.cursor and matches(types, record.type) then
      count, first = count + 1, first or record
    end
  end
  return count, first
end

-- Try this one again later, and pause it when it has failed for long.
local function failed(state)
  state.tries = state.tries + 1
  state.failing = state.failing or seconds()
  state.at = seconds() + events.BACKOFF[math.min(state.tries, #events.BACKOFF)]
  state.paused = seconds() - state.failing >= events.PAUSE_AFTER or nil
end

-- What is only disposable is sent once and not repeated, by the program it happened in: it is in no journal.
-- A send which fails counts as any other: nothing more goes to this address until it is due again.
function Events:_sendStatus(entry, post)
  local types, legacy = subscriberTypes(entry)
  local state = self:_states()[entry.url]
  if legacy or not state or state.paused or state.at > seconds() then return end
  local due = {}
  for _, slot in pairs(self.status) do
    local envelope = slot.envelope
    if envelope.seq > (self.statusSent[entry.url] or 0) and matches(types, envelope.type) then
      due[#due + 1] = envelope
    end
  end
  table.sort(due, function(a, b) return a.seq < b.seq end)
  local high, refused = nil, false
  for _, envelope in ipairs(due) do
    if not send(post, entry, false, envelope) then refused = true break end
    high = envelope.seq
  end
  if not high and not refused then return end
  self.statusSent[entry.url] = high or self.statusSent[entry.url]
  local states = self:_states()
  state = states[entry.url]
  if not state then return end
  if refused then
    failed(state)
  else
    state.tries, state.failing, state.at = 0, nil, 0
  end
  self:_saveStates(states)
end

-- One subscriber: in order, stopping at the first failure. Returns how many it took.
function Events:_deliverTo(entry, post)
  local types, legacy = subscriberTypes(entry)
  local sent = 0
  for _ = 1, events.PER_CALL do
    local states = self:_states()
    local state = states[entry.url]
    if not state then
      state = { cursor = self:_start(entry.url), at = 0, tries = 0 }
      states[entry.url] = state
      self:_saveStates(states)
    end
    if state.paused or state.at > seconds() then break end
    slotOf(self.dir).busyAt = os.clock()
    self:_sync()
    local _, record = self:_waiting(entry, state)
    if not record then
      if state.cursor < self.next - 1 then
        -- Nothing for it among what is left; what was dropped is still owed a word, with the next event.
        state.gap = state.gap or state.cursor < self.lost or nil
        state.cursor = self.next - 1
        self:_saveStates(states)
      end
      break
    end
    local gap = state.gap or state.cursor < self.lost
    local taken = send(post, entry, legacy, record, gap)
    -- Sending took a while: it may have been taken off the list meanwhile.
    states = self:_states()
    state = states[entry.url]
    if not state then break end
    if taken then
      state.cursor, state.tries, state.failing, state.at, state.gap = record.seq, 0, nil, 0, nil
      sent = sent + 1
    else
      failed(state)
    end
    self:_saveStates(states)
    if not taken then break end
  end
  self:_sendStatus(entry, post)
  return sent
end

function Events:_stamps()
  return stamp(self.path) .. "|" .. stamp(self.subscribersPath) .. "|" .. stamp(self.statePath)
end

--- Send what is due. post(url, body, headers) -> reply is given by tests. Returns when something is due again
-- (seconds since 1970, or nil when nothing waits), how many events were taken and how many still wait.
-- Only one program of a computer sends a journal at a time, and while one keeps it (keep) the others send
-- nothing but their own status events, which are in memory only.
function Events:deliver(post)
  if self.delivering then return self.due, 0, self.queued or 0 end
  -- Called every few seconds by a server: nothing is read when nothing changed and nothing is due.
  if not self.fresh and self.seen == self:_stamps() and (not self.due or self.due > seconds()) then
    return self.due, 0, self.queued or 0
  end
  for _, slot in pairs(self.status) do
    if slot.waiting and now() - slot.told >= events.STATUS_EVERY then
      slot.told, slot.waiting = now(), false
      self:_tell(slot.envelope)
    end
  end
  local lock = slotOf(self.dir)
  if lock.busy ~= self and held(lock.busy, lock.busyAt, events.BUSY_STALE) then
    return self.due, 0, self.queued or 0
  end
  local yields = lock.keeper ~= self and held(lock.keeper, lock.keptAt, events.KEEPER_STALE)
  if yields and next(self.status) == nil then
    self.seen = nil
    return nil, 0, 0
  end
  self.delivering = true
  lock.busy, lock.busyAt = self, os.clock()
  local ok, due, sent, waiting = pcall(function()
    if yields then
      for _, entry in ipairs(self:_subscribers()) do self:_sendStatus(entry, post or defaultPost) end
      return nil, 0, 0
    end
    self:_sync()
    local sent, waiting, due = 0, 0, nil
    for _, entry in ipairs(self:_subscribers()) do
      sent = sent + self:_deliverTo(entry, post or defaultPost)
      local state = self:_states()[entry.url]
      if state and not state.paused then
        local count = self:_waiting(entry, state)
        waiting = waiting + count
        if count > 0 then
          local at = math.max(state.at, seconds())
          if not due or at < due then due = at end
        end
      end
    end
    return due, sent, waiting
  end)
  self.delivering = false
  if lock.busy == self then lock.busy, lock.busyAt = nil, nil end
  if not ok then error(due, 0) end
  -- A program which left the journal to another looks at everything again once that one is gone.
  self.due, self.queued, self.seen = due, waiting, not yields and self:_stamps() or nil
  -- A status event held back for its five seconds is looked at again next time.
  self.fresh = false
  for _, slot in pairs(self.status) do
    if slot.waiting then self.fresh = true end
  end
  return due, sent, waiting
end

--- {journal, bytes, dropped, lag = {[url] = waiting}, paused = {[url] = true}} and the limits.
function Events:stats()
  self:_sync()
  local out = { journal = #self.records, bytes = self.size, dropped = self.dropped, lag = {}, paused = {},
    maxRecords = events.MAX_RECORDS, maxBytes = events.MAX_BYTES }
  local states = self:_states()
  for _, entry in ipairs(self:_subscribers()) do
    local state = states[entry.url]
    out.lag[entry.url] = state and self:_waiting(entry, state) or 0
    if state and state.paused then out.paused[entry.url] = true end
  end
  return out
end

---------------------------------------------------------------------------- receiving
--- A request handler for signed events. Each good one runs work({event, id, data, envelope?, gap?}) once and is
-- queued as the computer event "trunkline_hook" (event, data, id). dir keeps what was seen.
function events.receiver(key, work, dir)
  local seenFile = fs.combine(dir, "seen")
  local sourceFile = fs.combine(dir, "sources")
  local running = {}
  return function(request, response)
    local function reply(status, text)
      response.status = status
      response:setHeader("Content-Type", "text/plain")
      response:send(text)
    end
    local headers = request.headers
    local id, time = headers["x-trunkline-id"], headers["x-trunkline-time"]
    local event, given = headers["x-trunkline-event"], headers["x-trunkline-signature"]
    if request.method ~= "POST" or not (id and time and given) or type(event) ~= "string" or #event > 40
        or not event:match("^[%w_%.%-]+$") or not id:match("^%x+$") or #id > 32 or not time:match("^%d+$")
        or #request.body > events.MAX_BODY or #given ~= 64
        or not crypto().equals(given, events.signature(key, id, time, event, request.body))
        or math.abs(seconds() - tonumber(time)) > events.WINDOW then
      return reply(403, "refused")
    end
    local seen = store.readTable(seenFile, {}) or {}
    for _, other in ipairs(seen) do
      if other == id then return reply(200, "seen") end
    end
    local data = json.decode(request.body, events.MAX_BODY)
    if type(data) ~= "table" then data = {} end
    local envelope
    if data.v == 1 and data.type == event and type(data.seq) == "number" and type(data.src) == "string"
        and type(data.data) == "table" then
      envelope, data = data, data.data
    end
    local numbered = envelope and envelope.class == "critical"
    if numbered then
      local source = (store.readTable(sourceFile, {}) or {})[envelope.src]
      if source and envelope.seq <= source.seq then return reply(200, "seen") end
    end
    -- A repeat which arrives while the first is still at work is asked to come back later.
    if running[id] then return reply(503, "busy") end
    if work then
      running[id] = true
      local ok, problem = pcall(work, { event = event, id = id, data = data, envelope = envelope,
        gap = headers["x-trunkline-gap"] == "1" or nil })
      running[id] = nil
      if not ok then error(problem, 0) end
      seen = store.readTable(seenFile, {}) or {}
    end
    seen[#seen + 1] = id
    while #seen > events.MAX_SEEN do table.remove(seen, 1) end
    store.writeTable(seenFile, seen)
    if numbered then
      local sources = store.readTable(sourceFile, {}) or {}
      sources[envelope.src] = { seq = envelope.seq, at = seconds() }
      local count, oldest = 0, nil
      for name, one in pairs(sources) do
        count = count + 1
        if not oldest or one.at < sources[oldest].at then oldest = name end
      end
      if count > events.MAX_SOURCES then sources[oldest] = nil end
      store.writeTable(sourceFile, sources)
    end
    os.queueEvent("trunkline_hook", event, data, id)
    return reply(200, "ok")
  end
end

--- A web handler for this program. A POST receives signed events from another computer and runs the handlers
-- given with on(). With types (patterns), a GET lets the holder of the key pull those events:
-- events.pull does it.
function Events:handler(key, types)
  if type(key) ~= "string" or #key < 16 then return nil, "invalid", "a key of 16 characters or more" end
  local receive = events.receiver(key, function(event)
    local envelope = event.envelope or { type = "custom." .. event.event, id = event.id, data = event.data }
    envelope.gap = event.gap
    for _, one in ipairs(self.handlers) do
      if matches({ one.pattern }, envelope.type) then pcall(one.handler, copy(envelope)) end
    end
  end, self.dir)
  return function(request, response)
    if request.method ~= "GET" then return receive(request, response) end
    local query = request.query or {}
    local after, wanted = query.since or "0", query.types or ""
    local time, given = request.headers["x-trunkline-time"], request.headers["x-trunkline-signature"]
    response:setHeader("Content-Type", "application/json")
    if not types or not time or not time:match("^%d+$") or not given or #given ~= 64
        or not crypto().equals(given, events.signature(key, "pull", time, after, wanted))
        or math.abs(seconds() - tonumber(time)) > events.WINDOW then
      response.status = 403
      return response:send("{}")
    end
    local asked = {}
    for pattern in wanted:gmatch("[^,]+") do asked[#asked + 1] = pattern end
    local list, last, gap = self:since(tonumber(after), types, events.PULL_MAX)
    if not list then
      response.status = 503
      return response:send("{}")
    end
    local out = {}
    for _, envelope in ipairs(list) do
      if #asked == 0 or matches(asked, envelope.type) then out[#out + 1] = envelope end
    end
    local body = assert(json.encode({ events = json.array(out), next = last, gap = gap }))
    response:setHeader("X-Trunkline-Signature", events.signature(key, "pulled", time, after, body))
    return response:send(body)
  end
end

--- Pull from a handler made with types: list, next, gap. fetch(url, headers) -> reply is given by tests.
function events.pull(url, key, after, types, fetch)
  after = ("%.0f"):format(tonumber(after) or 0)
  local wanted = table.concat(types or {}, ",")
  local time = tostring(seconds())
  local headers = { ["X-Trunkline-Time"] = time,
    ["X-Trunkline-Signature"] = events.signature(key, "pull", time, after, wanted) }
  local address = url .. (url:find("?", 1, true) and "&" or "?") .. http.buildQuery({ since = after, types = wanted })
  fetch = fetch or function(to, given) return (http.request({ url = to, headers = given, timeout = 8 })) end
  local reply = fetch(address, headers)
  if not reply then return nil, "timeout", "no answer" end
  if reply.status ~= 200 then return nil, "denied", "refused" end
  local signature = reply.headers and reply.headers["x-trunkline-signature"]
  if type(signature) ~= "string" or not crypto().equals(signature,
      events.signature(key, "pulled", time, after, reply.body)) then
    return nil, "denied", "the answer is not signed with our key"
  end
  local data = json.decode(reply.body, events.PULL_MAX * events.MAX_CUSTOM)
  if not data or type(data.events) ~= "table" then return nil, "invalid", "not a list of events" end
  return data.events, data.next, data.gap == true
end

--- For a program which only emits, through others: returns a function which sends what is due from the journal
-- in dir, and does nothing while nobody subscribed.
function events.courier(dir)
  dir = dir or events.DIR
  local journal
  return function(post)
    if not journal then
      if not fs.exists(fs.combine(dir, "subscribers")) then return end
      journal = events.open({ dir = dir })
      if not journal then return end
    end
    return journal:deliver(post)
  end
end

--- options: dir ("/srv/events"), src (a name of this source), subscribers (file with the list).
function events.open(options)
  options = options or {}
  -- call(name, method, ...) asks a device; given by tests.
  local call = options.call or function(...) return peripheral.call(...) end
  local dir = options.dir or events.DIR
  if not fs.exists(dir) then fs.makeDir(dir) end
  local self = setmetatable({ dir = dir, path = fs.combine(dir, "journal"), wantedSrc = options.src,
    subscribersPath = options.subscribers or fs.combine(dir, "subscribers"),
    statePath = fs.combine(dir, "cursors"), handlers = {}, status = {}, statusSeq = 0, statusSent = {},
    call = call }, Events)
  local ok, code, message = self:_load()
  if not ok then return nil, code, message end
  return self
end

return events
