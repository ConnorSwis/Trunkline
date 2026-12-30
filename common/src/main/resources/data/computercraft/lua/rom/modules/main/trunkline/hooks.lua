-- Trunkline: tell your other computers that something happened. An event is posted to each subscriber's web
-- address, signed with a key the two of you share, with an id, and repeated until it is taken: after 5 s, 15 s,
-- 1, 5 and 10 minutes, then hourly; a subscriber which has failed for 7 days is paused (subscribe it again).
-- These are the events "custom.<name>" of trunkline.events. Failures return nil, code, message.
local events = require("trunkline.events")
local http = require("trunkline.http")
local json = require("trunkline.json")
local store = require("trunkline.store")

local hooks = {}

hooks.CONFIG = "/etc/hooks.cfg"
hooks.DIR = "/srv/hooks"
hooks.MAX_SUBSCRIBERS, hooks.MAX_BODY, hooks.MAX_SEEN = events.MAX_SUBSCRIBERS, 4096, events.MAX_SEEN
hooks.WINDOW = events.WINDOW

local function crypto() return _G.trunkline.crypto end

--- A new shared key, to give to both computers.
function hooks.key()
  return crypto().toHex(crypto().randomBytes(24))
end

--- HMAC-SHA256 over "trunkline-hook-v1", id, time, event and body, one per line, in hex.
hooks.signature = events.signature

local function validEvent(event)
  return type(event) == "string" and #event <= 32 and event:match("^[%w_%.%-]+$") ~= nil
end

function hooks.subscribers()
  return store.readTable(hooks.CONFIG, {}) or {}
end

local open = {}

local function journal()
  local key = hooks.DIR .. "\n" .. hooks.CONFIG
  local made = open[key]
  if not made then
    made = assert(events.open({ dir = hooks.DIR, subscribers = hooks.CONFIG }))
    open[key] = made
    -- Subscribers from before get their cursor now, so that the next event reaches them.
    for _, entry in ipairs(hooks.subscribers()) do made:_follow(entry.url) end
  end
  return made
end

--- Send events to a web address from now on. names: a list of events, or nil for all.
function hooks.subscribe(url, key, names)
  if not http.parseUrl(url) or type(key) ~= "string" or #key < 16 then
    return nil, "invalid", "give an address and the key of the other computer"
  end
  local made = journal()
  local list = hooks.subscribers()
  for i = #list, 1, -1 do
    if list[i].url == url then table.remove(list, i) end
  end
  if #list >= hooks.MAX_SUBSCRIBERS then return nil, "limit", "too many subscribers" end
  list[#list + 1] = { url = url, key = key, events = names }
  local ok, code, message = store.writeTable(hooks.CONFIG, list)
  if not ok then return nil, code, message end
  return made:_follow(url, true)
end

function hooks.unsubscribe(url)
  return journal():unsubscribe(url)
end

--- Queue an event for every subscriber which wants it. Returns its id. `deliver` sends; webd does it by itself.
function hooks.emit(event, data)
  if not validEvent(event) then return nil, "invalid", "an event name of letters, digits, . _ -" end
  if data ~= nil and type(data) ~= "table" then return nil, "invalid", "the data is a table" end
  local body, code, message = json.encode(next(data or {}) and data or { ok = true })
  if not body then return nil, code, message end
  if #body > hooks.MAX_BODY then return nil, "limit", "the event is too large" end
  local seq, id, problem = journal():emit("custom." .. event, data or {})
  if not seq then return nil, id, problem end
  return id
end

--- Send what is due. Returns how many were taken and how many still wait.
function hooks.deliver(post)
  local _, sent, waiting = journal():deliver(post)
  return sent, waiting
end

--- A request handler for the receiving side. Each good event runs work({event, id, data}) once, and is also
-- queued as the computer event "trunkline_hook" (event, data, id). Events of trunkline.events are taken too;
-- work then gets envelope (and gap = true when the sender had to drop some).
function hooks.receiver(key, work)
  return events.receiver(key, work, hooks.DIR)
end

return hooks
