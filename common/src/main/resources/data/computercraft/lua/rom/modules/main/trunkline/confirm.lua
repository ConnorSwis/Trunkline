-- Trunkline: a person confirms an exact text on their phone.
-- A site calls ask(), shows the link on a page of its installed app, and the phone fetches the text from the site,
-- shows it on its own sheet and, after the person's tap, signs exactly that text with the key it made for this app.
-- Nothing here can answer for them. One file per request; failures return nil, code, message.
local net = require("trunkline.net")
local json = require("trunkline.json")
local store = require("trunkline.store")
local limit = require("trunkline.limit")

local confirm = {}

confirm.PREFIX = "trunkline-confirm-v1"
confirm.PATH = "/.trunkline/confirm/"
confirm.MAX_CHARS = 500
confirm.MAX_LINES = 12
confirm.MAX_PENDING = 256
confirm.PER_KEY = 8
confirm.MAX_ANSWERED = 256
-- How long an answered or lapsed request is remembered.
confirm.KEEP_SECONDS = 3600

local function crypto() return net.raw().crypto end
local function now() return os.epoch("utc") end
local function hex(value, length)
  return type(value) == "string" and #value == length and value:match("^[0-9a-f]+$") ~= nil
end

--- The bytes the phone signs: the phone and the site must agree on every one. The text is last, so that its
-- line breaks cannot be taken for anything else.
function confirm.message(host, id, answer, expires, text)
  return table.concat({ confirm.PREFIX, host, id, answer, ("%.0f"):format(expires), text }, "\n")
end

-- What could make the sheet show something other than what is signed: the section sign (colours), Unicode format,
-- direction, zero-width and line separator characters, and marks and fillers which print as nothing. The phone
-- refuses the same.
local UNSEEN = {
  { 0xA7, 0xA7 }, { 0xAD, 0xAD }, { 0x34F, 0x34F }, { 0x600, 0x605 }, { 0x61C, 0x61C }, { 0x6DD, 0x6DD },
  { 0x70F, 0x70F }, { 0x890, 0x891 }, { 0x8E2, 0x8E2 }, { 0x115F, 0x1160 }, { 0x17B4, 0x17B5 },
  { 0x180B, 0x180F }, { 0x200B, 0x200F }, { 0x2028, 0x202E }, { 0x2060, 0x2064 }, { 0x2066, 0x206F },
  { 0x3164, 0x3164 }, { 0xD800, 0xDFFF }, { 0xFE00, 0xFE0F }, { 0xFEFF, 0xFEFF }, { 0xFFA0, 0xFFA0 },
  { 0xFFF9, 0xFFFB }, { 0x110BD, 0x110BD }, { 0x110CD, 0x110CD }, { 0x13430, 0x1343F }, { 0x1BCA0, 0x1BCA3 },
  { 0x1D173, 0x1D17A }, { 0xE0000, 0xE0FFF },
}

--- True when a phone will show this text, else nil, "invalid", why. Nothing is cleaned: it is refused.
function confirm.checkText(text)
  local length = type(text) == "string" and utf8.len(text)
  if not length or length < 1 or length > confirm.MAX_CHARS then
    return nil, "invalid", "a text of 1 to " .. confirm.MAX_CHARS .. " characters (UTF-8)"
  end
  local lines = 1
  for _, code in utf8.codes(text) do
    if code == 10 then
      lines = lines + 1
    elseif code < 32 or code >= 127 and code <= 159 then
      return nil, "invalid", "no control characters but the line break"
    elseif code >= 0xA7 then
      for _, range in ipairs(UNSEEN) do
        if code >= range[1] and code <= range[2] then
          return nil, "invalid", ("the text may not hold U+%04X"):format(code)
        end
      end
    end
  end
  if lines > confirm.MAX_LINES then return nil, "invalid", "at most " .. confirm.MAX_LINES .. " lines" end
  return true
end

--- True when the proof (from c:result or c:take) is a real signature over what it says, by `key` when given.
-- Needs no secret and no network. Look at proof.answer and proof.text for what was agreed.
function confirm.verify(proof, key)
  if type(proof) ~= "table" or type(proof.host) ~= "string" or not hex(proof.id, 32)
      or proof.answer ~= "yes" and proof.answer ~= "no" or type(proof.expires) ~= "number"
      or type(proof.text) ~= "string" or not hex(proof.key, 64) or not hex(proof.sig, 128) then
    return nil, "invalid", "not a proof"
  end
  if key ~= nil and proof.key ~= key then return nil, "wrong_key", "signed with another key" end
  local public, sig = crypto().fromHex(proof.key), crypto().fromHex(proof.sig)
  local message = confirm.message(proof.host, proof.id, proof.answer, proof.expires, proof.text)
  if not (public and sig and crypto().ed25519Verify(public, message, sig) == true) then
    return nil, "bad_signature", "the signature does not fit"
  end
  return true
end

local Confirm = {}
Confirm.__index = Confirm

--- dir holds the requests. options.host: the site's name, as the app was installed from; false takes the name
-- each request came to (only for a server whose certificates cover its names, as trunkline.app does).
function confirm.new(dir, options)
  local host = options and options.host
  if host ~= false then
    host = type(host) == "string" and host:lower():gsub("%.$", "")
    if not host or not host:match("^[a-z0-9%-%.]+%.[a-z0-9%-]+$") or net.isAddress(host) then
      return nil, "invalid", "options.host must be the site's host name"
    end
  end
  if not fs.isDir(dir) then fs.makeDir(dir) end
  return setmetatable({ dir = dir, host = host, tries = limit.new(30, 60) }, Confirm)
end

-- Read from disk at every call, so that two objects or programs never overwrite each other.
function Confirm:_load(id)
  if not hex(id, 32) then return nil end
  local record = store.readTable(fs.combine(self.dir, id))
  if type(record) == "table" and type(record.text) == "string" and type(record.expires) == "number" then
    return record
  end
end

local function state(record)
  if record.state == "pending" and record.expires <= now() then return "expired" end
  return record.state
end

-- Forgets what is old; returns how many wait, in all and for this key. What lapsed unanswered goes at once, so
-- that visitors who never answer cannot fill the disk; an answer is kept for an hour, and of more than
-- MAX_ANSWERED the oldest go first. A "yes" of the last hour which nothing has taken yet is never one of them.
function Confirm:_sweep(key)
  local all, mine, answered, spare = 0, 0, 0, {}
  for _, name in ipairs(fs.list(self.dir)) do
    local record = self:_load(name)
    if record then
      if state(record) == "expired" or (record.answered or record.expires) + confirm.KEEP_SECONDS * 1000 <= now() then
        fs.delete(fs.combine(self.dir, name))
      elseif state(record) == "pending" then
        all = all + 1
        if key and record.key == key then mine = mine + 1 end
      else
        answered = answered + 1
        if record.state ~= "yes" or record.taken then
          spare[#spare + 1] = { name = name, at = record.answered or record.expires }
        end
      end
    end
  end
  table.sort(spare, function(a, b) return a.at < b.at end)
  for i = 1, math.min(#spare, answered - confirm.MAX_ANSWERED) do fs.delete(fs.combine(self.dir, spare[i].name)) end
  return all, mine
end

--- Returns id, link. options: key (the account's stored public key; without one any phone of this app may
-- answer, to enrol it: keep proof.key only for a visitor who has signed in another way), seconds (10 to 600,
-- default 300), next (a path of this site the phone opens afterwards). Show the link as <a href=link>.
function Confirm:ask(text, options)
  options = options or {}
  local ok, code, message = confirm.checkText(text)
  if not ok then return nil, code, message end
  local key, seconds, after = options.key, options.seconds or 300, options.next
  if key ~= nil and not hex(key, 64) then return nil, "invalid", "key: 64 hex digits" end
  if type(seconds) ~= "number" or not (seconds >= 10 and seconds <= 600) then
    return nil, "invalid", "seconds: 10 to 600"
  end
  if after ~= nil and not (type(after) == "string" and #after <= 128 and after:match("^/[!-~]*$")
      and after:sub(1, 2) ~= "//" and not after:find("\\", 1, true)) then
    return nil, "invalid", "next: a path on this site"
  end
  local all, mine = self:_sweep(key)
  if all >= confirm.MAX_PENDING or mine >= confirm.PER_KEY then return nil, "limit", "too many requests are waiting" end
  local id = crypto().toHex(crypto().randomBytes(16))
  ok, code, message = store.writeTable(fs.combine(self.dir, id),
    { state = "pending", text = text, expires = now() + math.floor(seconds * 1000), key = key, next = after })
  if not ok then return nil, code, message end
  return id, "trunkline:confirm?id=" .. id
end

local function proofOf(id, record)
  return { host = record.host, id = id, answer = record.state, expires = record.expires, text = record.text,
    key = record.signer, sig = record.sig }
end

--- "pending", "yes", "no" or "expired" (also for an unknown id), and for an answer the proof
-- {host, id, answer, expires, text, key, sig}.
function Confirm:result(id)
  local record = self:_load(id)
  if not record then return "expired" end
  local now_ = state(record)
  if now_ == "yes" or now_ == "no" then return now_, proofOf(id, record) end
  return now_
end

--- The proof of a "yes", once: only the first caller gets it, and that is written down before it is returned.
-- Else nil and "pending", "no", "expired" or "used_up".
function Confirm:take(id)
  local record = self:_load(id)
  if not record then return nil, "expired" end
  if record.state ~= "yes" then return nil, state(record) end
  local taken, code, message = store.update(fs.combine(self.dir, id), function(current)
    if current.state ~= "yes" or current.taken then return nil end
    current.taken = true
    return current
  end)
  if not taken then return nil, code == "unchanged" and "used_up" or code, message end
  return proofOf(id, taken)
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

--- Serves /.trunkline/confirm/<id>; false for any other path.
function Confirm:handle(request, response)
  local path = request.path or ""
  if path:sub(1, #confirm.PATH) ~= confirm.PATH then return false end
  local id = path:sub(#confirm.PATH + 1)
  if request.secure == false then return refuse(response, 403, "insecure") end
  if request.method ~= "GET" and request.method ~= "POST" then return refuse(response, 405, "invalid") end
  if not self.tries:take(tostring(request.remoteAddress)) then return refuse(response, 429, "rate_limited") end
  local record = self:_load(id)
  if not record then return refuse(response, 404, "invalid") end
  local now_ = state(record)
  if now_ == "expired" then return refuse(response, 410, "expired") end
  if now_ ~= "pending" then return refuse(response, 409, "answered") end
  if request.method == "GET" then
    return reply(response, 200, { ok = true, v = 1, id = id, text = record.text, expires = record.expires })
  end

  local body = json.decode(request.body, 4096)
  if not body or body.v ~= 1 or body.id ~= id or body.answer ~= "yes" and body.answer ~= "no"
      or not hex(body.key, 64) or not hex(body.sig, 128) then
    return refuse(response, 400, "invalid")
  end
  if record.key and body.key ~= record.key then return refuse(response, 403, "wrong_key") end
  local host = self.host or request.host
  local proof = { host = host, id = id, answer = body.answer, expires = record.expires, text = record.text,
    key = body.key, sig = body.sig }
  if not confirm.verify(proof) then return refuse(response, 403, "bad_signature") end
  local saved, code = store.update(fs.combine(self.dir, id), function(current)
    if current.state ~= "pending" then return nil end
    current.state, current.host, current.signer, current.sig = body.answer, host, body.key, body.sig
    current.answered = now()
    return current
  end)
  if not saved then
    if code == "unchanged" then return refuse(response, 409, "answered") end
    return refuse(response, 503, "limit")
  end
  self:_sweep()
  return reply(response, 200, { ok = true, next = record.next })
end

--- Put the phone's calls on your own https server: handlers as http.server takes them. Returns handlers.
function Confirm:mount(handlers)
  handlers[confirm.PATH] = function(request, response) self:handle(request, response) end
  return handlers
end

return confirm
