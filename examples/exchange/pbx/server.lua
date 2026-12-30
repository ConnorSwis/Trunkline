-- Trunkline: the telephone exchange behind 'pbxd'. It registers numbers (challenge login), answers
-- INVITEs with redirects (hunt groups, forwarding, trunks) and serves a directory. It never carries a
-- call: phones talk to each other directly, so it logs who asked for whom and nothing else.
-- It can also let phones sign up for a number (SIGNUP) and carries text messages (MESSAGE), holding them
-- for a recipient who is away. Self-registered numbers are kept in <data>/signups and waiting messages in
-- <data>/messages, apart from the operator's settings, so that neither overwrites the other.
-- Besides hunt groups it holds callers in queues, offers menus, lets a group member pick up a ringing call,
-- takes the forwarding a phone asks for when it registers, and introduces fax machines to each other.
-- A queued or menu caller hears nobody: the exchange only tells their screen what is happening.
-- Transport, clock and storage paths are passed in, so it can be driven without a network.
local json = require("trunkline.json")
local auth = require("trunkline.auth")
local store = require("trunkline.store")
local logs = require("trunkline.log")
local phone = require("trunkline.phone")
local hooks = require("pbx.hook")

local pbx = {}

pbx.PORT = 5060
pbx.MAX_TARGETS = 8
pbx.MAX_CHAIN = 5

local limits = {
  accounts = 64,
  numbers = 128,
  members = 16,
  trunks = 32,
  contacts = 4,        -- devices registered to one number
  sources = 256,       -- addresses tracked for rate limits
  pending = 64,        -- login challenges waiting for a proof
  replies = 256,       -- replies remembered for retransmissions
  burst = 30,          -- datagrams per address
  rate = 10,           -- ... refilled per second
  invites = 30,        -- new calls per address and minute
  failures = 5,        -- wrong logins per address and minute before a lock of one minute
  signups = 200,       -- self-registered numbers in all
  unusedSeconds = 86400,     -- a sign-up which never logged in lasts this long
  idleSeconds = 90 * 86400,  -- ... and one which did, this long after its last login
  holdSeconds = 86400,       -- a number counts against an address this long after its last login there
  lostSeconds = 60,          -- an unused number may then be given up for the same address
  fullSeconds = 600,         -- ... and, when no numbers are left, for anyone
  signupTries = 4,     -- sign-up requests per address and minute
  text = 500,          -- bytes of UTF-8 in one message
  stored = 50,         -- waiting messages per number
  storedTotal = 400,   -- ... in all
  storedSender = 100,  -- ... from one sender
  storedOrigin = 100,  -- ... handed in by one address or one other domain
  storedBytes = 196608,-- ... text and names in all
  keepSeconds = 7 * 86400,
  messages = 20,       -- new messages per address and minute
  relayed = 120,       -- ... from another exchange, which speaks for many phones
  jobs = 32,           -- deliveries under way
  lookups = 8,         -- other exchanges being looked up, to pass messages on
  checks = 8,          -- other domains being looked up, to check who sends
  checksEach = 2,      -- ... at the request of one address
  queues = 16,
  menus = 16,
  menuDepth = 4,       -- menus passed through by one caller
  queued = 20,         -- callers waiting in one queue
  holding = 64,        -- callers in queues and menus, in all
  holdingEach = 2,     -- ... from one address
  releases = 3,        -- times a queued caller is offered to members
  ringing = 64,        -- calls remembered for pickup
  faxes = 10,          -- new faxes and receipts per address and minute
  faxJobs = 16,        -- faxes being passed to another exchange
  waiting = 32,        -- messages waiting for one such lookup
  seen = 512,          -- message ids remembered
  codes = 200,         -- activation codes not yet used
  sims = 200,          -- numbers whose login an activation code set
  codeSeconds = 7 * 86400,
  passSeconds = 72 * 3600,   -- how long a carrier's SIM pass is good for
}
pbx.limits = limits
pbx.isNumber, pbx.isDomain, pbx.parseTarget = phone.isNumber, phone.isDomain, phone.parseTarget
local isDomain = pbx.isDomain

local REPLY_SECONDS = 32
local CALL_SECONDS = 60
-- A text may wait for its reader as long as the exchange keeps it (and a day to spare).
local TEXT_SECONDS = limits.keepSeconds + 86400
local NONCE_SECONDS = 30
local SEEN_SECONDS = 600
local ANSWER_SECONDS = 4     -- after this the sender is told "stored" while delivery goes on
local DELIVER_SECONDS = 16   -- retransmissions to a recipient stop
local FORWARD_SECONDS = 10   -- and to another exchange, before the sender gives up
local MENU_SECONDS = 60      -- to press a digit
local QUEUE_SECONDS = 300    -- the longest wait, unless the queue says otherwise
local QUEUE_MAX_SECONDS = 900
local QUEUE_REPEAT = 4       -- QUEUED is repeated this often
local SILENT_SECONDS = 20    -- a waiting caller who stopped asking is gone
local ENGAGED_SECONDS = 10   -- beyond the ring time, after a member was offered a caller
local FAX_SECONDS = 300      -- life of the token a fax carries
local RECEIPT_SECONDS = 7 * 86400

pbx.SIGNUP = { enabled = false, first = 1000, last = 1999, perAddress = 2 }

---------------------------------------------------------------------------- configuration
--- True for a stored login record: salted verifier, never a password.
function pbx.isAccount(account)
  return type(account) == "table" and type(account.salt) == "string" and account.salt:match("^%x+$") ~= nil
    and #account.salt % 2 == 0 and #account.salt <= 128
    and type(account.verifier) == "string" and #account.verifier == 64 and account.verifier:match("^%x+$") ~= nil
    and type(account.iterations) == "number" and account.iterations % 1 == 0
    and account.iterations >= 1 and account.iterations <= 50000
end

--- A config with every field present; fails with a description of the first bad entry.
function pbx.normalise(config)
  if type(config) ~= "table" then return nil, "not a table" end
  local out = {}
  for key, value in pairs(config) do out[key] = value end
  out.domain = out.domain or ""
  if type(out.domain) ~= "string" or (out.domain ~= "" and not isDomain(out.domain)) then
    return nil, "domain must be a lower-case name"
  end
  out.port = out.port or pbx.PORT
  out.expires = out.expires or 120
  out.ringSeconds = out.ringSeconds or 20
  for _, field in ipairs({ { "port", 1, 65535 }, { "expires", 10, 3600 }, { "ringSeconds", 5, 45 } }) do
    local value = out[field[1]]
    if type(value) ~= "number" or value % 1 ~= 0 or value < field[2] or value > field[3] then
      return nil, field[1] .. " must be " .. field[2] .. ".." .. field[3]
    end
  end
  for _, field in ipairs({ "accounts", "numbers", "groups", "forwards", "trunks", "aliases", "suspended",
      "queues", "menus" }) do
    out[field] = out[field] or {}
    if type(out[field]) ~= "table" then return nil, field .. " must be a table" end
  end
  if out.hook ~= nil and (type(out.hook) ~= "string" or not out.hook:match("^[%w_%-][%w_%-%.]*$")) then
    return nil, "hook is the name of a file in the exchange's data directory"
  end
  if out.hookFail ~= nil and out.hookFail ~= "allow" and out.hookFail ~= "refuse" then
    return nil, 'hookFail must be "allow" or "refuse"'
  end
  if out.pickup == nil then out.pickup = false end
  if out.phoneForwards == nil then out.phoneForwards = true end
  if type(out.pickup) ~= "boolean" then return nil, "pickup must be true or false" end
  if type(out.phoneForwards) ~= "boolean" then return nil, "phoneForwards must be true or false" end
  local signup = out.signup or {}
  if type(signup) ~= "table" then return nil, "signup must be a table" end
  local wanted = {}
  for key, default in pairs(pbx.SIGNUP) do
    wanted[key] = signup[key]
    if wanted[key] == nil then wanted[key] = default end
  end
  if type(wanted.enabled) ~= "boolean" then return nil, "signup.enabled must be true or false" end
  for _, field in ipairs({ { "first", 0, 99999999 }, { "last", 0, 99999999 }, { "perAddress", 1, 16 } }) do
    local value = wanted[field[1]]
    if type(value) ~= "number" or value % 1 ~= 0 or value < field[2] or value > field[3] then
      return nil, "signup." .. field[1] .. " must be " .. field[2] .. ".." .. field[3]
    end
  end
  if wanted.first > wanted.last then return nil, "signup.first is above signup.last" end
  out.signup = wanted
  for name, account in pairs(out.accounts) do
    if not pbx.isNumber(name) or not pbx.isAccount(account) then
      return nil, "account " .. tostring(name) .. " is damaged"
    end
  end
  for number, entry in pairs(out.numbers) do
    if not pbx.isNumber(number) or type(entry) ~= "table" or not out.accounts[entry.account] then
      return nil, "number " .. tostring(number) .. " needs an existing account"
    end
  end
  for number, group in pairs(out.groups) do
    if not pbx.isNumber(number) or type(group) ~= "table" or type(group.members) ~= "table" then
      return nil, "group " .. tostring(number) .. " is damaged"
    end
    for _, member in ipairs(group.members) do
      if not pbx.parseTarget(member) then return nil, "group " .. number .. ": bad member" end
    end
  end
  for number, forward in pairs(out.forwards) do
    if not pbx.isNumber(number) or type(forward) ~= "table" or not pbx.parseTarget(forward.to)
        or (forward.when ~= "always" and forward.when ~= "fallback") then
      return nil, "forward " .. tostring(number) .. " is damaged"
    end
  end
  for prefix, trunk in pairs(out.trunks) do
    if not pbx.isNumber(prefix) or type(trunk) ~= "table" or not isDomain(trunk.domain) then
      return nil, "trunk " .. tostring(prefix) .. " is damaged"
    end
  end
  local ok, problem = pbx.checkTools(out)
  if not ok then return nil, problem end
  return out
end

local function plain(text, max)
  return type(text) == "string" and #text >= 1 and #text <= max and not text:find("[^\32-\126]")
end

--- Queues and menus: well formed, one use per number, menus no deeper than allowed and never in a circle.
function pbx.checkTools(config)
  local queues, menus = 0, 0
  for number, queue in pairs(config.queues) do
    queues = queues + 1
    if not pbx.isNumber(number) or type(queue) ~= "table" or type(queue.members) ~= "table" or #queue.members < 1
        or #queue.members > limits.members or (queue.name ~= nil and not plain(queue.name, 32))
        or (queue.wait ~= nil and (type(queue.wait) ~= "number" or queue.wait % 1 ~= 0 or queue.wait < 30
          or queue.wait > QUEUE_MAX_SECONDS)) then
      return nil, "queue " .. tostring(number) .. " is damaged"
    end
    for _, member in ipairs(queue.members) do
      if not pbx.isNumber(member) then return nil, "queue " .. number .. ": members are numbers of this exchange" end
    end
    if config.numbers[number] or config.groups[number] or config.menus[number] then
      return nil, number .. " is used twice"
    end
  end
  for number, menu in pairs(config.menus) do
    menus = menus + 1
    if not pbx.isNumber(number) or type(menu) ~= "table" or type(menu.options) ~= "table"
        or not plain(menu.text, 120) or (menu.name ~= nil and not plain(menu.name, 32)) then
      return nil, "menu " .. tostring(number) .. " is damaged"
    end
    for digit, option in pairs(menu.options) do
      local target = type(option) == "table" and pbx.parseTarget(option.to)
      if type(digit) ~= "string" or not digit:match("^%d$") or not target or target.ip
          or not plain(option.label, 32) then
        return nil, "menu " .. number .. ": bad option " .. tostring(digit)
      end
    end
    if config.numbers[number] or config.groups[number] then return nil, number .. " is used twice" end
  end
  if queues > limits.queues or menus > limits.menus then return nil, "too many queues or menus" end
  local function deep(number, depth, seen)
    if seen[number] or depth > limits.menuDepth then return true end
    seen[number] = true
    for _, option in pairs(config.menus[number].options) do
      if config.menus[option.to] and deep(option.to, depth + 1, seen) then return true end
    end
    seen[number] = nil
    return false
  end
  for number in pairs(config.menus) do
    if deep(number, 1, {}) then
      return nil, "menus may lead " .. limits.menuDepth .. " deep and never back to themselves"
    end
  end
  return true
end

--- The forwarding phones asked for: {[number] = {to, when, verifier}}.
function pbx.loadForwards(data)
  local out = {}
  local saved = store.readTable(fs.combine(data, "forwards"), {})
  for number, forward in pairs(saved or {}) do
    local target = type(forward) == "table" and pbx.parseTarget(forward.to)
    if pbx.isNumber(number) and target and not target.ip and type(forward.verifier) == "string"
        and (forward.when == "always" or forward.when == "fallback") then
      out[number] = forward
    end
  end
  return out
end

--- The domain to assume before 'pbxd init': the one this computer holds the registry key of, as after
-- netsetup, if there is exactly one.
function pbx.defaultDomain(keys)
  keys = keys or "/.trunkline/keys"
  if not fs.isDir(keys) then return "" end
  local found = {}
  for _, name in ipairs(fs.list(keys)) do
    local domain = name:match("^(.+)%.key$")
    if domain and isDomain(domain) then found[#found + 1] = domain end
  end
  return #found == 1 and found[1] or ""
end

local function count(t)
  local n = 0
  for _ in pairs(t) do n = n + 1 end
  return n
end

local function sortedKeys(t)
  local keys = {}
  for key in pairs(t) do keys[#keys + 1] = key end
  table.sort(keys)
  return keys
end
pbx.sortedKeys = sortedKeys

---------------------------------------------------------------------------- the certificate
-- Proves to phones who is calling (commerce.md 7). It needs the domain's key: where that is on this
-- computer the certificate is made, and renewed when less than a third of its life is left.
local CERT_DAYS = 30

-- The key of the domain, kept under the registered name: acme.craft speaks for phone.acme.craft.
local function domainKey(domain)
  return require("trunkline.registry").loadKey(require("trunkline.secure").domainOf(domain))
end

--- True when this computer can make the certificate and has none yet.
function pbx.canCertify(domain)
  if not pbx.isDomain(domain or "") then return false end
  local secure = require("trunkline.secure")
  return domainKey(domain) ~= nil and secure.loadCert(domain) == nil
end

--- The certificate of the exchange, renewed if it is due; nil when there is none.
function pbx.certificate(domain)
  local secure = require("trunkline.secure")
  local cert = domain ~= "" and secure.loadCert(domain) or nil
  if not cert then return nil end
  local left = cert.expires - os.epoch("utc")
  if left < CERT_DAYS * 86400000 / 3 and domainKey(domain) then
    cert = secure.newCert(domain, CERT_DAYS) or cert
    left = cert.expires - os.epoch("utc")
  end
  if left <= 0 then return nil end
  return cert
end

--- A signer for pbx.new: looks at the certificate again every minute.
function pbx.signer(domainOf)
  local secure = require("trunkline.secure")
  local cert, domain, due
  return function(purpose, payload, seconds)
    local wanted = domainOf()
    if wanted ~= domain or os.clock() >= due then
      domain, due = wanted, os.clock() + 60
      cert = pbx.certificate(wanted)
    end
    if not cert then return nil end
    payload.iss = wanted
    return (secure.sign(cert, purpose, payload, seconds))
  end
end

---------------------------------------------------------------------------- activation codes
-- One-time codes put a number on a SIM. No letters or digits which are easily mistaken for one another.
local CODE_LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

local function codeHash(code)
  local crypto = _G.trunkline.crypto
  return crypto.toHex(crypto.hmacSha256("trunkline-sim-code-v1", code))
end

local function newCode()
  local bytes = _G.trunkline.crypto.randomBytes(12)
  local out = {}
  for i = 1, 12 do
    local at = bytes:byte(i) % #CODE_LETTERS + 1
    out[i] = CODE_LETTERS:sub(at, at)
  end
  return table.concat(out)
end

local function simAccount(number) return "sim." .. number end

---------------------------------------------------------------------------- SIM cards written in a disk drive
-- trunkline.sim writes a card: the number gets a login whose password only the card holds. These change the
-- sign-up file as the admin commands do; a running pbxd reads it again by itself.

--- The first number of the sign-up range which nothing uses, or nil.
function pbx.freeNumber(config, data)
  local signups, _, problem = pbx.loadSignups(data)
  if not signups then return nil, problem end
  local waiting = {}
  for _, record in pairs(signups.codes) do waiting[record.number] = true end
  local first, last = config.signup.first, math.min(config.signup.last, config.signup.first + 9999)
  for value = first, last do
    local n = tostring(value)
    local free = not (config.numbers[n] or config.groups[n] or config.queues[n] or config.menus[n]
      or config.forwards[n] or signups.numbers[n] or signups.sims[n] or waiting[n]
      or config.accounts[simAccount(n)])
    for prefix in pairs(config.trunks) do free = free and n:sub(1, #prefix) ~= prefix end
    if free then return n end
  end
  return nil, "no free number in the sign-up range"
end

--- Gives number a new login for a card. card is the id of the card which holds it now, if any; a number which
-- something else uses is only taken with replace. Returns {number, account, domain, password} and a function
-- which takes it back and one which notes the card it went to; or nil, code, message.
function pbx.assignSim(config, data, number, options)
  options = options or {}
  if not pbx.isNumber(number) or #number > 28 then return nil, "invalid", "that is not a number for a card" end
  if config.groups[number] or config.queues[number] or config.menus[number] then
    return nil, "conflict", number .. " is a group, queue or menu"
  end
  local account = simAccount(number)
  if config.accounts[account] then return nil, "conflict", "the account " .. account .. " is taken" end
  local signups, _, problem = pbx.loadSignups(data)
  if not signups then return nil, "invalid", problem end
  local before = signups.sims[number]
  local used = config.numbers[number] or signups.numbers[number] or before
  local own = before and options.card and before.card == options.card
  if used and not own and not options.replace then
    return nil, "exists", number .. " is in use; writing it ends the login it has now"
  end
  if not before and count(signups.sims) >= limits.sims then return nil, "limit", "too many SIM numbers" end
  local crypto = _G.trunkline.crypto
  local password = crypto.toHex(crypto.randomBytes(16))
  local record, code, message = auth.register(password, 2000)
  if not record then return nil, code, message end
  record.account = account
  record.name = options.name or (before and before.name)
  record.mark = before and before.mark or crypto.toHex(crypto.randomBytes(8))
  signups.sims[number] = record
  -- A code waiting for this number would end the card's login.
  for hash, waiting in pairs(signups.codes) do
    if waiting.number == number then signups.codes[hash] = nil end
  end
  local ok, why, saving = pbx.saveSignups(data, signups)
  if not ok then return nil, "full", tostring(saving or why) end
  local function change(value)
    local now = pbx.loadSignups(data)
    if now and now.sims[number] and now.sims[number].verifier == record.verifier then
      now.sims[number] = value
      pbx.saveSignups(data, now)
    end
  end
  return { number = number, account = account, domain = config.domain, password = password },
    function() change(before) end,
    function(card)
      record.card = card
      change(record)
    end
end

--- Ends the login of number if the card with this id still holds it: after the card was blanked or rewritten.
function pbx.releaseSim(data, number, card)
  local signups = pbx.loadSignups(data)
  local record = signups and signups.sims[number]
  if not record or card == "" or record.card ~= card then return false end
  signups.sims[number] = nil
  return pbx.saveSignups(data, signups) ~= nil
end

---------------------------------------------------------------------------- what the exchange collects
local function signupPath(data) return fs.combine(data, "signups") end
-- A number which was signed up for and never logged in to.
local function unused(record)
  return record.used == false
end

local function lastActive(record)
  return tonumber(record.used) or tonumber(record.created) or 0
end

local function messageDir(data) return fs.combine(data, "messages") end

local function countsPath(data) return fs.combine(data, "counts") end

--- Calls made and texts sent by each number of this exchange: {[number] = {calls = n, texts = n}}.
function pbx.loadCounts(data)
  local out = {}
  local saved = store.readTable(countsPath(data), {})
  for number, record in pairs(saved or {}) do
    if pbx.isNumber(number) and type(record) == "table" then
      out[number] = { calls = tonumber(record.calls) or 0, texts = tonumber(record.texts) or 0 }
    end
  end
  return out
end

--- Self-registered numbers: {next = n, numbers = {[number] = record}}, and the text it was read from.
function pbx.loadSignups(data)
  local text = store.read(signupPath(data))
  if not text then return { numbers = {}, sims = {}, codes = {} }, "" end
  local value = textutils.unserialise(text)
  if type(value) ~= "table" or type(value.numbers) ~= "table" then
    return nil, text, signupPath(data) .. " is damaged"
  end
  for number, record in pairs(value.numbers) do
    if not pbx.isNumber(number) or not pbx.isAccount(record) or not pbx.isNumber(record.account) then
      value.numbers[number] = nil
    end
  end
  -- Files from before activation codes have neither table.
  if type(value.sims) ~= "table" then value.sims = {} end
  if type(value.codes) ~= "table" then value.codes = {} end
  for number, record in pairs(value.sims) do
    if not pbx.isNumber(number) or not pbx.isAccount(record) or not pbx.isNumber(record.account) then
      value.sims[number] = nil
    end
  end
  for hash, record in pairs(value.codes) do
    if type(record) ~= "table" or not pbx.isNumber(record.number) or type(record.expires) ~= "number" then
      value.codes[hash] = nil
    end
  end
  return value, text
end

function pbx.saveSignups(data, signups)
  local text = textutils.serialise(signups)
  local ok, code, message = store.writeAtomic(signupPath(data), text)
  if not ok then return nil, code, message end
  return text
end

--- Waiting messages by storage key: {id, from, to, text, sentAt, number, sender, at}.
function pbx.loadMessages(data)
  local out = {}
  local dir = messageDir(data)
  if not fs.isDir(dir) then return out end
  for _, name in ipairs(fs.list(dir)) do
    local key = name:match("^%x+$") or name:match("^%.(%x+)%.bak$") -- a replace may have been cut short
    if key then
      local record = store.readTable(fs.combine(dir, key))
      if type(record) == "table" and type(record.text) == "string" and type(record.id) == "string"
          and type(record.from) == "string" and type(record.to) == "string" and pbx.isNumber(record.number)
          and type(record.at) == "number" and (record.signed == nil or type(record.signed) == "string") then
        out[key] = record
      end
    end
  end
  return out
end

local function deleteMessage(data, key)
  if data then fs.delete(fs.combine(messageDir(data), key)) end
end

local function ordered(messages)
  local keys = {}
  for key in pairs(messages) do keys[#keys + 1] = key end
  table.sort(keys, function(a, b)
    local x, y = messages[a], messages[b]
    if x.at ~= y.at then return x.at < y.at end
    if (x.order or 0) ~= (y.order or 0) then return (x.order or 0) < (y.order or 0) end
    return a < b
  end)
  return keys
end

local function dropMessages(data, number)
  local dropped = 0
  for key, record in pairs(pbx.loadMessages(data)) do
    if number == "all" or record.number == number then
      deleteMessage(data, key)
      dropped = dropped + 1
    end
  end
  return dropped
end

--- The admin commands. Changes config in place and returns lines to show, or nil, message.
-- ask(prompt) returns a password typed twice, or nil. context.data is the daemon's data directory, needed
-- for self-registered numbers and waiting messages; those commands change files there, not config.
function pbx.admin(config, argv, ask, context)
  local command = argv[1]
  local data = context and context.data
  local signups = { numbers = {}, sims = {}, codes = {} }
  if data then
    local loaded, _, problem = pbx.loadSignups(data)
    if not loaded then return nil, problem end
    signups = loaded
  end
  local function selfRegistered(name)
    if signups.numbers[name] or signups.sims[name] then return true end
    for _, record in pairs(signups.numbers) do
      if record.account == name then return true end
    end
    return false
  end
  local function number(value)
    if not pbx.isNumber(value) then return nil, "a number is 1..32 of 0-9 A-Z a-z * # + . _ -" end
    return value
  end
  local function setPassword(account)
    local password = ask("Password for " .. account .. ": ")
    if not password then return nil, "no password set" end
    if #password < 4 or #password > 128 then return nil, "use a password of 4..128 characters" end
    local record, _, message = auth.register(password)
    if not record then return nil, tostring(message) end
    config.accounts[account] = record
    return true
  end

  local function dropCodes(n)
    for hash, record in pairs(signups.codes) do
      if record.number == n then signups.codes[hash] = nil end
    end
  end

  -- Removes self-registered numbers, with their SIM logins, codes, forwards and waiting messages.
  local function removeSignups(list)
    for _, n in ipairs(list) do
      signups.numbers[n], signups.sims[n] = nil, nil
      dropCodes(n)
    end
    local ok, code, message = pbx.saveSignups(data, signups)
    if not ok then return nil, tostring(message or code) end
    local dropped = 0
    for _, n in ipairs(list) do
      config.forwards[n] = nil
      config.suspended[n] = nil
      dropped = dropped + dropMessages(data, n)
    end
    return dropped
  end

  local function tool(name) return config.queues[name] or config.menus[name] end

  -- Changes queues or menus, and takes the change back if the whole no longer makes sense.
  local function changeTool(kind, key, value, line)
    local before = config[kind][key]
    config[kind][key] = value
    local ok, problem = pbx.checkTools(config)
    if not ok then
      config[kind][key] = before
      return nil, problem
    end
    return { line }
  end

  if command == "queue" then
    local n, problem = number(argv[2])
    if not n then return nil, problem end
    local queue = config.queues[n]
    if argv[3] == "off" then
      if not queue then return nil, "no such queue" end
      config.queues[n] = nil
      return { "Removed queue " .. n }
    elseif argv[3] == "wait" then
      local seconds = tonumber(argv[4])
      if not queue then return nil, "no such queue" end
      if not seconds or seconds % 1 ~= 0 or seconds < 30 or seconds > QUEUE_MAX_SECONDS then
        return nil, "wait is 30.." .. QUEUE_MAX_SECONDS .. " seconds"
      end
      queue.wait = seconds
      return { "Queue " .. n .. " waits at most " .. seconds .. "s" }
    end
    local members = {}
    for i = 4, #argv do members[#members + 1] = argv[i] end
    if not argv[3] or #members == 0 then return nil, "say: pbxd queue <number> <name> <member..>" end
    if selfRegistered(n) then return nil, n .. " is a number" end
    return changeTool("queues", n, { name = argv[3], members = members, wait = queue and queue.wait },
      "Queue " .. n .. " " .. argv[3] .. ": " .. table.concat(members, " "))
  elseif command == "menu" then
    local n, problem = number(argv[2])
    if not n then return nil, problem end
    local menu = config.menus[n]
    if argv[3] == "off" then
      if not menu then return nil, "no such menu" end
      config.menus[n] = nil
      return { "Removed menu " .. n }
    end
    local options = {}
    for digit, option in pairs(menu and menu.options or {}) do options[digit] = option end
    local text = menu and menu.text or "Press a number"
    local digit = argv[3]
    local line
    if digit == "text" then
      text = table.concat(argv, " ", 4)
      line = "Menu " .. n .. " says: " .. text
    elseif digit and digit:match("^%d$") then
      if argv[4] == "off" then
        options[digit] = nil
        line = "Menu " .. n .. ": " .. digit .. " removed"
      elseif argv[4] then
        local label = table.concat(argv, " ", 5)
        options[digit] = { to = argv[4], label = label ~= "" and label or argv[4] }
        line = "Menu " .. n .. ": " .. digit .. " -> " .. argv[4]
      end
    end
    if not line then return nil, "say: pbxd menu <number> <0-9> <target> [label], or text <words>, or off" end
    if selfRegistered(n) then return nil, n .. " is a number" end
    return changeTool("menus", n, { name = menu and menu.name, text = text, options = options }, line)
  elseif command == "pickup" then
    if argv[2] ~= "on" and argv[2] ~= "off" then return nil, "say: pbxd pickup on|off" end
    config.pickup = argv[2] == "on"
    return { config.pickup and "Group members may pick up with *8<number>" or "Pickup is off" }
  elseif command == "forwards" then
    if argv[2] ~= "allow" and argv[2] ~= "deny" then return nil, "say: pbxd forwards allow|deny" end
    config.phoneForwards = argv[2] == "allow"
    return { config.phoneForwards and "Phones may forward their calls" or "Forwards set on phones are ignored" }
  elseif command == "add" then
    local n, problem = number(argv[2])
    if not n then return nil, problem end
    local account = argv[3] or n
    if tool(n) then return nil, n .. " is a queue or menu" end
    if not number(account) then return nil, "an account is named like a number" end
    if config.groups[n] then return nil, n .. " is a group" end
    for _, name in ipairs({ n, account }) do
      if selfRegistered(name) then return nil, name .. " is self-registered (pbxd remove it first)" end
    end
    local existing = config.numbers[n]
    if existing and existing.account ~= account then
      return nil, n .. " belongs to account " .. existing.account .. " (pbxd remove it first)"
    end
    if not existing and count(config.numbers) >= limits.numbers then return nil, "too many numbers" end
    if not config.accounts[account] then
      if count(config.accounts) >= limits.accounts then return nil, "too many accounts" end
      local ok, message = setPassword(account)
      if not ok then return nil, message end
    end
    config.numbers[n] = existing or { account = account }
    return { "Number " .. n .. " for account " .. account }
  elseif command == "passwd" then
    local account = argv[2]
    if not config.accounts[account or ""] then return nil, "no such account" end
    local ok, message = setPassword(account)
    if not ok then return nil, message end
    return { "Password changed for " .. account }
  elseif command == "remove" then
    local n = argv[2] or ""
    local entry = config.numbers[n]
    if not entry and not signups.numbers[n] then
      -- The account name a phone asked for will do as well as its number.
      for other, record in pairs(signups.numbers) do
        if record.account == n then n = other break end
      end
    end
    if not entry and (signups.numbers[n] or signups.sims[n]) then
      local dropped, problem = removeSignups({ n })
      if not dropped then return nil, problem end
      return { "Removed self-registered " .. n .. (dropped > 0 and " and " .. dropped .. " waiting messages" or "") }
    end
    if not entry then return nil, "no such number" end
    if data then
      dropMessages(data, n)
      if signups.sims[n] then signups.sims[n] = nil end
      dropCodes(n)
      local ok, code, message = pbx.saveSignups(data, signups)
      if not ok then return nil, tostring(message or code) end
    end
    config.numbers[n] = nil
    config.forwards[n] = nil
    config.suspended[n] = nil
    local used = false
    for _, other in pairs(config.numbers) do used = used or other.account == entry.account end
    if not used then config.accounts[entry.account] = nil end
    return { "Removed " .. n .. (used and "" or " and account " .. entry.account) }
  elseif command == "suspend" or command == "resume" then
    local n = argv[2] or ""
    if not config.numbers[n] and not signups.numbers[n] and not signups.sims[n] then return nil, "no such number" end
    config.suspended[n] = command == "suspend" or nil
    return { command == "suspend" and (n .. " is suspended: no calls or texts") or (n .. " works again") }
  elseif command == "counts" then
    if not data then return nil, "no data directory" end
    local counts = pbx.loadCounts(data)
    local lines = {}
    for _, n in ipairs(sortedKeys(counts)) do
      if not argv[2] or argv[2] == n then
        lines[#lines + 1] = ("%s: %d calls, %d texts"):format(n, counts[n].calls, counts[n].texts)
      end
    end
    if #lines == 0 then lines = { "Nothing counted yet." } end
    return lines
  elseif command == "name" then
    local n = argv[2] or ""
    local entry = config.numbers[n] or config.groups[n] or tool(n)
    local signed = not entry and (signups.numbers[n] or signups.sims[n])
    if not entry and not signed then return nil, "no such number or group" end
    local name = table.concat(argv, " ", 3)
    if #name > 32 or name:find("[^\32-\126]") then return nil, "a name is up to 32 plain characters" end
    (entry or signed).name = name ~= "" and name or nil
    if signed then
      local ok, code, message = pbx.saveSignups(data, signups)
      if not ok then return nil, tostring(message or code) end
    end
    return { name ~= "" and (n .. " is listed as " .. name) or (n .. " is no longer listed") }
  elseif command == "group" then
    local n, problem = number(argv[2])
    if not n then return nil, problem end
    if config.numbers[n] or signups.numbers[n] or signups.sims[n] then
      return nil, n .. " is a number, not a free group number"
    end
    if tool(n) then return nil, n .. " is a queue or menu" end
    local members = {}
    for i = 3, #argv do
      if not pbx.parseTarget(argv[i]) then return nil, "bad member " .. argv[i] end
      members[#members + 1] = argv[i]
    end
    if #members == 0 then
      if not config.groups[n] then return nil, "no such group" end
      config.groups[n] = nil
      config.forwards[n] = nil
      return { "Removed group " .. n }
    end
    if #members > limits.members then return nil, "at most " .. limits.members .. " members" end
    local old = config.groups[n] or {}
    config.groups[n] = { members = members, mode = old.mode or "order", name = old.name, ring = old.ring }
    return { "Group " .. n .. ": " .. table.concat(members, " ") }
  elseif command == "mode" then
    local group = config.groups[argv[2] or ""]
    if not group then return nil, "no such group" end
    if argv[3] ~= "order" and argv[3] ~= "rotate" then return nil, "mode is order or rotate" end
    group.mode = argv[3]
    return { "Group " .. argv[2] .. " rings in " .. argv[3] .. " mode" }
  elseif command == "ring" then
    local seconds = tonumber(argv[2])
    if not seconds or seconds % 1 ~= 0 or seconds < 5 or seconds > 45 then return nil, "ring is 5..45 seconds" end
    if argv[3] then
      local group = config.groups[argv[3]]
      if not group then return nil, "no such group" end
      group.ring = seconds
    else
      config.ringSeconds = seconds
    end
    return { "Ring time " .. seconds .. "s" }
  elseif command == "forward" then
    local n = argv[2] or ""
    if not config.numbers[n] and not config.groups[n] and not signups.numbers[n] then
      return nil, "no such number or group"
    end
    if argv[3] == "off" then
      config.forwards[n] = nil
      return { n .. " is not forwarded" }
    end
    local when = argv[4] or "always"
    if not pbx.parseTarget(argv[3]) then return nil, "bad target: number, number@domain or ip:address" end
    if when ~= "always" and when ~= "fallback" then return nil, "say always or fallback" end
    config.forwards[n] = { to = argv[3], when = when }
    return { n .. " forwards to " .. argv[3] .. " (" .. when .. ")" }
  elseif command == "trunk" then
    local prefix, problem = number(argv[2])
    if not prefix then return nil, problem end
    if argv[3] == "off" then
      if not config.trunks[prefix] then return nil, "no such trunk" end
      config.trunks[prefix] = nil
      return { "Removed trunk " .. prefix }
    end
    if not isDomain(argv[3]) then return nil, "give the other exchange's domain" end
    if not config.trunks[prefix] and count(config.trunks) >= limits.trunks then return nil, "too many trunks" end
    local strip = argv[4] ~= "keep"
    config.trunks[prefix] = { domain = argv[3], strip = strip }
    return { "Numbers starting " .. prefix .. " go to " .. argv[3] .. (strip and " (prefix removed)" or "") }
  elseif command == "alias" then
    local alias = argv[2]
    if not isDomain(alias) then return nil, "give a domain" end
    if argv[3] == "off" then config.aliases[alias] = nil else config.aliases[alias] = true end
    return { "Aliases: " .. table.concat(sortedKeys(config.aliases), " ") }
  elseif command == "code" or command == "replace" then
    -- A one-time code which puts the number on a SIM; 'replace' first ends the present login.
    if not data then return nil, "no data directory" end
    local n, problem = number(argv[2])
    if not n then return nil, problem end
    if #n > 28 then return nil, "activation codes are for numbers of up to 28 characters" end
    if config.groups[n] or tool(n) then return nil, n .. " is a group, queue or menu" end
    local account = simAccount(n)
    if config.accounts[account] then return nil, "the account " .. account .. " is taken" end
    local exists = config.numbers[n] or signups.numbers[n] or signups.sims[n]
    if command == "replace" and not exists then return nil, "no such number" end
    local now = context.now or os.epoch("utc") / 1000
    for hash, record in pairs(signups.codes) do
      if record.number == n or record.expires <= now then signups.codes[hash] = nil end
    end
    if count(signups.codes) >= limits.codes then return nil, "too many codes are waiting to be used" end
    if not signups.sims[n] and count(signups.sims) >= limits.sims then return nil, "too many SIM numbers" end
    if command == "replace" then
      -- A login nobody has the password of, so that the old SIM and every registration end now.
      local crypto = _G.trunkline.crypto
      signups.sims[n] = { salt = crypto.toHex(crypto.randomBytes(16)), iterations = 1,
        verifier = crypto.toHex(crypto.randomBytes(32)), account = account,
        name = signups.sims[n] and signups.sims[n].name, mark = signups.sims[n] and signups.sims[n].mark }
    end
    local code = newCode()
    signups.codes[codeHash(code)] = { number = n, expires = math.floor(now) + limits.codeSeconds }
    local ok, why, message = pbx.saveSignups(data, signups)
    if not ok then return nil, tostring(message or why) end
    local lines = { (command == "replace" and "The old SIM of " or "Activation code for ") .. n
        .. (command == "replace" and " no longer works. New code:" or ":"),
      code:sub(1, 4) .. "-" .. code:sub(5, 8) .. "-" .. code:sub(9, 12),
      "One use, " .. math.floor(limits.codeSeconds / 86400) .. " days. Give it to the customer only." }
    return lines
  elseif command == "signup" then
    local signup = config.signup
    if argv[2] == "on" or argv[2] == "off" then
      signup.enabled = argv[2] == "on"
    elseif argv[2] == "range" then
      local first, last = tonumber(argv[3]), tonumber(argv[4])
      if not first or not last or first % 1 ~= 0 or last % 1 ~= 0 or first < 0 or last > 99999999 or first > last then
        return nil, "say: pbxd signup range 1000 1999"
      end
      signup.first, signup.last = first, last
    elseif argv[2] == "limit" then
      local limit = tonumber(argv[3])
      if not limit or limit % 1 ~= 0 or limit < 1 or limit > 16 then return nil, "the limit is 1..16 numbers" end
      signup.perAddress = limit
    elseif argv[2] then
      return nil, "say: pbxd signup on|off|range|limit"
    end
    return { "Sign-up " .. (signup.enabled and "open" or "closed"),
      ("Numbers %d to %d"):format(signup.first, signup.last),
      signup.perAddress .. " per computer" }
  elseif command == "signups" then
    if argv[2] == "clear" then
      if argv[3] ~= "all" and argv[3] ~= "unused" then return nil, "say: pbxd signups clear unused|all" end
      local list = {}
      for n, record in pairs(signups.numbers) do
        if argv[3] == "all" or unused(record) then list[#list + 1] = n end
      end
      if #list > 0 then
        local dropped, problem = removeSignups(list)
        if not dropped then return nil, problem end
      end
      return { "Removed " .. #list .. " self-registered numbers" }
    elseif argv[2] then
      return nil, "say: pbxd signups [clear unused|all]"
    end
    local lines = {}
    for _, n in ipairs(sortedKeys(signups.numbers)) do
      local record = signups.numbers[n]
      lines[#lines + 1] = n .. " " .. tostring(record.address or "?") .. " " .. (record.name or "")
        .. (record.account ~= n and (" account " .. record.account) or "")
        .. (unused(record) and " (never used)" or "")
    end
    if #lines == 0 then lines = { "Nobody has signed up." } end
    return lines
  elseif command == "messages" then
    if not data then return nil, "no data directory" end
    local messages = pbx.loadMessages(data)
    if argv[2] == "clear" then
      if argv[3] ~= "all" and not pbx.isNumber(argv[3]) then return nil, "say: pbxd messages clear <number>|all" end
      return { "Removed " .. dropMessages(data, argv[3]) .. " messages" }
    elseif argv[2] == "delete" then
      local found = {}
      for key in pairs(messages) do
        if argv[3] and #argv[3] >= 4 and key:sub(1, #argv[3]) == argv[3] then found[#found + 1] = key end
      end
      if #found ~= 1 then return nil, "give the code shown by 'pbxd messages'" end
      deleteMessage(data, found[1])
      return { "Removed 1 message" }
    elseif argv[2] then
      return nil, "say: pbxd messages [clear|delete]"
    end
    -- Who and how big, never what was written.
    local lines = {}
    for _, key in ipairs(ordered(messages)) do
      local record = messages[key]
      lines[#lines + 1] = key:sub(1, 6) .. " " .. record.from .. " > " .. record.number .. " (" .. #record.text .. " B)"
    end
    if #lines == 0 then lines = { "No messages are waiting." } end
    return lines
  elseif command == "list" then
    local lines = { "Domain: " .. (config.domain ~= "" and config.domain or "(none)") }
    for _, n in ipairs(sortedKeys(config.numbers)) do
      local entry = config.numbers[n]
      lines[#lines + 1] = n .. " (" .. entry.account .. ") " .. (entry.name or "")
        .. (config.suspended[n] and " (suspended)" or "")
    end
    for _, n in ipairs(sortedKeys(config.suspended)) do
      if not config.numbers[n] then lines[#lines + 1] = n .. " (suspended)" end
    end
    for _, n in ipairs(sortedKeys(config.groups)) do
      local group = config.groups[n]
      lines[#lines + 1] = "group " .. n .. " " .. group.mode .. ": " .. table.concat(group.members, " ")
    end
    for _, n in ipairs(sortedKeys(config.forwards)) do
      local forward = config.forwards[n]
      lines[#lines + 1] = "forward " .. n .. " -> " .. forward.to .. " " .. forward.when
    end
    local asked = data and pbx.loadForwards(data) or {}
    for _, n in ipairs(sortedKeys(asked)) do
      if config.phoneForwards and not config.forwards[n] then
        lines[#lines + 1] = "forward " .. n .. " -> " .. asked[n].to .. " " .. asked[n].when .. " (phone)"
      end
    end
    for _, n in ipairs(sortedKeys(config.queues)) do
      local queue = config.queues[n]
      lines[#lines + 1] = "queue " .. n .. " " .. (queue.name or "") .. ": " .. table.concat(queue.members, " ")
        .. " (" .. (queue.wait or QUEUE_SECONDS) .. "s)"
    end
    for _, n in ipairs(sortedKeys(config.menus)) do
      local menu = config.menus[n]
      lines[#lines + 1] = "menu " .. n .. ": " .. menu.text
      for _, digit in ipairs(sortedKeys(menu.options)) do
        lines[#lines + 1] = "  " .. digit .. " -> " .. menu.options[digit].to .. " " .. menu.options[digit].label
      end
    end
    lines[#lines + 1] = "pickup " .. (config.pickup and "on" or "off") .. ", phone forwards "
      .. (config.phoneForwards and "allowed" or "denied")
    for _, prefix in ipairs(sortedKeys(config.trunks)) do
      local trunk = config.trunks[prefix]
      lines[#lines + 1] = "trunk " .. prefix .. " -> " .. trunk.domain .. (trunk.strip and "" or " keep")
    end
    for _, n in ipairs(sortedKeys(signups.sims)) do
      lines[#lines + 1] = "SIM " .. n .. (config.suspended[n] and " (suspended)" or "")
    end
    lines[#lines + 1] = "sign-up " .. (config.signup.enabled and "open" or "closed") .. ", "
      .. count(signups.numbers) .. " signed up"
    return lines
  end
  return nil, "unknown command " .. tostring(command)
end

---------------------------------------------------------------------------- server
local Server = {}
Server.__index = Server

--- Options: data directory, send(address, port, text), clock() in seconds, resolve(domain, done) which
-- calls done with the {address, port} list of that domain's exchange (without it, only local messages).
function pbx.new(config, options)
  local normal, message = pbx.normalise(config)
  if not normal then return nil, "invalid", message end
  local self = setmetatable({
    send = options.send,
    introduce = options.introduce, -- introduce(address, port, text): tells a phone who is about to call it
    clock = options.clock or function() return os.epoch("utc") / 1000 end,
    data = options.data,
    resolve = options.resolve,
    sign = options.sign,
    records = options.records, -- a trunkline.cdr store, when this exchange keeps call records
    events = options.events, -- a trunkline.events journal for text.accepted and text.delivered
    verifyMember = options.verifyMember, -- function(account, server, nonce, proof, done(good, code))
    memberPeople = {}, memberNames = {}, checkingMembers = {},          -- function(purpose, payload, seconds) -> token, with the domain's certificate
    registrations = {},
    readers = {},                 -- phone programs which take messages, by number
    signups = { numbers = {}, sims = {}, codes = {} }, signupText = "",
    passes = {},                  -- the last SIM pass made for a number
    counts = {}, countsDirty = false,
    stored = {}, order = 0,       -- waiting messages
    jobs = {}, jobCount = 0,      -- messages being delivered or passed on
    out = {},                     -- datagrams waiting for an OK
    seen = {}, seenOrder = {},
    lookups = 0,
    checking = {}, checks = 0,    -- other domains being looked up
    pending = {}, pendingOrder = {},
    replies = {}, replyOrder = {},
    sources = {}, sourceCount = 0,
    rotate = {},
    phoneForwards = {},
    holding = {}, holdingOrder = {}, -- callers in a queue or menu
    released = {},                -- queued callers offered to members, who may come back
    engaged = {},                 -- members just offered a caller, until when
    ringing = {},                 -- calls which may still be ringing, for pickup
    pickups = {},                 -- redirects to send for a pickup
    faxOut = {}, faxCount = 0,    -- faxes passed to another exchange
    faxChecks = {},               -- lookups for faxes from other exchanges
    counters = { calls = 0, refused = 0, registrations = 0, failedLogins = 0, dropped = 0,
      signups = 0, messages = 0 },
    recent = {},
    dirty = false,
  }, Server)
  self.base = normal
  self.config = self:_merge(normal)
  self.secret = _G.trunkline.crypto.randomBytes(32)
  if self.data then
    local saved, _, problem = store.readTable(fs.combine(self.data, "registrations"), {})
    if not saved then return nil, "invalid", problem end
    self.registrations = saved
    self.callLog = logs.open(fs.combine(self.data, "calls.log"), { maxBytes = 8192 })
    self.eventLog = logs.open(fs.combine(self.data, "pbxd.log"), { maxBytes = 8192 })
    local signups, text, why = pbx.loadSignups(self.data)
    if not signups then return nil, "invalid", why end
    self.signups, self.signupText = signups, text
    self.config = self:_merge(normal)
    self.counts = pbx.loadCounts(self.data)
    self.stored = pbx.loadMessages(self.data)
    for _, record in pairs(self.stored) do self.order = math.max(self.order, record.order or 0) end
    self.phoneForwards = pbx.loadForwards(self.data)
  end
  self.hook = hooks.new({ data = self.data, clock = self.clock, log = function(line) self:_event(line) end })
  self.hook:refresh(self.config.hook, self.config.hookFail)
  self:_dropForwards()
  self:_dropOrphans()
  self:_prune()
  return self
end

function Server:serverName()
  return self.config.domain ~= "" and self.config.domain or "pbx"
end

-- The operator's settings with the self-registered numbers added. The operator's entries win.
function Server:_merge(base)
  local out = {}
  for key, value in pairs(base) do out[key] = value end
  out.accounts, out.numbers = {}, {}
  for name, account in pairs(base.accounts) do out.accounts[name] = account end
  for number, entry in pairs(base.numbers) do out.numbers[number] = entry end
  for number, record in pairs(self.signups.numbers) do
    if not out.numbers[number] and not base.groups[number] and not base.queues[number]
        and not base.menus[number] and not out.accounts[record.account] then
      out.accounts[record.account] = { salt = record.salt, verifier = record.verifier,
        iterations = record.iterations }
      out.numbers[number] = { account = record.account, name = record.name, signup = true }
    end
  end
  -- A SIM's login takes the place of whatever the number had before.
  for number, record in pairs(self.signups.sims or {}) do
    if not base.groups[number] and not base.queues[number] and not base.menus[number]
        and not base.accounts[record.account] then
      local entry = out.numbers[number]
      out.accounts[record.account] = { salt = record.salt, verifier = record.verifier,
        iterations = record.iterations }
      out.numbers[number] = { account = record.account, name = entry and entry.name or record.name,
        signup = entry and entry.signup }
    end
  end
  -- Members of the domain, after the operator's and the self-registered ones, which win on the same name.
  for name, person in pairs(self.memberPeople or {}) do
    local number = person.number
    if person.on and person.salt and number and pbx.isNumber(number) and not out.accounts[name]
        and not out.numbers[number] and not base.groups[number] and not base.queues[number]
        and not base.menus[number] then
      out.accounts[name] = { salt = person.salt, iterations = person.iterations, member = true,
        verifier = "member:" .. tostring(person.tag) }
      out.numbers[number] = { account = name, name = person.display, member = true }
    end
  end
  return out
end

--- The people a members client has heard of. A suspended one loses number and registration at once.
function Server:setMembers(people)
  self.memberPeople, self.memberNames = people, {}
  for name in pairs(people) do self.memberNames[name] = true end
  return self:apply(self.base)
end

--- Takes a changed configuration; registrations which it no longer allows are dropped, as are the
-- waiting messages of numbers which are gone.
function Server:apply(config)
  local normal, message = pbx.normalise(config)
  if not normal then return nil, "invalid", message end
  local old = self.config
  self.base = normal
  normal = self:_merge(normal)
  self.config = normal
  for number in pairs(self.registrations) do
    local entry, before = normal.numbers[number], old.numbers[number]
    local account = entry and normal.accounts[entry.account]
    local previous = before and old.accounts[before.account]
    if not account or not previous or account.verifier ~= previous.verifier then
      self.registrations[number] = nil
      self.dirty = true
    end
  end
  for number in pairs(self.readers) do
    local entry, before = normal.numbers[number], old.numbers[number]
    local account = entry and normal.accounts[entry.account]
    local previous = before and old.accounts[before.account]
    if not account or not previous or account.verifier ~= previous.verifier then self.readers[number] = nil end
  end
  self:_dropForwards()
  self:_dropOrphans()
  return true
end

-- A phone's forwarding ends with its number or its password.
function Server:_dropForwards()
  local changed = false
  for number, forward in pairs(self.phoneForwards) do
    local entry = self.config.numbers[number]
    local account = entry and self.config.accounts[entry.account]
    if not account or account.verifier ~= forward.verifier then
      self.phoneForwards[number] = nil
      changed = true
    end
  end
  if changed then self:_saveForwards() end
end

function Server:_saveForwards()
  if not self.data then return end
  local ok, _, problem = store.writeTable(fs.combine(self.data, "forwards"), self.phoneForwards)
  if not ok then self:_event("ERROR cannot save forwards: " .. tostring(problem)) end
end

--- What a number forwards to: the operator's setting wins, then the phone's own if that is allowed.
function Server:forwardOf(number)
  local set = self.config.forwards[number]
  if set then return set end
  return self.config.phoneForwards and self.phoneForwards[number] or nil
end

-- True when forwarding number to the target would lead back to it, or through too many numbers.
function Server:_circle(number, to)
  local seen = { [number] = true }
  local function walk(text, depth)
    local target = pbx.parseTarget(text)
    if not target or target.ip or not self:_local(target.domain) then return false end
    local n = target.number
    if seen[n] or depth > pbx.MAX_CHAIN then return true end
    seen[n] = true
    local forward, group = self:forwardOf(n), self.config.groups[n]
    if forward and walk(forward.to, depth + 1) then return true end
    for _, member in ipairs(group and group.members or {}) do
      if walk(member, depth + 1) then return true end
    end
    seen[n] = nil
    return false
  end
  return walk(to, 1)
end

-- REGISTER features from a phone which has just proved who it is. Returns what now holds.
function Server:_features(number, features)
  local out = { allowed = self.config.phoneForwards }
  local wanted = features.forward
  local before = self.phoneForwards[number]
  if wanted == nil then
    self.phoneForwards[number] = nil
  elseif type(wanted) ~= "table" then
    out.refused = "invalid"
  else
    local target = pbx.parseTarget(wanted.to)
    local when = wanted.when
    if not target or target.ip or (when ~= "always" and when ~= "fallback") then
      out.refused = "invalid"
    elseif not self.config.phoneForwards then
      out.refused = "denied"
    elseif self.config.forwards[number] then
      out.refused = "operator"
    elseif self:_circle(number, wanted.to) then
      out.refused = "loop"
    else
      local account = self.config.accounts[self.config.numbers[number].account]
      self.phoneForwards[number] = { to = wanted.to, when = when, verifier = account.verifier }
    end
  end
  local after = self.phoneForwards[number]
  if (before and (before.to .. before.when)) ~= (after and (after.to .. after.when)) then self:_saveForwards() end
  local set = self:forwardOf(number)
  if set then out.forward = { to = set.to, when = set.when } end
  return out
end

function Server:_dropOrphans()
  for key, record in pairs(self.stored) do
    if not self.config.numbers[record.number] then self:_forget(key) end
  end
end

function Server:_forget(key)
  self.stored[key] = nil
  deleteMessage(self.data, key)
end

-- Picks up what 'pbxd remove' and 'pbxd messages' did from another tab.
function Server:_reread()
  if not self.data then return end
  local text = store.read(signupPath(self.data)) or ""
  if text ~= self.signupText then
    local signups, _, problem = pbx.loadSignups(self.data)
    if signups then
      self.signups, self.signupText = signups, text
      self:apply(self.base)
    elseif problem ~= self.problem then
      self.problem = problem
      self:_event("ERROR " .. tostring(problem))
    end
  end
  -- One listing, not a question per message.
  if next(self.stored) then
    local dir, there = messageDir(self.data), {}
    for _, name in ipairs(fs.isDir(dir) and fs.list(dir) or {}) do there[name] = true end
    for key in pairs(self.stored) do
      if not there[key] then self.stored[key] = nil end
    end
  end
end

function Server:_event(line)
  if self.eventLog then self.eventLog:write(math.floor(self.clock()) .. " " .. line) end
end

function Server:_prune()
  local now = self.clock()
  for _, list in ipairs({ self.registrations, self.readers }) do
    for number, contacts in pairs(list) do
      for i = #contacts, 1, -1 do
        if contacts[i].expires <= now or not self.config.numbers[number] then
          table.remove(contacts, i)
          if list == self.registrations then self.dirty = true end
        end
      end
      if #contacts == 0 then list[number] = nil end
    end
  end
  for key, record in pairs(self.stored) do
    if now - record.at >= limits.keepSeconds then self:_forget(key) end
  end
end

function Server:_saveSignups()
  if not self.data then return true end
  local text, _, problem = pbx.saveSignups(self.data, self.signups)
  if not text then return nil, problem end
  self.signupText = text
  return true
end

-- Gives up numbers which nobody uses. One the operator has forwarded is kept.
function Server:_expireSignups()
  local now, gone = self.clock(), {}
  for number, record in pairs(self.signups.numbers) do
    local limit = unused(record) and limits.unusedSeconds or limits.idleSeconds
    -- A suspended number stays, or signing up again would lift the suspension.
    if now - lastActive(record) >= limit and not self.base.forwards[number] and not self.base.suspended[number] then
      gone[#gone + 1] = number
    end
  end
  if #gone == 0 then return end
  for _, number in ipairs(gone) do
    self.signups.numbers[number], self.signups.sims[number] = nil, nil
    if self.records then self.records:release(number) end
  end
  local ok, problem = self:_saveSignups()
  if not ok then self:_event("ERROR cannot save sign-ups: " .. tostring(problem)) end
  self:apply(self.base)
  for _, number in ipairs(gone) do self:_event("EXPIRED " .. number) end
end

-- A self-registered number has logged in: it is in use, and at this address now.
function Server:_used(number, address)
  self:_reread()
  local record, now = self.signups.numbers[number], self.clock()
  if not record or (type(record.used) == "number" and record.address == address and now - record.used < 3600) then
    return
  end
  record.used, record.address = math.floor(now), address
  local ok, problem = self:_saveSignups()
  if not ok then self:_event("ERROR cannot save sign-ups: " .. tostring(problem)) end
end

-- The number of this exchange a sender speaks for: the one claimed if it is registered at the address, else
-- whichever is (ip:, or a foreign form, must not escape suspension). nil for a stranger.
function Server:_identity(claim, address, port)
  local now = self.clock()
  local claimed = claim and claim.number and self:_local(claim.domain) and self.config.numbers[claim.number]
    and claim.number
  local found, rank
  for _, list in ipairs({ self.registrations, self.readers }) do
    for number, contacts in pairs(list) do
      for _, contact in ipairs(contacts) do
        if contact.address == address and contact.expires > now then
          if number == claimed then return number end
          local mine = (contact.port == port and 2 or 0) + (self.config.suspended[number] and 1 or 0)
          if not rank or mine > rank or (mine == rank and number < found) then found, rank = number, mine end
        end
      end
    end
  end
  return found
end

-- A party as the hook is told of it: the number and true if it is ours, else number@domain.
function Server:_party(text)
  local target = pbx.parseTarget(text)
  if not target or not target.number then return text, false end
  if self:_local(target.domain) then return target.number, true end
  return target.number .. "@" .. target.domain, false
end

function Server:_tellHook()
  local hook = self.hook
  hook:refresh(self.config.hook, self.config.hookFail)
  if not hook:listens() then return end
  local current = {}
  for number in pairs(self.config.numbers) do current[number] = self:_holder(number) end
  hook:numbers(current)
  if self.records then
    hook:calls(self.records, function(row)
      local from, ours = self:_party(row.from)
      return { id = row.call, kind = "call", from = ours and self.config.numbers[from] and from or nil,
        to = (self:_party(row.to)), seconds = row.talkSec + row.heldSec }
    end)
  end
  hook:deliver()
end

--- Housekeeping: expiry, retransmissions, and changes made by the admin commands. Call it twice a second.
function Server:tick()
  local now = self.clock()
  self:_reread()
  self:_expireSignups()
  self:_prune()
  self:_retransmit()
  self:_serveHolding()
  self:_servePickups()
  self:_retransmitFaxes()
  if self.records then self.records:tick() end
  self:_tellHook()
  for key, record in pairs(self.released) do
    if record.expires <= now then self.released[key] = nil end
  end
  for number, untilTime in pairs(self.engaged) do
    if untilTime <= now then self.engaged[number] = nil end
  end
  while self.ringing[1] and self.ringing[1].expires <= now do table.remove(self.ringing, 1) end
  while self.seenOrder[1] and (not self.seen[self.seenOrder[1]] or self.seen[self.seenOrder[1]].expires <= now) do
    self.seen[table.remove(self.seenOrder, 1)] = nil
  end
  for _, tables in ipairs({ { self.pending, self.pendingOrder }, { self.replies, self.replyOrder } }) do
    local map, order = tables[1], tables[2]
    while order[1] and (not map[order[1]] or map[order[1]].expires <= now) do
      map[table.remove(order, 1)] = nil
    end
  end
  for address, source in pairs(self.sources) do
    if now - source.seen > 120 and source.locked <= now then
      self.sources[address] = nil
      self.sourceCount = self.sourceCount - 1
    end
  end
  self:flush()
end

function Server:_tally(number, what)
  if not number or not self.config.numbers[number] then return end
  local record = self.counts[number] or { calls = 0, texts = 0 }
  record[what] = record[what] + 1
  self.counts[number] = record
  self.countsDirty = true
end

function Server:flush()
  if self.records then self.records:flush() end
  if self.countsDirty and self.data then
    for number in pairs(self.counts) do
      if not self.config.numbers[number] then self.counts[number] = nil end
    end
    local ok, _, message = store.writeTable(countsPath(self.data), self.counts)
    if ok then self.countsDirty = false
    else self:_event("ERROR cannot save counts: " .. tostring(message)) end
  end
  if not self.dirty or not self.data then return true end
  local ok, code, message = store.writeTable(fs.combine(self.data, "registrations"), self.registrations)
  if ok then self.dirty = false
  else self:_event("ERROR cannot save registrations: " .. tostring(message)) end
  return ok, code, message
end

local function remember(map, order, max, key, value)
  if not map[key] then
    if #order >= max then map[table.remove(order, 1)] = nil end
    order[#order + 1] = key
  end
  map[key] = value
end

function Server:_source(address)
  local now = self.clock()
  local source = self.sources[address]
  if not source then
    if self.sourceCount >= limits.sources then
      local oldest, seen
      for other, record in pairs(self.sources) do
        if record.locked <= now and (not seen or record.seen < seen) then oldest, seen = other, record.seen end
      end
      if not oldest then return nil end
      self.sources[oldest] = nil
      self.sourceCount = self.sourceCount - 1
    end
    source = { tokens = limits.burst, seen = now, invites = {}, failures = {}, signups = {}, messages = {},
      faxes = {}, locked = 0 }
    self.sources[address] = source
    self.sourceCount = self.sourceCount + 1
  end
  source.tokens = math.min(limits.burst, source.tokens + (now - source.seen) * limits.rate)
  source.seen = now
  return source
end

local function recentCount(times, now)
  while times[1] and now - times[1] >= 60 do table.remove(times, 1) end
  return #times
end

local function reply(request, method, fields)
  local out = { v = 1, m = method, call = request.call, seq = request.seq, re = request.m }
  for key, value in pairs(fields or {}) do out[key] = value end
  return out
end

local function refuse(request, code, message)
  return reply(request, "ERROR", { code = code, message = message })
end

--- The registered contacts of a number, newest first.
function Server:contacts(number)
  local out, now = {}, self.clock()
  for _, contact in ipairs(self.registrations[number] or {}) do
    if contact.expires > now then out[#out + 1] = contact end
  end
  return out
end

function Server:_local(domain)
  return domain == nil or (self.config.domain ~= "" and domain == self.config.domain)
    or self.config.aliases[domain] == true
end

---------------------------------------------------------------------------- registration
local function hex(bytes)
  return _G.trunkline.crypto.toHex(bytes)
end

function Server:_register(message, address, port, source)
  local now = self.clock()
  if source.locked > now then return refuse(message, "rate_limited", "too many wrong passwords; wait a minute") end
  local from = pbx.parseTarget(message.from)
  local account = message.account
  if not from or not from.number or not pbx.isNumber(account) then return refuse(message, "invalid") end
  if not self:_local(from.domain) then return refuse(message, "not_found", "not a domain of this exchange") end
  local key = address .. "|" .. port .. "|" .. message.call

  if message.proof == nil then
    -- Unknown accounts get a stable made-up salt, so that names cannot be probed.
    local record = self.config.accounts[account]
    local nonce = auth.nonce()
    remember(self.pending, self.pendingOrder, limits.pending, key,
      { nonce = nonce, account = account, number = from.number, expires = now + NONCE_SECONDS })
    return reply(message, "CHALLENGE", {
      salt = record and record.salt or hex(_G.trunkline.crypto.hmacSha256(self.secret, account):sub(1, 16)),
      iterations = record and record.iterations or auth.ITERATIONS,
      nonce = nonce,
      server = self:serverName(),
    })
  end

  local challenge = self.pending[key]
  self.pending[key] = nil -- single use, whatever happens next
  if not challenge or challenge.expires <= now or challenge.nonce ~= message.nonce
      or challenge.account ~= account or challenge.number ~= from.number then
    return refuse(message, "expired", "ask for a new challenge")
  end
  local record = self.config.accounts[account]
  if record and record.member then
    return self:_registerMember(message, address, port, source, from, account, challenge)
  end
  local good = record ~= nil and auth.check(record.verifier, "phone", self:serverName(), account,
    challenge.nonce, message.proof)
  return self:_registered(message, address, port, source, from, account, good)
end

-- The members server has the password, so the answer is sent when it has spoken.
function Server:_registerMember(message, address, port, source, from, account, challenge)
  local key = table.concat({ address, port, message.call, message.seq, message.m }, "|")
  if self.checkingMembers[key] or not self.verifyMember then return nil end
  self.checkingMembers[key] = true
  self.verifyMember(account, self:serverName(), challenge.nonce, message.proof, function(good, code)
    self.checkingMembers[key] = nil
    local answer, registered
    if not good and code ~= "denied" then
      answer = refuse(message, code == "rate_limited" and code or "unreachable",
        "the members server is not answering")
    else
      answer, registered = self:_registered(message, address, port, source, from, account, good)
    end
    local text = json.encode(answer)
    if not text then return end
    remember(self.replies, self.replyOrder, limits.replies, key,
      { text = text, expires = self.clock() + REPLY_SECONDS })
    self.send(address, port, text)
    if registered then self:_flush(registered, address, port) end
  end)
  return nil
end

function Server:_registered(message, address, port, source, from, account, good)
  local now = self.clock()
  local entry = self.config.numbers[from.number]
  if not good or not entry or entry.account ~= account then
    self.counters.failedLogins = self.counters.failedLogins + 1
    recentCount(source.failures, now)
    source.failures[#source.failures + 1] = now
    if #source.failures >= limits.failures then
      source.locked, source.failures = now + 60, {}
    end
    self:_event(("DENIED register %s account %s from %s"):format(from.number, account, address))
    return refuse(message, "denied", "wrong account, password or number")
  end

  -- A phone program registers with use="messages": it reads texts and is never rung.
  local list = message.use == "messages" and self.readers or self.registrations
  -- One device has one number here: a new registration replaces its old one.
  for number, contacts in pairs(list) do
    for i = #contacts, 1, -1 do
      if contacts[i].address == address and contacts[i].port == port then table.remove(contacts, i) end
    end
    if #contacts == 0 then list[number] = nil end
  end
  -- It moved to another network and says where it was: what it registered from there goes at once. Only
  -- numbers of the account which has just proved itself.
  if type(message.was) == "string" and #message.was <= 15 and message.was ~= address then
    for number, contacts in pairs(list) do
      local owner = self.config.numbers[number]
      if owner and owner.account == account then
        for i = #contacts, 1, -1 do
          if contacts[i].address == message.was and contacts[i].port == port then table.remove(contacts, i) end
        end
        if #contacts == 0 then list[number] = nil end
      end
    end
  end
  local contacts = list[from.number] or {}
  list[from.number] = contacts
  table.insert(contacts, 1, { address = address, port = port, expires = now + self.config.expires })
  while #contacts > limits.contacts do table.remove(contacts) end
  self.dirty = true
  self.counters.registrations = self.counters.registrations + 1
  if entry.signup then self:_used(from.number, address) end
  self.hook:online(from.number, address, message.use == "messages" and "texts" or nil)
  local features
  if type(message.features) == "table" and message.use ~= "messages" then
    features = self:_features(from.number, message.features)
  end
  local pass
  if not self.config.suspended[from.number] and type(message.sim) == "string" and #message.sim <= 36
      and message.sim:match("^[0-9a-f%-]+$") then
    pass = self:_pass(from.number, message.sim)
  end
  return reply(message, "OK", { expires = self.config.expires, features = features, pass = pass,
    records = self.records and true or nil }), from.number
end

-- The carrier's signed word that this SIM holds this number, which masts leased to the carrier admit. Signed
-- again after an hour; nil without a certificate.
function Server:_pass(number, sim)
  local now, last = self.clock(), self.passes[number]
  if last and last.sim == sim and now - last.at < 3600 then return last.token end
  local token = self:_sign("sim", { sim = sim, number = number }, limits.passSeconds)
  if token then self.passes[number] = { sim = sim, token = token, at = now } end
  return token
end

---------------------------------------------------------------------------- routing
--- Where a call to a local number should go: targets (in hunt order) and the ring time, or nil, code.
-- caller is {address, port}: a phone is never told to ring itself.
function Server:route(number, caller)
  local config = self.config
  local targets, listed, visited = {}, {}, {}
  local ring = config.ringSeconds
  local looped = false

  local function add(target)
    if not listed[target] and #targets < pbx.MAX_TARGETS then
      listed[target] = true
      targets[#targets + 1] = target
    end
  end

  local function known(n)
    return config.numbers[n] ~= nil or config.groups[n] ~= nil or config.forwards[n] ~= nil
      or config.queues[n] ~= nil or config.menus[n] ~= nil
  end

  local expand

  -- A target from a group or a forward: local numbers are expanded here, others are passed on.
  local function follow(text, depth)
    local target = pbx.parseTarget(text)
    if not target then return end
    if target.ip then return add(text) end
    if not self:_local(target.domain) then return add(target.number .. "@" .. target.domain) end
    return expand(target.number, depth + 1)
  end

  function expand(n, depth)
    if visited[n] or depth > pbx.MAX_CHAIN then
      looped = true
      return
    end
    if config.suspended[n] then return end
    visited[n] = true
    local forward, group = self:forwardOf(n), config.groups[n]
    if config.queues[n] or config.menus[n] then
      -- The caller comes back to us for it.
      add(config.domain ~= "" and (n .. "@" .. config.domain) or n)
    elseif forward and forward.when == "always" then
      follow(forward.to, depth)
    elseif group then
      ring = group.ring or ring
      local first = 0
      if group.mode == "rotate" then
        first = (self.rotate[n] or 0) % #group.members
        self.rotate[n] = first + 1
      end
      for i = 1, #group.members do
        follow(group.members[(first + i - 1) % #group.members + 1], depth)
      end
      if forward then follow(forward.to, depth) end
    elseif config.numbers[n] then
      for _, contact in ipairs(self:contacts(n)) do
        if not (caller and contact.address == caller.address and contact.port == caller.port) then
          add("ip:" .. contact.address .. ":" .. contact.port)
        end
      end
      if forward then follow(forward.to, depth) end
    else
      local best
      for prefix in pairs(config.trunks) do
        if n:sub(1, #prefix) == prefix and (not best or #prefix > #best) then best = prefix end
      end
      if best then
        local trunk = config.trunks[best]
        local rest = trunk.strip and n:sub(#best + 1) or n
        if rest ~= "" then add(rest .. "@" .. trunk.domain) end
      end
    end
    visited[n] = nil
  end

  expand(number, 0)
  if #targets > 0 then return targets, ring end
  if looped then return nil, "loop" end
  if known(number) then return nil, "unavailable" end
  return nil, "not_found"
end

-- A call or text is signed only when the sender is a number of this very domain, logged in from the address
-- it sends from. Anyone else may claim what they like and stays unverified.
function Server:_vouches(from, address, port)
  local claim = pbx.parseTarget(from)
  if not claim or not claim.number or self.config.domain == "" or claim.domain ~= self.config.domain
      or not self.config.numbers[claim.number] then
    return false
  end
  for _, contact in ipairs(self:contacts(claim.number)) do
    if contact.address == address and contact.port == port then return true end
  end
  return false
end

-- A token from the exchange's certificate, or nil when it has none.
function Server:_sign(purpose, payload, seconds)
  if not self.sign or self.config.domain == "" then return nil end
  return (self.sign(purpose, payload, seconds))
end

-- A caller naming one of our numbers must be calling from where that number is registered.
function Server:_mayClaim(from, address, port)
  local claim = pbx.parseTarget(from)
  if not claim then return false end -- something made to look like an identity
  if not claim.number or not self:_local(claim.domain) or not self.config.numbers[claim.number] then
    return true
  end
  for _, contact in ipairs(self:contacts(claim.number)) do
    if contact.address == address and contact.port == port then return true end
  end
  return false
end

function Server:_logCall(from, to, address, result)
  local line = ("CALL %s -> %s from %s: %s"):format(logs.clean(from):sub(1, 64), logs.clean(to):sub(1, 64),
    address, result)
  table.insert(self.recent, 1, { time = math.floor(self.clock()), from = from, to = to, result = result })
  while #self.recent > 20 do table.remove(self.recent) end
  if self.callLog then self.callLog:write(math.floor(self.clock()) .. " " .. line) end
end

function Server:_invite(message, address, port, source)
  local now = self.clock()
  local to = pbx.parseTarget(message.to)
  if type(message.from) ~= "string" or #message.from > 128 or not to or to.ip then
    return refuse(message, "invalid")
  end
  local key = address .. "|" .. port .. "|" .. message.call
  local back = self:_return(key, message, to)
  if not back then
    if recentCount(source.invites, now) >= limits.invites then
      return refuse(message, "rate_limited", "too many calls; wait a minute")
    end
    source.invites[#source.invites + 1] = now
  end
  local targets, ring, code
  local claim = pbx.parseTarget(message.from)
  local own = self:_identity(claim, address, port)
  local claimed = claim and self:_local(claim.domain) and claim.number
  -- What we put on the request for later; a caller cannot set either.
  message.maxSeconds, message.party = nil, nil
  if own and own ~= claimed and self.config.domain ~= "" then message.party = own .. "@" .. self.config.domain end
  local allowed = self:_mayClaim(message.from, address, port)
    and not (own and self.config.suspended[own]) and not (claimed and self.config.suspended[claimed])
  if allowed and not back then
    local ours = self:_local(to.domain)
    local ok, extra = self.hook:ask({ kind = "call", from = own, claimed = message.from,
      to = ours and to.number or (to.number .. "@" .. to.domain), ["local"] = ours, address = address })
    if not ok then
      self.counters.refused = self.counters.refused + 1
      self:_logCall(message.from, message.to, address, "denied")
      return refuse(message, "denied", extra)
    end
    message.maxSeconds = extra
  end
  if not allowed then
    code = "denied"
  elseif back then
    message.maxSeconds, message.party = back.maxSeconds, back.party
    return self:_hold(key, message, address, port, "queue", back.number, back)
  elseif not self:_local(to.domain) then
    -- Another exchange: the caller finds it with that domain's SRV record.
    targets, ring = { to.number .. "@" .. to.domain }, self.config.ringSeconds
  elseif self.config.pickup and to.number:sub(1, 2) == "*8" and #to.number > 2 then
    return self:_pickup(message, address, port, to.number:sub(3))
  else
    local kind, number = self:_entry(to.number)
    if kind then return self:_hold(key, message, address, port, kind, number, nil, own) end
    local result, extra = self:route(to.number, { address = address, port = port })
    if result then
      targets, ring = result, extra
      self:_rings(message, address, port, to.number, ring * #result)
    else
      code = extra
    end
  end
  if targets then
    self:_counted(own, message.from, message.to, address, "redirected (" .. #targets .. ")")
    return self:_redirect(message, message, address, port, targets, ring)
  end
  self.counters.refused = self.counters.refused + 1
  self:_logCall(message.from, message.to, address, code)
  return refuse(message, code)
end

function Server:_counted(own, from, to, address, result)
  self.counters.calls = self.counters.calls + 1
  self:_tally(own, "calls")
  self:_logCall(from, to, address, result)
end

-- REDIRECT for an INVITE (call: its from, to and id), vouching for the caller where we can.
function Server:_redirect(request, call, address, port, targets, ring)
  local proof = self:_vouches(call.from, address, port) and self:_sign("call",
    { call = call.call, from = call.from, ip = address, to = call.to, maxSeconds = call.maxSeconds }, CALL_SECONDS)
  if self.records then self.records:introduced(call.call, call.party or call.from, call.to) end
  -- On a closed network a phone without a plan is reached by nobody but free addresses, its exchange among them.
  -- The router lets the caller we name (INTRODUCE) through to a phone which registered with us; the phone
  -- itself ignores the message. Sent before the caller has its answer.
  if self.introduce then
    for _, target in ipairs(targets) do
      local ip, at = target:match("^ip:([%d%.]+):(%d+)$")
      if ip then
        self.introduce(ip, tonumber(at), json.encode({ v = 1, m = "INTRODUCE", call = call.call,
          seq = request.seq or 1, caller = "ip:" .. address .. ":" .. port }))
      end
    end
  end
  return reply(request, "REDIRECT",
    { targets = targets, ringSeconds = ring, id = proof or nil, maxSeconds = call.maxSeconds })
end

-- What tells one assignment of a number from another.
function Server:_holder(number)
  local record = self.signups.numbers[number]
  if record then return "signup:" .. record.account .. ":" .. tostring(record.created) end
  local entry = self.base.numbers[number] or self.config.numbers[number] or {}
  local person = self.memberPeople[entry.account]
  local sim = self.signups.sims[number]
  return "account:" .. tostring(person and person.uid or entry.account) .. (sim and sim.mark and ":" .. sim.mark or "")
end

-- A phone says how long a call was connected; only the registered contact of the number is believed.
function Server:_record(message, address, port)
  local number = type(message.from) == "string" and message.from:match("^([^@]*)")
  local mine = false
  for _, contact in ipairs(number and self:contacts(number) or {}) do
    mine = mine or (contact.address == address and contact.port == port)
  end
  if not self.records or not mine then return refuse(message, "denied") end
  local ok, code = self.records:report(message, number,
    { sid = self.config.numbers[number] and self.records:sid(number, self:_holder(number)) })
  if not ok then return refuse(message, code) end
  return reply(message, "OK")
end

---------------------------------------------------------------------------- queues and menus
-- The queue or menu a call to this local number ends up in, following forwards which always apply.
function Server:_entry(number)
  local seen = {}
  while not seen[number] do
    seen[number] = true
    if self.config.suspended[number] then return nil end
    if self.config.queues[number] then return "queue", number end
    if self.config.menus[number] then return "menu", number end
    local forward = self:forwardOf(number)
    local target = forward and forward.when == "always" and pbx.parseTarget(forward.to)
    if not target or target.ip or not self:_local(target.domain) then return nil end
    number = target.number
  end
end

-- A queued caller whom no member could take comes back with the number we gave them for that.
function Server:_return(key, message, to)
  local number = to.number:match("^(.+)%.again%d$")
  if not number or not self.config.queues[number] then return nil end
  local record = self.released[key]
  if not record or record.number ~= number then
    to.number = number -- forgotten (the exchange restarted, say): join the queue afresh
    return nil
  end
  self.released[key] = nil
  -- Those just tried are busy or away: leave them alone for a while.
  for _, member in ipairs(record.offered) do
    self.engaged[member] = math.max(self.engaged[member] or 0, self.clock() + ENGAGED_SECONDS * record.releases)
  end
  return record
end

function Server:_drop(key)
  if not self.holding[key] then return end
  self.holding[key] = nil
  for i, other in ipairs(self.holdingOrder) do
    if other == key then
      table.remove(self.holdingOrder, i)
      return
    end
  end
end

-- A final answer to a held INVITE; repeats of the INVITE get it again.
function Server:_finish(held, answer)
  self:_drop(held.key)
  if answer.targets then answer.targets = json.array(answer.targets) end
  local text = json.encode(answer)
  if not text then return end
  remember(self.replies, self.replyOrder, limits.replies,
    table.concat({ held.address, held.port, held.call, held.seq, "INVITE" }, "|"),
    { text = text, expires = self.clock() + REPLY_SECONDS })
  self.send(held.address, held.port, text)
end

local function request(held)
  return { call = held.call, seq = held.seq, m = "INVITE", from = held.from, to = held.to,
    maxSeconds = held.maxSeconds, party = held.party }
end

-- Callers of one queue, longest waiting first.
function Server:_line(number)
  local out = {}
  for _, key in ipairs(self.holdingOrder) do
    local held = self.holding[key]
    if held.kind == "queue" and held.number == number then out[#out + 1] = held end
  end
  table.sort(out, function(a, b)
    if a.since ~= b.since then return a.since < b.since end
    return a.order < b.order
  end)
  return out
end

-- Tell a held caller's screen where they are.
function Server:_tell(held)
  local out
  if held.kind == "menu" then
    local menu = self.config.menus[held.number]
    local options = {}
    for _, digit in ipairs(sortedKeys(menu.options)) do
      options[#options + 1] = { d = digit, label = menu.options[digit].label }
    end
    out = reply(request(held), "MENU", { text = menu.text, options = json.array(options) })
  else
    local position = 1
    for i, other in ipairs(self:_line(held.number)) do
      if other == held then position = i end
    end
    local name = self.config.queues[held.number].name or held.number
    out = reply(request(held), "QUEUED", { position = position,
      text = ("%s: you are number %d in the queue"):format(name, position) })
  end
  held.told = self.clock()
  local text = json.encode(out)
  if text then self.send(held.address, held.port, text) end
end

-- Put a caller into a queue or menu. Returns an answer only when there is no room.
function Server:_hold(key, message, address, port, kind, number, before, own)
  local now = self.clock()
  local mine, total = 0, 0
  for other, held in pairs(self.holding) do
    if other ~= key then
      total = total + 1
      if held.address == address then mine = mine + 1 end
    end
  end
  if total >= limits.holding or mine >= limits.holdingEach
      or (kind == "queue" and not before and #self:_line(number) >= limits.queued) then
    self.counters.refused = self.counters.refused + 1
    self:_logCall(message.from, message.to, address, "no room in " .. number)
    return reply(message, "BUSY")
  end
  self.order = self.order + 1
  local held = { key = key, kind = kind, number = number, address = address, port = port, call = message.call,
    seq = message.seq, from = message.from, to = before and before.to or message.to, seen = now,
    since = before and before.since or now, order = before and before.order or self.order,
    releases = before and before.releases or 0, menus = 1, own = before and before.own or own,
    maxSeconds = message.maxSeconds, party = message.party }
  self:_drop(key)
  self.holding[key] = held
  self.holdingOrder[#self.holdingOrder + 1] = key
  if not before then self:_logCall(message.from, message.to, address, kind .. " " .. number) end
  self:_settle(held)
end

-- A caller has just arrived somewhere: start the clock, and serve or tell them.
function Server:_settle(held)
  if held.kind == "menu" then
    held.deadline = self.clock() + MENU_SECONDS
    return self:_tell(held)
  end
  held.deadline = held.since + (self.config.queues[held.number].wait or QUEUE_SECONDS)
  held.told = nil
  self:_serveQueue(held.number)
  if self.holding[held.key] == held and not held.told then self:_tell(held) end
end

-- Members who could take a call now, in turn.
function Server:_available(number, held)
  local queue, out = self.config.queues[number], {}
  local first = self.rotate[number] or 0
  for i = 1, #queue.members do
    local at = (first + i - 1) % #queue.members + 1
    local member = queue.members[at]
    if self.config.numbers[member] and not self.config.suspended[member] and not self.engaged[member] then
      local contacts = {}
      for _, contact in ipairs(self:contacts(member)) do
        if contact.address ~= held.address or contact.port ~= held.port then
          contacts[#contacts + 1] = "ip:" .. contact.address .. ":" .. contact.port
        end
      end
      if #contacts > 0 then out[#out + 1] = { number = member, at = at, contacts = contacts } end
    end
  end
  return out
end

-- Offer the longest waiting callers to members who are free.
function Server:_serveQueue(number)
  for _, held in ipairs(self:_line(number)) do
    local members = self:_available(number, held)
    if #members == 0 then return end
    local releases = held.releases + 1
    local remembered = 0
    for _ in pairs(self.released) do remembered = remembered + 1 end
    local again = releases < limits.releases and remembered < limits.holding
    local targets, offered = {}, {}
    local room = pbx.MAX_TARGETS - (again and 1 or 0)
    for _, member in ipairs(members) do
      if #targets >= room then break end
      offered[#offered + 1] = member.number
      for _, contact in ipairs(member.contacts) do
        if #targets < room then targets[#targets + 1] = contact end
      end
    end
    local ring = self.config.ringSeconds
    self.rotate[number] = members[1].at
    self.engaged[members[1].number] = self.clock() + ring + ENGAGED_SECONDS
    self:_rings(request(held), held.address, held.port, number, ring * #targets)
    if again then
      local domain = self.config.domain
      targets[#targets + 1] = number .. ".again" .. releases .. (domain ~= "" and "@" .. domain or "")
      self.released[held.key] = { number = number, since = held.since, order = held.order, releases = releases,
        offered = offered, to = held.to, expires = self.clock() + ring * #targets + 30, own = held.own,
        maxSeconds = held.maxSeconds, party = held.party }
    end
    self:_counted(held.own, held.from, held.to, held.address, "from queue " .. number)
    self:_finish(held, self:_redirect(request(held), request(held), held.address, held.port, targets, ring))
  end
end

function Server:_serveHolding()
  local now = self.clock()
  local keys = {}
  for i, key in ipairs(self.holdingOrder) do keys[i] = key end
  local served = {}
  for _, key in ipairs(keys) do
    local held = self.holding[key]
    if held then
      local tool = held.kind == "queue" and self.config.queues[held.number]
        or held.kind == "menu" and self.config.menus[held.number]
      if not tool then
        self:_finish(held, refuse(request(held), "unavailable"))
      elseif now - held.seen > SILENT_SECONDS then
        self:_drop(key)
      elseif now >= held.deadline then
        if held.kind == "queue" then
          self:_finish(held, reply(request(held), "BUSY"))
        else
          self:_finish(held, refuse(request(held), "no_answer", "no number was pressed"))
        end
      else
        if held.kind == "queue" and not served[held.number] then
          served[held.number] = true
          self:_serveQueue(held.number)
        end
        if self.holding[key] == held and held.kind == "queue" and now - (held.told or 0) >= QUEUE_REPEAT then
          self:_tell(held)
        end
      end
    end
  end
end

-- DIGIT from a menu caller. Returns the answer to it, and what to do once that is sent.
function Server:_digit(message, address, port)
  local held = self.holding[address .. "|" .. port .. "|" .. message.call]
  if not held or held.kind ~= "menu" then return refuse(message, "no_call") end
  held.seen = self.clock()
  return reply(message, "OK"), function()
    local menu = self.config.menus[held.number]
    local option = menu and type(message.d) == "string" and menu.options[message.d]
    if not option then
      if menu then self:_tell(held) end
      return
    end
    self:_choose(held, option.to)
  end
end

function Server:_choose(held, to)
  local target = pbx.parseTarget(to)
  local targets, ring, code
  if not self:_local(target.domain) then
    targets, ring = { target.number .. "@" .. target.domain }, self.config.ringSeconds
  else
    local kind, number = self:_entry(target.number)
    if kind == "menu" then
      held.menus = held.menus + 1
      if held.menus > limits.menuDepth then
        return self:_finish(held, refuse(request(held), "loop"))
      end
      held.number = number
      return self:_settle(held)
    elseif kind == "queue" then
      if #self:_line(number) >= limits.queued then return self:_finish(held, reply(request(held), "BUSY")) end
      held.kind, held.number, held.since = "queue", number, self.clock()
      return self:_settle(held)
    end
    local result, extra = self:route(target.number, { address = held.address, port = held.port })
    if result then
      targets, ring = result, extra
      self:_rings(request(held), held.address, held.port, target.number, ring * #result)
    else
      code = extra
    end
  end
  if not targets then return self:_finish(held, refuse(request(held), code)) end
  self:_counted(held.own, held.from, held.to, held.address, "from menu to " .. to)
  self:_finish(held, self:_redirect(request(held), request(held), held.address, held.port, targets, ring))
end

---------------------------------------------------------------------------- group pickup
-- A call which is now ringing, and may be picked up by a colleague.
function Server:_rings(call, address, port, number, seconds)
  if not self.config.pickup then return end
  local now = self.clock()
  for i = #self.ringing, 1, -1 do
    local other = self.ringing[i]
    if other.expires <= now or (other.address == address and other.call == call.call) then
      table.remove(self.ringing, i)
    end
  end
  while #self.ringing >= limits.ringing do table.remove(self.ringing, 1) end
  self.ringing[#self.ringing + 1] = { call = call.call, seq = call.seq, from = call.from, to = call.to,
    address = address, port = port, number = number, expires = now + math.min(seconds, 60),
    maxSeconds = call.maxSeconds, party = call.party }
end

-- True when the group or queue of this number holds the member.
function Server:_holds(number, member)
  local group = self.config.groups[number] or self.config.queues[number]
  for _, text in ipairs(group and group.members or {}) do
    local target = pbx.parseTarget(text)
    if target and self:_local(target.domain) and target.number == member then return true end
  end
  return false
end

function Server:_colleagues(a, b)
  for _, kind in ipairs({ self.config.groups, self.config.queues }) do
    for number in pairs(kind) do
      if self:_holds(number, a) and self:_holds(number, b) then return true end
    end
  end
  return false
end

-- *8<number>: the picker is whoever is registered at the address it sends from, whatever it claims.
function Server:_pickup(message, address, port, wanted)
  local picker
  for number in pairs(self.registrations) do
    for _, contact in ipairs(self:contacts(number)) do
      if contact.address == address and contact.port == port then picker = number end
    end
  end
  if not picker or self.config.suspended[picker] then
    return refuse(message, "denied", "register your number first")
  end
  local now = self.clock()
  for i = #self.ringing, 1, -1 do
    local call = self.ringing[i]
    local matches = call.number == wanted or self:_holds(wanted, call.number)
    local allowed = picker == call.number or self:_holds(call.number, picker) or self:_colleagues(picker, call.number)
    if call.expires > now and matches and allowed and (call.address ~= address or call.port ~= port) then
      table.remove(self.ringing, i)
      local out = self:_redirect({ call = call.call, seq = call.seq, m = "INVITE" }, call, call.address, call.port,
        json.array({ "ip:" .. address .. ":" .. port }), self.config.ringSeconds)
      out.pickup = true
      -- A moment later, so that the picker's own "*8" call is over when the caller rings.
      self.pickups[#self.pickups + 1] = { address = call.address, port = call.port, text = json.encode(out),
        at = now + 1, left = 3 }
      self:_logCall(call.from, call.to, call.address, "picked up by " .. picker)
      return refuse(message, "picking_up", "the call is coming to you")
    end
  end
  return refuse(message, "not_found", "no call to pick up")
end

function Server:_servePickups()
  local now = self.clock()
  for i = #self.pickups, 1, -1 do
    local pickup = self.pickups[i]
    if now >= pickup.at then
      self.send(pickup.address, pickup.port, pickup.text)
      pickup.left = pickup.left - 1
      pickup.at = now + 1
      if pickup.left <= 0 then table.remove(self.pickups, i) end
    end
  end
end

---------------------------------------------------------------------------- sign-up
local function isHex(text, low, high)
  return type(text) == "string" and #text >= low and #text <= high and #text % 2 == 0 and text:match("^%x+$") ~= nil
end

function Server:_free(number)
  local config = self.config
  if config.numbers[number] or config.groups[number] or config.forwards[number] or config.accounts[number]
      or config.queues[number] or config.menus[number] then
    return false
  end
  -- Promised to whoever holds its activation code.
  for _, record in pairs(self.signups.codes or {}) do
    if record.number == number and record.expires > self.clock() then return false end
  end
  for prefix in pairs(config.trunks) do
    if number:sub(1, #prefix) == prefix then return false end
  end
  return true
end

-- A sign-up which asks for "#<code>" uses an activation code. It works whether or not sign-up is open.
function Server:_redeem(message, address, source)
  local now = self.clock()
  if source.locked > now then return refuse(message, "rate_limited", "too many wrong codes; wait a minute") end
  if recentCount(source.signups, now) >= limits.signupTries then
    return refuse(message, "rate_limited", "too many tries; wait a minute")
  end
  source.signups[#source.signups + 1] = now
  local record = { salt = message.salt, iterations = message.iterations, verifier = message.verifier }
  if not isHex(record.salt, 16, 64) or not isHex(record.verifier, 64, 64) or not pbx.isAccount(record) then
    return refuse(message, "invalid")
  end
  if not self.data then return refuse(message, "closed", "this exchange does not take codes") end
  self:_reread()
  -- Asked again, perhaps after the answer was lost.
  for number, sim in pairs(self.signups.sims) do
    if sim.salt == record.salt and sim.verifier == record.verifier then
      return reply(message, "OK", { number = number, account = sim.account, domain = self.config.domain })
    end
  end
  local hash = codeHash(message.account:sub(2):upper())
  local entry = self.signups.codes[hash]
  if not entry or entry.expires <= now then
    recentCount(source.failures, now)
    source.failures[#source.failures + 1] = now
    if #source.failures >= limits.failures then source.locked, source.failures = now + 60, {} end
    return refuse(message, entry and "expired" or "not_found", "that code is not valid")
  end
  local number = entry.number
  local config = self.config
  if config.groups[number] or config.queues[number] or config.menus[number]
      or config.numbers[number] and config.numbers[number].member then
    return refuse(message, "conflict", "that number is not available")
  end
  local before = self.signups.sims[number]
  record.account, record.name = simAccount(number), before and before.name
  -- What tells this assignment of the number from an earlier one; a replaced SIM keeps it.
  if before then
    record.mark = before.mark
  else
    record.mark = _G.trunkline.crypto.toHex(_G.trunkline.crypto.randomBytes(8))
  end
  self.signups.sims[number], self.signups.codes[hash] = record, nil
  local text, _, problem = pbx.saveSignups(self.data, self.signups)
  if not text then
    self.signups.sims[number], self.signups.codes[hash] = before, entry
    self:_event("ERROR cannot save an activation: " .. tostring(problem))
    return refuse(message, "full", "the exchange has no disk space")
  end
  self.signupText = text
  self.passes[number] = nil
  self:apply(self.base)
  self:_event(("ACTIVATE %s from %s"):format(number, address))
  return reply(message, "OK", { number = number, account = record.account, domain = self.config.domain })
end

function Server:_signup(message, address, source)
  if type(message.account) == "string" and message.account:sub(1, 1) == "#" then
    return self:_redeem(message, address, source)
  end
  local now = self.clock()
  local settings = self.config.signup
  if not settings.enabled then return refuse(message, "closed", "this exchange does not take sign-ups") end
  if recentCount(source.signups, now) >= limits.signupTries then
    return refuse(message, "rate_limited", "too many sign-ups; wait a minute")
  end
  source.signups[#source.signups + 1] = now
  local record = { salt = message.salt, iterations = message.iterations, verifier = message.verifier }
  local account = message.account
  if not isHex(record.salt, 16, 64) or not isHex(record.verifier, 64, 64) or not pbx.isAccount(record)
      or (account ~= nil and not pbx.isNumber(account)) then
    return refuse(message, "invalid")
  end
  self:_reread()
  self:_expireSignups()
  local mine, total = 0, 0
  local spare, oldest -- unused numbers which could be given up: this address's, and anyone's
  for number, other in pairs(self.signups.numbers) do
    total = total + 1
    local age = now - lastActive(other)
    if other.address == address then
      -- Asked again, perhaps after a restart lost the answer: the same number.
      if other.salt == record.salt and other.verifier == record.verifier then
        return reply(message, "OK", { number = number, account = other.account, domain = self.config.domain })
      end
      if age < limits.holdSeconds then mine = mine + 1 end
      if unused(other) and not self.signups.sims[number] and age >= limits.lostSeconds and not self.base.forwards[number]
          and (not spare or age > now - lastActive(self.signups.numbers[spare])) then
        spare = number
      end
    end
    if unused(other) and not self.signups.sims[number] and age >= limits.fullSeconds and not self.base.forwards[number]
        and (not oldest or age > now - lastActive(self.signups.numbers[oldest])) then
      oldest = number
    end
  end
  if account and (self.memberNames[account] or self.config.accounts[account] or self.config.numbers[account] or self.config.groups[account]
      or self.config.queues[account] or self.config.menus[account]) then
    return refuse(message, "exists", "that account is taken")
  end
  local drop
  if mine >= settings.perAddress then
    if not spare then
      return refuse(message, "rate_limited", "this computer already has its numbers")
    end
    drop = spare
  elseif total >= limits.signups then
    if not oldest then return refuse(message, "full", "no numbers are left") end
    drop = oldest
  end
  local size = settings.last - settings.first + 1
  local start = self.signups.next
  if type(start) ~= "number" or start < settings.first or start > settings.last then start = settings.first end
  -- Numbers are given out in turn, so that a removed one is not handed to the next person at once.
  local number, value
  local at, travelled, tries = start, 0, 0
  while travelled < size and tries < 4096 do
    local candidate = ("%d"):format(at)
    if self:_free(candidate) then
      number, value = candidate, at
      break
    end
    tries = tries + 1
    -- Everything under a trunk prefix belongs elsewhere: step over all of it at once.
    local step = 1
    for prefix in pairs(self.config.trunks) do
      if candidate:sub(1, #prefix) == prefix then
        local block = 10 ^ (#candidate - #prefix)
        step = math.max(step, (math.floor(at / block) + 1) * block - at)
      end
    end
    step = math.min(step, settings.last - at + 1)
    travelled = travelled + step
    at = at + step
    if at > settings.last then at = settings.first end
  end
  if not number then return refuse(message, "full", "no numbers are left") end
  local name = message.name
  if type(name) ~= "string" or #name < 1 or #name > 32 or name:find("[^\32-\126]") then name = nil end
  record.account, record.name, record.address, record.created = account or number, name, address, math.floor(now)
  record.used = false
  local dropped = drop and self.signups.numbers[drop]
  if drop then self.signups.numbers[drop] = nil end
  self.signups.numbers[number] = record
  local before = self.signups.next
  self.signups.next = value + 1
  if self.data then
    local text, _, problem = pbx.saveSignups(self.data, self.signups)
    if not text then
      self.signups.numbers[number], self.signups.next = nil, before
      if drop then self.signups.numbers[drop] = dropped end
      self:_event("ERROR cannot save a sign-up: " .. tostring(problem))
      return refuse(message, "full", "the exchange has no disk space")
    end
    self.signupText = text
  end
  if drop then
    self:apply(self.base)
    self:_event("EXPIRED " .. drop)
  else
    self.config = self:_merge(self.base)
  end
  self.counters.signups = self.counters.signups + 1
  self:_event(("SIGNUP %s from %s"):format(number, address))
  return reply(message, "OK", { number = number, account = record.account, domain = self.config.domain })
end

---------------------------------------------------------------------------- messages
local function isId(id)
  return type(id) == "string" and #id >= 8 and #id <= 36 and id:match("^[0-9a-f%-]+$") ~= nil
end

-- What a phone will show: valid UTF-8 without control characters (newline apart) or surrogates.
local function isText(text)
  return type(text) == "string" and #text >= 1 and utf8.len(text) ~= nil
    and not text:find("[%z\1-\9\11-\31\127]") and not text:find("\194[\128-\159]") and not text:find("\237[\160-\191]")
end

local function hasAddress(contacts, address, now)
  for _, contact in ipairs(contacts or {}) do
    if contact.address == address and contact.expires > now then return true end
  end
  return false
end

--- Where a number's messages go now: its phone programs, and its phones on other computers.
function Server:recipients(number)
  local out, now, reading = {}, self.clock(), {}
  for _, contact in ipairs(self.readers[number] or {}) do
    if contact.expires > now then
      out[#out + 1] = contact
      reading[contact.address] = true
    end
  end
  for _, contact in ipairs(self:contacts(number)) do
    if not reading[contact.address] then out[#out + 1] = contact end
  end
  return out
end

function Server:_answer(sender, id, state, code, text)
  if not sender then return end
  local data = json.encode({ v = 1, m = state and "OK" or "ERROR", re = "MESSAGE",
    call = sender.call, seq = sender.seq, id = id, state = state, code = code, message = text })
  if data then self.send(sender.address, sender.port, data) end
end

local function wire(record)
  return json.encode({ v = 1, m = "MESSAGE", call = record.id, seq = 1, id = record.id, from = record.from,
    to = record.to, text = record.text, sentAt = record.sentAt, signed = record.signed })
end

function Server:_remember(key, state)
  remember(self.seen, self.seenOrder, limits.seen, key, { state = state, expires = self.clock() + SEEN_SECONDS })
end

-- Keep a message for later. False with a reason when there is no room.
function Server:_keep(key, record)
  if self.stored[key] then return true end
  local function size(entry)
    return #entry.text + #entry.from + #entry.to + #(entry.signed or "")
  end
  local mine, theirs, total, bytes = 0, 0, 0, 0
  local handed, handedBytes = 0, size(record)
  for _, other in pairs(self.stored) do
    if other.origin == record.origin then
      handed = handed + 1
      handedBytes = handedBytes + size(other)
    end
    total = total + 1
    bytes = bytes + size(other)
    if other.number == record.number then theirs = theirs + 1 end
    if other.from == record.from then mine = mine + 1 end
  end
  if theirs >= limits.stored then return false, "their message box is full" end
  if mine >= limits.storedSender or handed >= limits.storedOrigin or handedBytes > limits.storedBytes / 4 then
    return false, "too many of your messages are waiting"
  end
  if total >= limits.storedTotal or bytes + size(record) > limits.storedBytes then
    return false, "the exchange is holding too many messages"
  end
  self.order = self.order + 1
  record.at, record.order = self.clock(), self.order
  if self.data then
    local ok, _, problem = store.writeTable(fs.combine(messageDir(self.data), key), record)
    if not ok then
      self:_event("ERROR cannot save a message: " .. tostring(problem))
      return false, "the exchange has no disk space"
    end
  end
  self.stored[key] = record
  return true
end

function Server:_job(key, record, sender, forward)
  local job = { record = record, sender = sender, forward = forward, outstanding = 0,
    answerAt = self.clock() + ANSWER_SECONDS }
  self.jobs[key] = job
  self.jobCount = self.jobCount + 1
  return job
end

-- Send one datagram which wants an OK, and keep sending it until then.
function Server:_push(key, address, port, seconds)
  local job = self.jobs[key]
  local slot = address .. "|" .. port .. "|" .. job.record.id
  if self.out[slot] then return false end
  local now, text = self.clock(), wire(job.record)
  self.out[slot] = { key = key, address = address, port = port, text = text, wait = 0.5,
    nextAt = now + 0.5, deadline = now + seconds }
  job.outstanding = job.outstanding + 1
  self.send(address, port, text)
  return true
end

function Server:_close(key)
  if not self.jobs[key] then return end
  self.jobs[key] = nil
  self.jobCount = self.jobCount - 1
  for slot, out in pairs(self.out) do
    if out.key == key then self.out[slot] = nil end
  end
end

-- Send a phone its oldest waiting message; the next follows its OK.
function Server:_flush(number, address, port)
  if self.config.suspended[number] then return end
  for _, out in pairs(self.out) do
    if out.address == address and out.port == port then return end
  end
  for _, key in ipairs(ordered(self.stored)) do
    local record = self.stored[key]
    if record.number == number then
      -- One already being tried elsewhere (a program since closed, say) is sent here as well.
      if not self.jobs[key] then
        if self.jobCount >= limits.jobs then return end
        self:_job(key, record)
      end
      self:_push(key, address, port, DELIVER_SECONDS)
      return
    end
  end
end

-- Stop sending one datagram; the last one of a message decides what its sender hears.
function Server:_giveUp(slot)
  local key = self.out[slot].key
  self.out[slot] = nil
  local job = self.jobs[key]
  job.outstanding = job.outstanding - 1
  if job.outstanding > 0 then return end
  local id = job.record.id
  if job.forward then
    self:_answer(job.sender, id, nil, "unreachable", "their exchange does not answer")
  elseif self.stored[key] then
    self:_answer(job.sender, id, "stored")
    if job.sender then self:_remember(key, "stored") end
  else
    self:_answer(job.sender, id, nil, "full", "their message box is full")
  end
  self:_close(key)
end

function Server:_retransmit()
  local now = self.clock()
  local expired = {}
  for slot, out in pairs(self.out) do
    if now >= out.deadline then
      expired[#expired + 1] = slot
    elseif now >= out.nextAt then
      out.wait = math.min(out.wait * 2, 4)
      out.nextAt = now + out.wait
      self.send(out.address, out.port, out.text)
    end
  end
  for _, slot in ipairs(expired) do
    if self.out[slot] then self:_giveUp(slot) end
  end
  for key, job in pairs(self.jobs) do
    if not job.forward and job.sender and now >= job.answerAt and self.stored[key] then
      self:_answer(job.sender, job.record.id, "stored")
      self:_remember(key, "stored")
      job.sender = nil
    end
  end
end

-- An OK or ERROR to something we sent.
function Server:_response(message, address, port, slot)
  local key = self.out[slot].key
  local job = self.jobs[key]
  if job.forward then
    if message.m == "OK" then
      local state = message.state == "stored" and "stored" or "delivered"
      self:_remember(key, state)
      self:_answer(job.sender, job.record.id, state)
      local from = job.record.from:match("^[^@]+")
      self:_textEvent("text.accepted", job.record, from)
      self:_textUsed(job.record)
      if state == "delivered" then self:_textEvent("text.delivered", job.record, from) end
    else
      local code = type(message.code) == "string" and message.code:match("^[a-z_]+$") or "refused"
      self:_answer(job.sender, job.record.id, nil, code:sub(1, 32))
    end
    return self:_close(key)
  end
  if message.m ~= "OK" then
    -- A computer's built-in phone takes no texts: stop asking it. Any other refusal is tried again.
    if message.code == "unsupported" then self:_giveUp(slot) end
    return
  end
  self:_forget(key)
  self:_remember(key, "delivered")
  self:_answer(job.sender, job.record.id, "delivered")
  local number = job.record.number
  self:_textEvent("text.delivered", job.record, number)
  self:_close(key)
  self:_flush(number, address, port)
end

-- Tells that a text was accepted or delivered, never what it says. number: the party of this exchange.
function Server:_textEvent(kind, record, number)
  if not self.events then return end
  local sid = number and self.records and self.config.numbers[number]
    and self.records:sid(number, self:_holder(number))
  pcall(self.events.emit, self.events, kind,
    { id = record.id, from = record.from, to = record.to, bytes = #record.text }, { subject = sid or nil })
end

-- A text the exchange took on, for the hook.
function Server:_textUsed(record)
  self.hook:used({ id = record.id, kind = "text", from = record.own, to = (self:_party(record.to)) })
end

-- A message from a sender who has been checked: pass it on, deliver it or keep it.
function Server:_accept(key, record, sender, target)
  local id = record.id
  local seen = self.seen[key]
  if seen and seen.expires > self.clock() then return self:_answer(sender, id, seen.state) end
  local job = self.jobs[key]
  if job and job.sender then
    job.sender = sender -- a retransmission: answer the newest copy
    return
  end
  if self.stored[key] then return self:_answer(sender, id, "stored") end

  local source = self:_source(sender.address)
  if not source then return end
  local allowed = target.relayed and limits.relayed or limits.messages
  if recentCount(source.messages, self.clock()) >= allowed then
    return self:_answer(sender, id, nil, "rate_limited", "too many messages; wait a minute")
  end
  source.messages[#source.messages + 1] = self.clock()
  local ok, reason = self.hook:ask({ kind = "text", from = record.own, claimed = target.claimed,
    to = target.domain and record.to or record.number, ["local"] = target.domain == nil, address = sender.address })
  if not ok then return self:_answer(sender, id, nil, "denied", reason) end
  self.counters.messages = self.counters.messages + 1
  if record.own then self:_tally(record.own, "texts") end
  if not target.relayed then
    local crypto = _G.trunkline.crypto
    record.signed = self:_sign("text", { id = id, from = record.from, to = record.to,
      hash = crypto.toHex(crypto.sha256(record.text)) }, TEXT_SECONDS)
  end

  if target.domain then
    if self.jobCount >= limits.jobs or self.lookups >= limits.lookups then
      return self:_answer(sender, id, nil, "rate_limited", "the exchange is busy")
    end
    local forward = self:_job(key, record, sender, true)
    self.lookups = self.lookups + 1
    self.resolve(target.domain, function(exchanges)
      self.lookups = self.lookups - 1
      if self.jobs[key] ~= forward then return end
      local first = exchanges and exchanges[1]
      if not first then
        self:_answer(forward.sender, id, nil, "unreachable", "their exchange cannot be found")
        return self:_close(key)
      end
      if not self:_push(key, first.address, first.port, FORWARD_SECONDS) then
        -- This id is on its way there for another number, and an answer names only the id.
        self:_answer(forward.sender, id, nil, "rate_limited", "the exchange is busy")
        self:_close(key)
      end
    end)
    return
  end

  local recipients = self:recipients(record.number)
  local kept, why = self:_keep(key, record)
  local sent = false
  if #recipients > 0 and self.jobCount < limits.jobs then
    self:_job(key, record, sender)
    for _, contact in ipairs(recipients) do
      sent = self:_push(key, contact.address, contact.port, DELIVER_SECONDS) or sent
    end
    if not sent then self:_close(key) end
  end
  if sent or kept then
    self:_textEvent("text.accepted", record, record.number)
    self:_textUsed(record)
  end
  if sent then return end
  if not kept then return self:_answer(sender, id, nil, "full", why) end
  self:_remember(key, "stored")
  return self:_answer(sender, id, "stored")
end

-- MESSAGE: check who it is from and where it goes.
function Server:_message(message, address, port)
  -- Only what can be written back is kept.
  local call, seq = message.call, message.seq
  local sender = { address = address, port = port,
    call = type(call) == "string" and #call <= 36 and call:match("^[0-9a-f%-]+$") and call or nil,
    seq = type(seq) == "number" and seq % 1 == 0 and seq >= 0 and seq <= 2147483647 and seq or nil }
  local id = isId(message.id) and message.id or nil
  local function fail(code, why)
    self:_answer(sender, id, nil, code, why)
  end
  local from, to = pbx.parseTarget(message.from), pbx.parseTarget(message.to)
  local text = message.text
  if type(text) == "string" then text = phone.joinSurrogates(text) end
  if not id or not from or not from.number or not to or not to.number or not isText(text) then
    return fail("invalid")
  end
  if #text > limits.text then return fail("too_large", "a message is at most " .. limits.text .. " bytes") end
  local sentAt = message.sentAt
  if type(sentAt) ~= "number" or sentAt ~= sentAt or sentAt < 0 or sentAt > 1e15 then
    sentAt = math.floor(self.clock() * 1000)
  end
  local domain = self.config.domain
  local relayed = not self:_local(from.domain)
  local target = { relayed = relayed, claimed = message.from }
  if not self:_local(to.domain) then
    target.domain = to.domain
  elseif not self.config.numbers[to.number] then
    -- A trunk prefix stands for another exchange.
    local best
    for prefix, trunk in pairs(self.config.trunks) do
      if to.number:sub(1, #prefix) == prefix and (not trunk.strip or #to.number > #prefix)
          and (not best or #prefix > #best) then
        best = prefix
      end
    end
    if best then
      local trunk = self.config.trunks[best]
      target.domain = trunk.domain
      if trunk.strip then to = { number = to.number:sub(#best + 1) } end
    end
  end

  local full = from.number
  if relayed then full = from.number .. "@" .. from.domain
  elseif domain ~= "" then full = from.number .. "@" .. domain end
  local record = { id = id, from = full, sentAt = sentAt, text = text,
    origin = relayed and ("@" .. from.domain) or address }
  -- Whose number this counts as: ours registered at the sending address, whatever it calls itself.
  if relayed then record.own = self:_identity(from, address, port) else record.own = from.number end
  -- Another exchange's signature goes to the phone as it is; the phone checks it.
  local signed = message.signed
  if relayed and type(signed) == "string" and #signed <= 4096 and signed:match("^[%w%-_%.]+$") then
    record.signed = signed
  end
  if target.domain then
    record.to = to.number .. "@" .. target.domain
  else
    record.number = to.number
    record.to = domain ~= "" and (to.number .. "@" .. domain) or to.number
  end
  local crypto = _G.trunkline.crypto
  local key = crypto.toHex(crypto.sha256(full .. "\n" .. record.to .. "\n" .. id)):sub(1, 32)

  local function proceed()
    if record.own and self.config.suspended[record.own] then return fail("denied", "your number is suspended") end
    if target.domain then
      -- Another exchange's message is never passed on to a third.
      if relayed then return fail("denied", "not a number of this exchange") end
      if domain == "" or not self.resolve then return fail("unreachable", "this exchange has no domain") end
    elseif not self.config.numbers[record.number] then
      return fail("not_found", "no such number")
    elseif self.config.suspended[record.number] then
      return fail("unavailable", "that number is suspended")
    end
    return self:_accept(key, record, sender, target)
  end

  if not relayed then
    local now = self.clock()
    if not self.config.numbers[from.number] or not (hasAddress(self.registrations[from.number], address, now)
        or hasAddress(self.readers[from.number], address, now)) then
      self:_event(("DENIED message as %s from %s"):format(logs.clean(full):sub(1, 64), address))
      return fail("denied", "register your number first")
    end
    if self.config.suspended[from.number] then return fail("denied", "your number is suspended") end
    return proceed()
  end

  -- From another domain: only that domain's exchange may say so.
  if not self.resolve then return fail("denied", "only local messages here") end
  local source = self:_source(address)
  if not source then return end
  local check = address .. "|" .. key
  local domainName = from.domain
  local lookup = self.checking[domainName]
  if lookup and lookup.waiting[check] then
    lookup.waiting[check].sender = sender -- a retransmission: answer the newest copy
    return
  end
  if recentCount(source.messages, self.clock()) >= limits.relayed then
    return fail("rate_limited", "too many messages; wait a minute")
  end
  local waiter = { sender = sender }
  waiter.done = function(exchanges)
    sender = waiter.sender
    for _, exchange in ipairs(exchanges or {}) do
      if exchange.address == address then return proceed() end
    end
    self:_event(("DENIED message claiming %s from %s"):format(logs.clean(full):sub(1, 64), address))
    fail("denied", "not the exchange of " .. domainName)
  end
  -- Messages claiming one domain share a lookup, and one address may have only a few under way, so that
  -- a slow name server holds up nobody else.
  if lookup then
    if lookup.count >= limits.waiting then return fail("rate_limited", "the exchange is busy") end
    lookup.waiting[check], lookup.count = waiter, lookup.count + 1
    lookup.order[#lookup.order + 1] = check
    return
  end
  local mine = 0
  for _, other in pairs(self.checking) do
    if other.asker == address then mine = mine + 1 end
  end
  if self.checks >= limits.checks or mine >= limits.checksEach then
    return fail("rate_limited", "the exchange is busy")
  end
  lookup = { asker = address, waiting = { [check] = waiter }, order = { check }, count = 1 }
  self.checking[domainName] = lookup
  self.checks = self.checks + 1
  self.resolve(domainName, function(exchanges)
    self.checks = self.checks - 1
    self.checking[domainName] = nil
    for _, waitingFor in ipairs(lookup.order) do lookup.waiting[waitingFor].done(exchanges) end
  end)
end

---------------------------------------------------------------------------- fax
-- The exchange never sees or keeps a page: it tells the sending machine where the other one is.
local function isHash(text)
  return type(text) == "string" and #text == 64 and text:match("^%x+$") ~= nil
end

local function safeToken(token)
  return type(token) == "string" and #token <= 4096 and token:match("^[%w%-_%.]+$") ~= nil and token or nil
end

function Server:_faxAnswer(sender, id, targets, token, code, why)
  local out = { v = 1, m = targets and "REDIRECT" or "ERROR", re = "FAX", call = sender.call, seq = sender.seq,
    id = id, targets = targets and json.array(targets), ["id-token"] = token, code = code, message = why }
  local text = json.encode(out)
  if text then self.send(sender.address, sender.port, text) end
end

-- The machines registered for a number here.
function Server:_faxHere(sender, id, number, token)
  if not self.config.numbers[number] then
    return self:_faxAnswer(sender, id, nil, nil, "not_found", "no such number")
  end
  local targets = {}
  if not self.config.suspended[number] then
    for _, contact in ipairs(self:contacts(number)) do
      targets[#targets + 1] = "ip:" .. contact.address .. ":" .. contact.port
    end
  end
  if #targets == 0 then
    return self:_faxAnswer(sender, id, nil, nil, "unavailable", "that number is not reachable now")
  end
  -- The home router of a machine lets in only who it was told about, so the sender is introduced first.
  if self.introduce then
    for _, target in ipairs(targets) do
      local ip, at = target:match("^ip:([%d%.]+):(%d+)$")
      if ip then
        self.introduce(ip, tonumber(at), json.encode({ v = 1, m = "INTRODUCE", call = id,
          seq = sender.seq or 1, caller = "ip:" .. sender.address .. ":" .. sender.port }))
      end
    end
  end
  return self:_faxAnswer(sender, id, targets, token)
end

local function echo(message, address, port)
  local call, seq = message.call, message.seq
  return { address = address, port = port,
    call = type(call) == "string" and #call <= 36 and call:match("^[0-9a-f%-]+$") and call or nil,
    seq = type(seq) == "number" and seq % 1 == 0 and seq >= 0 and seq <= 2147483647 and seq or nil }
end

-- Counts one new fax or receipt; repeats of the same one are free. Returns what is kept about it.
function Server:_faxAllowed(source, key, allowed)
  local now = self.clock()
  while source.faxes[1] and now - source.faxes[1].at >= 60 do table.remove(source.faxes, 1) end
  for _, entry in ipairs(source.faxes) do
    if entry.key == key then return entry end
  end
  if #source.faxes >= (allowed or limits.faxes) then return nil end
  local entry = { key = key, at = now }
  source.faxes[#source.faxes + 1] = entry
  return entry
end

-- The hook is asked once about a fax; a repeat gets the same answer.
function Server:_faxAsk(entry, question)
  if entry.allow == nil then
    local ok, reason = self.hook:ask(question)
    entry.allow, entry.reason = ok == true, reason
  end
  return entry.allow, entry.reason
end

function Server:_fax(message, address, port, source)
  local sender = echo(message, address, port)
  local id = isId(message.id) and message.id or nil
  local function fail(code, why) self:_faxAnswer(sender, id, nil, nil, code, why) end
  local from, to = pbx.parseTarget(message.from), pbx.parseTarget(message.to)
  local pages, title, sentAt = message.pages, message.title, message.sentAt
  if not id or not from or not from.number or not to or not to.number or not isHash(message.hash)
      or type(pages) ~= "number" or pages % 1 ~= 0 or pages < 1 or pages > 16
      or (title ~= nil and (type(title) ~= "string" or #title > 64 or title:find("%c")))
      or type(sentAt) ~= "number" or sentAt ~= sentAt or sentAt < 0 or sentAt > 1e15 then
    return fail("invalid")
  end
  local domain = self.config.domain
  local relayed = not self:_local(from.domain)
  -- Another exchange speaks for many machines.
  local entry = self:_faxAllowed(source, id .. " " .. message.to, relayed and limits.relayed or nil)
  if not entry then return fail("rate_limited", "too many faxes; wait a minute") end
  -- Whose number this counts as, as for calls and texts: ours registered at the sending address, whatever it
  -- calls itself.
  local own = self:_identity(from, address, port)
  if not relayed then
    local now = self.clock()
    if not self.config.numbers[from.number] or not (hasAddress(self.registrations[from.number], address, now)
        or hasAddress(self.readers[from.number], address, now)) then
      self:_event(("DENIED fax as %s from %s"):format(logs.clean(message.from):sub(1, 64), address))
      return fail("denied", "register your number first")
    end
    if self.config.suspended[from.number] or own and self.config.suspended[own] then
      return fail("denied", "your number is suspended")
    end
    local remote = not self:_local(to.domain) and to.domain
    local number = to.number
    if not remote and not self.config.numbers[number] then
      local best
      for prefix, trunk in pairs(self.config.trunks) do
        if number:sub(1, #prefix) == prefix and (not trunk.strip or #number > #prefix)
            and (not best or #prefix > #best) then
          best = prefix
        end
      end
      if best then
        remote = self.config.trunks[best].domain
        if self.config.trunks[best].strip then number = number:sub(#best + 1) end
      end
    end
    local full = from.number .. (domain ~= "" and "@" .. domain or "")
    local toFull = number .. (remote and "@" .. remote or domain ~= "" and "@" .. domain or "")
    local ok, reason = self:_faxAsk(entry, { kind = "fax", from = own or from.number, claimed = message.from,
      to = remote and toFull or number, ["local"] = not remote, address = address })
    if not ok then return fail("denied", reason) end
    local token = self:_sign("fax", { id = id, from = full, to = toFull, hash = message.hash }, FAX_SECONDS)
    if not remote then return self:_faxHere(sender, id, number, token) end
    if domain == "" or not self.resolve then return fail("unreachable", "this exchange has no domain") end
    local key = address .. "|" .. id
    for _, job in pairs(self.faxOut) do
      if job.key == key then
        job.sender = sender
        return
      end
    end
    if self.faxCount >= limits.faxJobs or self.lookups >= limits.lookups then
      return fail("rate_limited", "the exchange is busy")
    end
    local job = { key = key, sender = sender, id = id, token = token, deadline = self.clock() + FORWARD_SECONDS }
    local text = json.encode({ v = 1, m = "FAX", call = sender.call or id, seq = 1, id = id, from = full,
      to = toFull, pages = pages, hash = message.hash, title = title, sentAt = sentAt, ["id-token"] = token })
    self.faxOut[key] = job
    self.faxCount = self.faxCount + 1
    self.lookups = self.lookups + 1
    self.resolve(remote, function(exchanges)
      self.lookups = self.lookups - 1
      local first = exchanges and exchanges[1]
      if not first then
        self:_faxDone(key)
        return self:_faxAnswer(job.sender, id, nil, nil, "unreachable", "their exchange cannot be found")
      end
      job.address, job.port, job.text = first.address, first.port, text
      job.nextAt = self.clock() + 1
      self.send(job.address, job.port, job.text)
    end)
    return
  end

  -- From another domain: only that domain's exchange may say so, and it is never passed on.
  if own and self.config.suspended[own] then return fail("denied", "your number is suspended") end
  if not self.resolve or not self:_local(to.domain) then return fail("denied", "not a number of this exchange") end
  local key = address .. "|" .. id
  if self.faxChecks[key] then
    self.faxChecks[key] = sender
    return
  end
  local mine, all = 0, 0
  for other in pairs(self.faxChecks) do
    all = all + 1
    if other:sub(1, #address + 1) == address .. "|" then mine = mine + 1 end
  end
  if all >= limits.checks or mine >= limits.checksEach then return fail("rate_limited", "the exchange is busy") end
  self.faxChecks[key] = sender
  local token = safeToken(message["id-token"])
  self.resolve(from.domain, function(exchanges)
    sender = self.faxChecks[key]
    self.faxChecks[key] = nil
    for _, exchange in ipairs(exchanges or {}) do
      if exchange.address == address then
        local ok, reason = self:_faxAsk(entry, { kind = "fax", from = own, claimed = message.from, to = to.number,
          ["local"] = true, address = address })
        if not ok then return self:_faxAnswer(sender, id, nil, nil, "denied", reason) end
        return self:_faxHere(sender, id, to.number, token)
      end
    end
    self:_event(("DENIED fax claiming %s from %s"):format(logs.clean(message.from):sub(1, 64), address))
    self:_faxAnswer(sender, id, nil, nil, "denied", "not the exchange of " .. from.domain)
  end)
end

function Server:_faxDone(key)
  if not self.faxOut[key] then return end
  self.faxOut[key] = nil
  self.faxCount = self.faxCount - 1
end

-- REDIRECT or ERROR from the other exchange. False when it answers nothing of ours.
function Server:_faxResponse(message, address, port)
  if message.re ~= "FAX" then return false end
  for key, job in pairs(self.faxOut) do
    if job.address == address and job.port == port and job.id == message.id then
      self:_faxDone(key)
      if message.m == "REDIRECT" then
        local targets = {}
        for _, target in ipairs(type(message.targets) == "table" and message.targets or {}) do
          local parsed = pbx.parseTarget(target)
          if parsed and parsed.ip and #targets < pbx.MAX_TARGETS then targets[#targets + 1] = target end
        end
        if #targets > 0 then
          self:_faxAnswer(job.sender, job.id, targets, job.token)
        else
          self:_faxAnswer(job.sender, job.id, nil, nil, "unavailable")
        end
      else
        local code = type(message.code) == "string" and message.code:match("^[a-z_]+$") or "refused"
        self:_faxAnswer(job.sender, job.id, nil, nil, code:sub(1, 32))
      end
      return true
    end
  end
  return false
end

function Server:_retransmitFaxes()
  local now = self.clock()
  for key, job in pairs(self.faxOut) do
    if now >= job.deadline then
      self:_faxDone(key)
      self:_faxAnswer(job.sender, job.id, nil, nil, "unreachable", "their exchange does not answer")
    elseif job.text and now >= job.nextAt then
      job.nextAt = now + 2
      self.send(job.address, job.port, job.text)
    end
  end
end

-- RECEIPT: the receiving machine asks us to say it got a fax. Only the number it is registered for.
function Server:_receipt(message, address, port, source)
  local sender = echo(message, address, port)
  local id = isId(message.id) and message.id or nil
  local function answer(method, fields)
    local out = { v = 1, m = method, re = "RECEIPT", call = sender.call, seq = sender.seq, id = id }
    for k, v in pairs(fields) do out[k] = v end
    local text = json.encode(out)
    if text then self.send(address, port, text) end
  end
  local from, to = pbx.parseTarget(message.from), pbx.parseTarget(message.to)
  local at = message.at
  if not id or not from or not from.number or not to or not to.number or not isHash(message.hash)
      or type(at) ~= "number" or at ~= at or at < 0 or at > 1e15 then
    return answer("ERROR", { code = "invalid" })
  end
  if not self:_faxAllowed(source, "receipt " .. id) then return answer("ERROR", { code = "rate_limited" }) end
  local now = self.clock()
  if not self:_local(to.domain) or not self.config.numbers[to.number] or self.config.suspended[to.number]
      or not (hasAddress(self.registrations[to.number], address, now)
        or hasAddress(self.readers[to.number], address, now)) then
    self:_event(("DENIED receipt for %s from %s"):format(logs.clean(message.to):sub(1, 64), address))
    return answer("ERROR", { code = "denied", message = "not your number" })
  end
  local domain = self.config.domain
  local token = self:_sign("fax-receipt", { id = id, from = message.from,
    to = to.number .. (domain ~= "" and "@" .. domain or ""), hash = message.hash, at = at }, RECEIPT_SECONDS)
  if not token then return answer("ERROR", { code = "unavailable", message = "no certificate here" }) end
  return answer("OK", { receipt = token })
end

---------------------------------------------------------------------------- input
local function valid(message)
  return message.v == 1 and type(message.m) == "string" and type(message.call) == "string"
    and #message.call >= 8 and #message.call <= 36 and message.call:match("^[0-9a-f%-]+$") ~= nil
    and type(message.seq) == "number" and message.seq % 1 == 0 and message.seq >= 0 and message.seq <= 2147483647
end

--- One signalling datagram. Malformed input is ignored.
function Server:datagram(address, port, data)
  local source = self:_source(address)
  -- Answers to our own messages cost nothing, or a full message box could not be emptied.
  local awaited = false
  for _, out in pairs(self.out) do awaited = awaited or (out.address == address and out.port == port) end
  if not source or (source.tokens < 1 and not awaited) then
    self.counters.dropped = self.counters.dropped + 1
    return
  end
  local message = json.decode(data, 8192)
  if message and message.v == 1 and (message.m == "REDIRECT" or message.m == "ERROR")
      and self:_faxResponse(message, address, port) then
    return
  end
  if message and message.v == 1 and (message.m == "OK" or message.m == "ERROR") then
    local slot = address .. "|" .. port .. "|" .. tostring(message.id)
    if self.out[slot] then return self:_response(message, address, port, slot) end
  end
  if source.tokens < 1 then
    self.counters.dropped = self.counters.dropped + 1
    return
  end
  source.tokens = source.tokens - 1
  if not message then return end
  -- MESSAGE is named by its id; the call and seq of other requests are echoed when present.
  if message.v == 1 and message.m == "MESSAGE" then return self:_message(message, address, port) end
  if message.v == 1 and message.m == "FAX" then return self:_fax(message, address, port, source) end
  if message.v == 1 and message.m == "RECEIPT" then return self:_receipt(message, address, port, source) end
  if not valid(message) then return end
  local method = message.m
  if method == "ACK" or method == "OK" or method == "ERROR" then return end

  -- A held caller repeating their INVITE is told where they are again.
  local slot = address .. "|" .. port .. "|" .. message.call
  local held = self.holding[slot]
  if method == "INVITE" and held and held.seq == message.seq then
    held.seen = self.clock()
    return self:_tell(held)
  end
  if method == "CANCEL" or method == "BYE" then
    self:_drop(slot)
    self.released[slot] = nil
    for i = #self.ringing, 1, -1 do
      if self.ringing[i].address == address and self.ringing[i].call == message.call then
        table.remove(self.ringing, i)
      end
    end
  end

  local key = table.concat({ address, port, message.call, message.seq, method }, "|")
  local known = self.replies[key]
  if known and known.expires > self.clock() then
    self.send(address, port, known.text)
    return
  end
  local answer, registered, after
  if method == "REGISTER" then
    answer, registered = self:_register(message, address, port, source)
    if not answer then return end -- the members server is being asked
  elseif method == "SIGNUP" then
    answer = self:_signup(message, address, source)
  elseif method == "INVITE" then
    answer = self:_invite(message, address, port, source)
    if not answer then return end -- queued or in a menu
  elseif method == "DIGIT" then
    answer, after = self:_digit(message, address, port)
  elseif method == "BYE" or method == "CANCEL" then
    answer = reply(message, "OK")
  elseif method == "KEEPALIVE" then
    answer = refuse(message, "no_call")
  elseif method == "CDR" then
    answer = self:_record(message, address, port)
  else
    return
  end
  if answer.targets then answer.targets = json.array(answer.targets) end
  local text = json.encode(answer)
  if not text then return end
  remember(self.replies, self.replyOrder, limits.replies, key, { text = text, expires = self.clock() + REPLY_SECONDS })
  self.send(address, port, text)
  if after then after() end
  if registered then self:_flush(registered, address, port) end
end

--- Listed numbers and groups, by number. No addresses and nothing about who is online.
function Server:directory()
  local out = {}
  for _, kind in ipairs({ "numbers", "groups", "queues", "menus" }) do
    for number, entry in pairs(self.config[kind]) do
      if entry.name then out[#out + 1] = { number = number, name = entry.name, group = kind ~= "numbers" } end
    end
  end
  table.sort(out, function(a, b) return a.number < b.number end)
  return out
end

function Server:stats()
  local registered = 0
  for number in pairs(self.registrations) do
    if #self:contacts(number) > 0 then registered = registered + 1 end
  end
  return { numbers = count(self.config.numbers), registered = registered, calls = self.counters.calls,
    refused = self.counters.refused, failedLogins = self.counters.failedLogins, dropped = self.counters.dropped,
    signups = count(self.signups.numbers), waiting = count(self.stored), messages = self.counters.messages,
    holding = count(self.holding), hook = self.hook:status() }
end

return pbx
