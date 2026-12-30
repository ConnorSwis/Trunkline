-- Trunkline: a print server as a library; 'printd' is a thin caller of it. Requests come in as tables and are
-- answered at once; step() does the printing and serve() puts both on the network. Every unfinished job is a
-- file in <data>/jobs, rewritten before and after each page leaves the printer, so that a restart never prints
-- an ejected page again. A finished job becomes a receipt without its text. Printers and clock are passed in, so
-- it can be driven without a network or a printer block.
--
-- With price 0 printing is free. A priced job is held until the owner's code releases it with server:release:
-- how it is paid is for that code to decide.
local json = require("trunkline.json")
local auth = require("trunkline.auth")
local store = require("trunkline.store")
local logs = require("trunkline.log")
local limit = require("trunkline.limit")
local ui = require("trunkline.ui")

local printserver = {}

printserver.PORT = 631
printserver.WIDTH = 25
printserver.HEIGHT = 21
printserver.MAX_PAGES = 16
printserver.MAX_COPIES = 4
printserver.MAX_QUEUE = 32
printserver.PER_ADDRESS = 4
printserver.MAX_TEXT = 16384
printserver.MAX_SPOOL = 262144       -- bytes of unfinished jobs together
printserver.MAX_RECEIPTS = 200
printserver.MAX_RECEIPT_BYTES = 65536
local RETRY = { 2, 5, 15, 30 }       -- s between tries while a printer cannot go on
local WIDTH, HEIGHT = printserver.WIDTH, printserver.HEIGHT

---------------------------------------------------------------------------- settings
local function parseAddress(text)
  local a, b, c, d = tostring(text):match("^(%d+)%.(%d+)%.(%d+)%.(%d+)$")
  if not a then return nil end
  a, b, c, d = tonumber(a), tonumber(b), tonumber(c), tonumber(d)
  if a > 255 or b > 255 or c > 255 or d > 255 then return nil end
  return a * 16777216 + b * 65536 + c * 256 + d
end

--- True when the address lies in "a.b.c.d/n" (or is exactly "a.b.c.d").
function printserver.within(address, network)
  local base, bits = tostring(network):match("^([%d%.]+)/(%d+)$")
  local value, start = parseAddress(address), parseAddress(base or network)
  bits = tonumber(bits or 32)
  if not value or not start or bits > 32 then return false end
  local size = 2 ^ (32 - bits)
  return math.floor(value / size) == math.floor(start / size)
end

function printserver.normalise(config)
  if type(config) ~= "table" then return nil, "not a table" end
  local out = {}
  for key, value in pairs(config) do out[key] = value end
  out.name = out.name or "Printer"
  out.port = out.port or printserver.PORT
  out.access = out.access or "networks"
  out.networks = out.networks or {}
  out.accounts = out.accounts or {}
  out.price = out.price or 0
  out.domain = out.domain or ""
  if type(out.name) ~= "string" or #out.name < 1 or #out.name > 32 or out.name:find("[^\32-\126]") then
    return nil, "name is 1..32 plain characters"
  end
  if type(out.port) ~= "number" or out.port % 1 ~= 0 or out.port < 1 or out.port > 65535 then
    return nil, "port must be 1..65535"
  end
  if out.access ~= "open" and out.access ~= "networks" and out.access ~= "accounts" then
    return nil, "access is open, networks or accounts"
  end
  if type(out.networks) ~= "table" or #out.networks > 16 then return nil, "networks: at most 16" end
  for _, network in ipairs(out.networks) do
    if not printserver.within(tostring(network):match("^[%d%.]+"), network) then
      return nil, "not a network: " .. tostring(network)
    end
  end
  if type(out.accounts) ~= "table" then return nil, "accounts must be a table" end
  local accounts = 0
  for name, account in pairs(out.accounts) do
    accounts = accounts + 1
    if type(name) ~= "string" or #name > 32 or not name:match("^[%w_%-%.]+$") or type(account) ~= "table"
        or type(account.salt) ~= "string" or type(account.verifier) ~= "string"
        or type(account.iterations) ~= "number" then
      return nil, "account " .. tostring(name) .. " is damaged"
    end
  end
  if accounts > 64 then return nil, "at most 64 accounts" end
  if type(out.price) ~= "number" or out.price % 1 ~= 0 or out.price < 0 or out.price > 1000000 then
    return nil, "price is a whole number per page"
  end
  if type(out.domain) ~= "string" then return nil, "domain must be a name" end
  return out
end

---------------------------------------------------------------------------- pages
--- Text (UTF-8) as printer pages: a list of lists of lines of at most 25 characters, 21 to a page.
-- A form feed starts a new page. nil when there is nothing to print or it is too long.
function printserver.paginate(text)
  if type(text) ~= "string" or #text > printserver.MAX_TEXT then return nil, "too_large" end
  if not utf8.len(text) then return nil, "invalid" end
  local pages, page = {}, {}
  local function push()
    pages[#pages + 1] = page
    page = {}
  end
  local function line(value)
    page[#page + 1] = value
    if #page >= HEIGHT then push() end
  end
  text = text:gsub("\r\n", "\n"):gsub("\r", "\n")
  local first = true
  for part in (text .. "\f"):gmatch("([^\f]*)\f") do
    if not first and #page > 0 then push() end
    first = false
    for raw in ((part:gsub("\n$", "")) .. "\n"):gmatch("([^\n]*)\n") do
      -- toDisplay keeps one byte per character and drops control characters.
      local rest = ui.toDisplay((raw:gsub("\t", "  ")))
      repeat
        if #rest <= WIDTH then
          line(rest)
          rest = ""
        else
          local head = rest:sub(1, WIDTH + 1)
          local cut = head:match("^.*() ")
          if cut and cut > 1 then
            line((rest:sub(1, cut - 1):gsub("%s+$", "")))
            rest = rest:sub(cut + 1)
          else
            line(rest:sub(1, WIDTH))
            rest = rest:sub(WIDTH + 1)
          end
        end
      until rest == ""
      if #pages > printserver.MAX_PAGES then return nil, "too_large" end
    end
  end
  if #page > 0 then push() end
  local blank = true
  for _, lines in ipairs(pages) do
    for _, value in ipairs(lines) do blank = blank and not value:find("%S") end
  end
  if blank then return nil, "invalid" end
  if #pages > printserver.MAX_PAGES then return nil, "too_large" end
  return pages
end

---------------------------------------------------------------------------- money records
local function random(n)
  return _G.trunkline.crypto.toHex(_G.trunkline.crypto.randomBytes(n))
end

local function now() return os.epoch("utc") end

-- The ids given to accounts which have none of their own.
local function readAccounts(data)
  local value, code = store.readTable(fs.combine(data, "accounts"))
  if code == "invalid" then return nil end -- damaged: never write over it
  value = value or { version = 2 }
  value.uids = value.uids or {}
  return value
end

local function writeAccounts(data, value)
  return store.writeTable(fs.combine(data, "accounts"), value)
end

--- Ask the server of a data directory, running or not yet, to "release" or "cancel" a job. For programs other
-- than the one which holds the server.
function printserver.command(data, op, id, extra)
  if (op ~= "release" and op ~= "cancel") or type(id) ~= "string" then return nil, "invalid", "release or cancel" end
  local path = fs.combine(data, "commands")
  local list = store.readTable(path, {}) or {}
  if #list >= 32 then return nil, "limit", "too many commands are waiting" end
  list[#list + 1] = { op = op, id = id, extra = extra }
  if not store.writeTable(path, list) then return nil, "limit", "the disk is full" end
  os.queueEvent("trunkline_print_wake")
  return true
end

---------------------------------------------------------------------------- the queue
local Server = {}
Server.__index = Server

local function active(job)
  local state = job.state
  return state == "waiting" or state == "held" or state == "printing"
end

local function ordered(jobs)
  local out = {}
  for _, job in pairs(jobs) do out[#out + 1] = job end
  table.sort(out, function(a, b) return a.order < b.order end)
  return out
end

local function attached()
  local out = {}
  for _, name in ipairs(peripheral.getNames()) do
    if peripheral.getType(name) == "printer" then out[name] = peripheral.wrap(name) end
  end
  return out
end

local function localNetwork()
  for _, info in pairs(_G.trunkline and _G.trunkline.interfaces() or {}) do
    if info.address and info.prefix then return info.address .. "/" .. info.prefix end
  end
end

local function newUid()
  local ok, ids = pcall(require, "trunkline.id")
  local value = ok and ids.new()
  return value or ("a" .. random(8))
end

--- Options: data directory; printers() -> {name = printer} (the attached ones); localNetwork(); members (a
-- trunkline.members client); events (a trunkline.events object for print.* events).
function printserver.new(config, options)
  local normal, message = printserver.normalise(config)
  if not normal then return nil, "invalid", message end
  local self = setmetatable({
    config = normal, data = options.data, printers = options.printers or attached,
    localNetwork = options.localNetwork or localNetwork,
    members = options.members, events = options.events, records = {}, order = 0,
    supplies = { printers = 0, paper = 0, ink = 0 }, listeners = {}, blocked = 0, uids = {},
    logins = limit.new(10, 60),
    -- A phone waiting for a job asks every few seconds, two requests each time.
    requests = limit.new(120, 60),
  }, Server)
  local jobs = fs.combine(self.data, "jobs")
  if not fs.isDir(jobs) then fs.makeDir(jobs) end
  self.log = logs.open(fs.combine(self.data, "printd.log"), { maxBytes = 8192 })
  self.receiptList = store.readTable(fs.combine(self.data, "receipts"), {}) or {}
  for _, name in ipairs(fs.list(jobs)) do
    local id = name:match("^%x+$") or name:match("^%.(%x+)%.bak$")
    local job = id and store.readTable(fs.combine(jobs, id))
    if type(job) == "table" and job.id == id and type(job.state) == "string" and type(job.order) == "number" then
      self.records[id] = job
      self.order = math.max(self.order, job.order)
    end
  end
  self:_closeEnded()
  self:_identities()
  pcall(self._supplies, self)
  return self
end

-- Jobs which ended while the server was off become receipts.
function Server:_closeEnded()
  for _, job in ipairs(ordered(self.records)) do
    if not active(job) then self:_close(job) end
  end
end

---------------------------------------------------------------------------- who is who
--- The lasting name of an account: uid@issuer, so that a name used again is another.
function Server:_identity(name, uid)
  if not uid then return name end
  local issuer = self.members and self.members.domain
  if self.config.accounts[name] then issuer = self.config.domain end
  if not issuer or issuer == "" then issuer = "local" end
  local global = uid .. "@" .. issuer
  if #global > 64 then return uid end
  return global
end

-- Gives every account of the settings an id, and retires those which are gone: their jobs fail.
function Server:_identities()
  local accounts = readAccounts(self.data)
  if not accounts then
    self.log:write("the accounts file is damaged; priced printing is off")
    return
  end
  local changed, retired = false, {}
  for name, record in pairs(self.config.accounts) do
    local before = accounts.uids[name]
    local uid = record.uid or before or newUid()
    if before ~= uid then
      accounts.uids[name], changed = uid, true
      if before then retired[#retired + 1] = name end
    end
  end
  for name, uid in pairs(accounts.uids) do
    if not self.config.accounts[name] then
      retired[#retired + 1] = name
      accounts.uids[name], changed = nil, true
    end
  end
  self.uids = accounts.uids
  if changed then writeAccounts(self.data, accounts) end
  for _, name in ipairs(retired) do self:_retire(name) end
end

function Server:_retire(name)
  for _, job in ipairs(ordered(self.records)) do
    if active(job) and job.account == name then
      if job.phase then
        job.cancel = true
        self:_save(job)
      else
        self:_finish(job, "failed", "the account was removed")
      end
    end
  end
end

function Server:apply(config)
  local normal, message = printserver.normalise(config)
  if not normal then return nil, "invalid", message end
  self.config = normal
  self:_identities()
  return true
end

---------------------------------------------------------------------------- telling
--- handler(event, job): "queued", "held", "released", "progress", "done", "failed".
function Server:on(handler)
  self.listeners[#self.listeners + 1] = handler
end

local function summary(job)
  local sheets = (job.count or 0) * job.copies
  local billed = job.done - (job.unsurePages or 0)
  return { id = job.id, state = job.state, reason = job.reason, title = job.title, pages = sheets,
    printed = job.done, price = job.price, total = (job.price or 0) * sheets,
    charged = (job.price or 0) * billed, unsure = job.unsure or nil, account = job.account,
    address = job.address, ref = job.ref, paymentRef = job.paymentRef, order = job.order }
end

function Server:_announce(event, job)
  local info = summary(job)
  os.queueEvent("trunkline_print_job", job.id, job.state, job.done, info.pages)
  for _, handler in ipairs(self.listeners) do
    local ok, err = pcall(handler, event, info)
    if not ok then self.log:write("listener: " .. tostring(err)) end
  end
  if not self.events then return end
  -- Never a title or a text.
  local data = { job = job.id, printed = job.done, pages = info.pages, subject = job.identity }
  local name, key
  if event == "done" then name = "print.completed"
  elseif event == "failed" then name, data.reason = "print.failed", job.reason
  elseif event == "progress" then name, key = "print.progress", job.id
  end
  if not name then return end
  local ok, err = pcall(self.events.emit, self.events, name, data, { key = key, subject = job.identity })
  if not ok then self.log:write("event: " .. tostring(err)) end
end

function Server:_wake()
  self.dirty = true
  os.queueEvent("trunkline_print_wake")
end

---------------------------------------------------------------------------- records
function Server:_save(job)
  local ok, _, message = store.writeTable(fs.combine(self.data, "jobs", job.id), job)
  if not ok then self.log:write("cannot save job: " .. tostring(message)) end
  return ok
end

function Server:_receipt(id)
  for i = #self.receiptList, 1, -1 do
    if self.receiptList[i].id == id then return self.receiptList[i] end
  end
end

-- A receipt does not change, so its text is made once; the list is written from those.
local receiptTexts = setmetatable({}, { __mode = "k" })

-- Drops the oldest receipts until the file fits, and returns its text.
local function receiptFile(list)
  local parts, bytes = {}, 2
  for i, receipt in ipairs(list) do
    local text = receiptTexts[receipt]
    if not text then
      text = textutils.serialise(receipt, { compact = true }) .. ","
      receiptTexts[receipt] = text
    end
    parts[i], bytes = text, bytes + #text
  end
  local drop = 0
  while bytes > printserver.MAX_RECEIPT_BYTES and #parts - drop > 1 do
    drop = drop + 1
    bytes = bytes - #parts[drop]
  end
  for _ = 1, drop do table.remove(list, 1) end
  return "{" .. table.concat(parts, "", drop + 1) .. "}"
end

-- Finished job: write the receipt, then let the spool file go. When that cannot be written the job is kept, to be
-- tried again.
function Server:_close(job)
  if not self:_receipt(job.id) then
    local receipt = summary(job)
    receipt.unsurePages, receipt.at, receipt.copies = job.unsurePages, now(), job.copies
    receipt.count, receipt.done, receipt.identity = job.count, job.done, job.identity
    local list = self.receiptList
    list[#list + 1] = receipt
    while #list > printserver.MAX_RECEIPTS do table.remove(list, 1) end
    local text = receiptFile(list)
    if not store.writeAtomic(fs.combine(self.data, "receipts"), text) then
      table.remove(list)
      self.log:write("cannot write the receipts; job kept")
      return false
    end
  end
  fs.delete(fs.combine(self.data, "jobs", job.id))
  self.records[job.id] = nil
  return true
end

function Server:_finish(job, state, reason)
  job.state, job.reason, job.phase, job.printer = state, reason, nil, nil
  job.count = job.count or (job.pages and #job.pages) or 0
  job.pages = nil
  self:_save(job)
  self:_announce(state, job)
  self:_close(job)
end

--- The unfinished jobs, oldest first. These are the server's own records.
function Server:queue()
  local out = {}
  for _, job in ipairs(ordered(self.records)) do
    if active(job) then out[#out + 1] = job end
  end
  return out
end

--- Unfinished jobs without their text.
function Server:jobs()
  local out = {}
  for _, job in ipairs(self:queue()) do out[#out + 1] = summary(job) end
  return out
end

--- The latest n receipts (all kept ones without n), newest first.
function Server:receipts(n)
  local out, list = {}, self.receiptList
  for i = #list, math.max(1, #list - (n or #list) + 1), -1 do out[#out + 1] = list[i] end
  return out
end

---------------------------------------------------------------------------- hold, release, cancel
local function fail(code, message)
  return { ok = false, code = code, message = message }
end

-- Held no more by the customer or the owner?
local function proceed(job)
  job.state = (job.hold or job.awaitPayment) and "held" or "waiting"
end

--- Stop a job from starting until server:release.
function Server:hold(id)
  local job = self.records[id]
  if not job or not active(job) then return nil, "not_found", "no such job" end
  if job.phase or job.done > 0 then return nil, "busy", "it is printing" end
  job.hold, job.state, job.printer = true, "held", nil
  if not self:_save(job) then return nil, "limit", "the disk is full" end
  self:_announce("held", job)
  return true
end

--- Release a held job. For a priced job this is the owner's word that it is paid for; paymentRef (at most
-- 128 characters) is kept on the receipt. A job the customer also holds waits for that too.
function Server:release(id, paymentRef)
  local job = self.records[id]
  if not job or not active(job) then return nil, "not_found", "no such job" end
  if job.state ~= "held" then return nil, "invalid", "that job is not held" end
  if paymentRef ~= nil and (type(paymentRef) ~= "string" or #paymentRef > 128) then
    return nil, "invalid", "paymentRef: at most 128 characters"
  end
  if job.awaitPayment then
    job.awaitPayment, job.paymentRef = nil, paymentRef
  else
    job.hold = nil
  end
  proceed(job)
  if not self:_save(job) then return nil, "limit", "the disk is full" end
  if job.state ~= "held" then self:_announce("released", job) end
  self:_wake()
  return true
end

--- Cancel an unfinished job; a page already in the printer is taken out first.
function Server:cancel(id, reason)
  local job = self.records[id]
  if not job or not active(job) then return nil, "not_found", "no such job" end
  if job.phase then
    job.cancel = true -- the printing loop takes the half-written page out first
    self:_save(job)
    self:_wake()
  else
    self:_finish(job, "failed", type(reason) == "string" and reason:sub(1, 120) or "cancelled")
  end
  return true
end

function Server:_commands()
  local path = fs.combine(self.data, "commands")
  if not fs.exists(path) then return end
  local list = store.readTable(path, {}) or {}
  fs.delete(path)
  for _, item in ipairs(list) do
    local ok, _, message
    if item.op == "release" then ok, _, message = self:release(item.id, item.extra)
    elseif item.op == "cancel" then ok, _, message = self:cancel(item.id)
    end
    if not ok then self.log:write(tostring(item.op) .. " " .. tostring(item.id) .. ": " .. tostring(message)) end
  end
end

---------------------------------------------------------------------------- requests
function Server:_allowed(address)
  if self.config.access ~= "networks" then return true end
  local networks = self.config.networks
  if #networks == 0 then networks = { self.localNetwork() } end
  for _, network in ipairs(networks) do
    if printserver.within(address, network) then return true end
  end
  return false
end

-- The account a request proves (name, its linked identity), nil when it names none, or false and the reply.
function Server:_account(request, session, address)
  if request.account == nil then return nil end
  -- The limit is against guessing: a good proof gives its attempt back, so that asking after a job never runs out.
  local function proven(uid)
    local bucket = self.logins.buckets[address]
    if bucket then bucket.tokens = bucket.tokens + 1 end
    return request.account, self:_identity(request.account, uid)
  end
  local record = type(request.account) == "string" and self.config.accounts[request.account]
  local nonce = session.nonce
  session.nonce = nil -- single use
  if not record and self.members and nonce and session.account == request.account then
    local person, code, problem = self.members:verify(request.account, self.config.name, nonce, request.proof)
    if not person then return false, fail(code, problem) end
    return proven(type(person) == "table" and person.uid or nil)
  end
  local good = record and nonce and session.account == request.account
    and auth.check(record.verifier, "print", self.config.name, request.account, nonce, request.proof)
  if not good then
    return false, fail("denied", "wrong account or password")
  end
  return proven(self.uids and self.uids[request.account])
end

function Server:_challenge(request, session, address)
  local account = request.account
  if type(account) ~= "string" or #account > 32 then return fail("invalid") end
  if not self.logins:take(address) then return fail("rate_limited", "too many logins; wait a minute") end
  local record = self.config.accounts[account]
  if not self.secret then self.secret = _G.trunkline.crypto.randomBytes(32) end
  session.nonce, session.account = auth.nonce(), account
  if not record and self.members then
    local asked, code, problem = self.members:challenge(account)
    if not asked then return fail(code, problem) end
    return { ok = true, nonce = session.nonce, server = self.config.name, salt = asked.salt,
      iterations = asked.iterations }
  end
  return { ok = true, nonce = session.nonce, server = self.config.name,
    salt = record and record.salt
      or _G.trunkline.crypto.toHex(_G.trunkline.crypto.hmacSha256(self.secret, account):sub(1, 16)),
    iterations = record and record.iterations or auth.ITERATIONS }
end

---------------------------------------------------------------------------- submitting
local function quoteOf(self, request)
  local copies = request.copies == nil and 1 or request.copies
  if type(copies) ~= "number" or copies % 1 ~= 0 or copies < 1 or copies > printserver.MAX_COPIES then
    return nil, fail("invalid", "1 to " .. printserver.MAX_COPIES .. " copies and a short title")
  end
  local pages, code = printserver.paginate(request.text)
  if not pages then
    return nil, fail(code, code == "too_large" and "at most " .. printserver.MAX_PAGES .. " pages" or "nothing to print")
  end
  return pages, copies
end

function Server:_mode()
  if self.config.price == 0 then return "free" end
  return "manual"
end

-- A job or receipt which the same owner sent under the same reference.
function Server:_byRef(owner, ref)
  local function matches(entry)
    return entry.ref == ref and (entry.identity or entry.address) == owner
  end
  for _, job in pairs(self.records) do
    if matches(job) then return job end
  end
  for _, receipt in ipairs(self.receiptList) do
    if matches(receipt) then return receipt end
  end
end

function Server:_print(request, account, identity, address)
  if self.config.access == "accounts" and not account then
    return fail("denied", "log in to print here")
  end
  local title = request.title == nil and "Document" or request.title
  if type(title) ~= "string" or #title > 128 or not utf8.len(title) then
    return fail("invalid", "1 to " .. printserver.MAX_COPIES .. " copies and a short title")
  end
  local ref = request.ref
  if ref ~= nil and (type(ref) ~= "string" or #ref < 1 or #ref > 64 or ref:find("[^\32-\126]")) then
    return fail("invalid", "ref: 1 to 64 plain characters")
  end
  if ref then
    local known = self:_byRef(identity or address, ref)
    if known then return { ok = true, job = known.id, state = known.state } end
  end
  local pages, copies = quoteOf(self, request)
  if not pages then return copies end
  local waiting, mine, spool = 0, 0, #request.text
  for _, job in pairs(self.records) do
    if active(job) then
      waiting = waiting + 1
      spool = spool + (job.size or 0)
      if job.address == address or (identity and job.identity == identity) then mine = mine + 1 end
    end
  end
  if waiting >= printserver.MAX_QUEUE or spool > printserver.MAX_SPOOL then
    return fail("queue_full", "the queue is full")
  end
  if mine >= printserver.PER_ADDRESS then return fail("limit", "you already have jobs waiting") end
  local job = { version = 2, id = random(8), order = self.order + 1, title = ui.toDisplay(title):sub(1, 32),
    pages = pages, copies = copies, count = #pages, done = 0, unsurePages = 0, state = "waiting",
    address = address, account = account, identity = identity, ref = ref,
    size = #request.text, hold = request.hold == true or nil }
  if self.config.price > 0 then job.price, job.billing, job.awaitPayment = self.config.price, "manual", true end
  proceed(job)
  self.records[job.id] = job
  -- Kept before anybody is asked: a full disk refuses the job while nothing has happened yet.
  if not self:_save(job) then
    self.records[job.id] = nil
    return fail("limit", "the print server's disk is full")
  end
  self.order = job.order
  self:_announce(job.state == "held" and "held" or "queued", job)
  self:_wake()
  return { ok = true, job = job.id, state = job.state }
end

--- One request from one connection (session is that connection's own table).
function Server:handle(request, session, address)
  if not self.requests:take(address) then return fail("rate_limited", "too many requests; wait a moment") end
  if type(request) ~= "table" or type(request.op) ~= "string" then return fail("invalid") end
  if not self:_allowed(address) then return fail("denied", "this printer is not for your network") end
  if request.op == "status" then
    if not self.suppliesAt or os.clock() - self.suppliesAt > 5 then self:_supplies() end
    return { ok = true, name = self.config.name, printers = self.supplies.printers, paper = self.supplies.paper,
      ink = self.supplies.ink, queue = #self:queue(), price = self.config.price > 0 and self.config.price or nil,
      mode = self:_mode() }
  end
  if request.op == "challenge" then return self:_challenge(request, session, address) end
  if request.op == "quote" then
    local pages, copies = quoteOf(self, request)
    if not pages then return copies end
    local sheets = #pages * copies
    return { ok = true, pages = #pages, sheets = sheets, price = self.config.price,
      total = self.config.price * sheets, mode = self:_mode() }
  end
  local account, identity = self:_account(request, session, address)
  if account == false then return identity end
  if request.op == "print" then
    return self:_print(request, account, identity, address)
  end
  if request.op ~= "job" and request.op ~= "cancel" and request.op ~= "release" then return fail("invalid") end
  local job = type(request.id) == "string" and (self.records[request.id] or self:_receipt(request.id))
  local mine = false
  if job then
    mine = job.address == address
      or (account ~= nil and job.account == account and (not job.identity or job.identity == identity))
  end
  if not mine then return fail("not_found", "no such job of yours") end
  if request.op == "job" then
    local reason = job.reason
    if job.state == "held" then reason = job.awaitPayment and "waiting for payment" or "held until you release it" end
    local sheets = job.count * job.copies
    return { ok = true, state = job.state, reason = reason, pages = sheets, printed = job.done,
      charged = (job.price or 0) * (job.done - (job.unsurePages or 0)), total = (job.price or 0) * sheets,
      unsure = job.unsure or nil }
  end
  if not self.records[job.id] or not active(job) then return fail("invalid", "that job is finished") end
  if request.op == "release" then
    -- Releasing somebody's job takes their login, not only their address.
    if job.account and (account ~= job.account or (job.identity and identity ~= job.identity)) then
      return fail("denied", "log in as who sent it")
    end
    if job.state ~= "held" then return fail("invalid", "that job is not held") end
    if job.hold then
      job.hold = nil
      proceed(job)
      if not self:_save(job) then return fail("limit", "the print server's disk is full") end
      if job.state ~= "held" then self:_announce("released", job) end
      self:_wake()
    end
    return { ok = true, state = job.state }
  end
  self:cancel(job.id)
  return { ok = true }
end

---------------------------------------------------------------------------- printing
local function get(printer, method, ...)
  local result = table.pack(pcall(printer[method], ...))
  if not result[1] then return nil, false end
  return result[2], true
end

-- Is a page started and not yet ejected? nil when the printer cannot be asked.
local function pageOpen(printer)
  local ok, err = pcall(printer.getPageSize)
  if ok then return true end
  if tostring(err):find("not started", 1, true) then return false end
  return nil
end

local function write(printer, job)
  local page = job.pages[job.done % #job.pages + 1]
  for y = 1, HEIGHT do
    local text = page[y] or ""
    printer.setCursorPos(1, y)
    printer.write(text .. (" "):rep(WIDTH - #text))
  end
  if printer.setPageTitle then printer.setPageTitle(job.title) end
end

function Server:_wait(job, reason)
  if job.reason ~= reason then
    job.reason = reason
    self:_save(job)
  end
  return false
end

-- A page is out. One which may have left before a restart is not billed, unless it already was; the receipt
-- says so.
function Server:_ejected(job, uncertain)
  job.done, job.phase, job.reason = job.done + 1, nil, nil
  if uncertain then
    job.unsure = true
    if job.price then job.unsurePages = (job.unsurePages or 0) + 1 end
  end
  if job.done >= #job.pages * job.copies then
    self:_finish(job, "done", job.unsure and "a page may be missing after a restart" or nil)
  else
    -- A job from a phone tab which had a page in the printer: the rest waits for the owner too.
    if job.awaitPayment then job.state, job.printer = "held", nil end
    self:_save(job)
    self:_announce("progress", job)
  end
  return true
end

-- One page of one job on one printer. True when something came out.
function Server:_page(job, printer)
  local open = pageOpen(printer)
  if not active(job) then return false end -- cancelled while we were asking
  if open == nil then return self:_wait(job, "the printer does not answer") end
  if job.cancel then
    if open and job.phase then get(printer, "endPage") end
    if not job.phase or not open or pageOpen(printer) == false then self:_finish(job, "failed", "cancelled") end
    return false
  end
  if job.phase == "ejecting" then
    -- No page in the printer: it left before the restart. Never print it again.
    if not open then return self:_ejected(job, true) end
  elseif job.phase == "writing" then
    if not open then job.phase = nil end -- nothing was ejected: start this page over
  elseif open then
    return self:_wait(job, "the printer holds a page someone else started")
  end
  if not job.phase then
    job.phase = "writing"
    if not self:_save(job) then
      job.phase = nil
      return false
    end
    local started, answered = get(printer, "newPage")
    if not started then
      job.phase = nil
      local reason = "the output tray is full"
      if not answered then reason = "the printer does not answer"
      elseif (get(printer, "getPaperLevel") or 0) == 0 then reason = "out of paper"
      elseif (get(printer, "getInkLevel") or 0) == 0 then reason = "out of ink"
      end
      return self:_wait(job, reason)
    end
  end
  if job.phase == "writing" then
    if not pcall(write, printer, job) then return self:_wait(job, "the printer does not answer") end
    job.phase = "ejecting"
    if not self:_save(job) then
      job.phase = "writing"
      return false
    end
  end
  local ejected, answered = get(printer, "endPage")
  if not ejected then
    return self:_wait(job, answered and "the output tray is full" or "the printer does not answer")
  end
  return self:_ejected(job)
end

function Server:_supplies()
  local printers = self.printers()
  local supplies = { printers = 0, paper = 0, ink = 0 }
  for _, printer in pairs(printers) do
    supplies.printers = supplies.printers + 1
    supplies.paper = supplies.paper + (get(printer, "getPaperLevel") or 0)
    supplies.ink = supplies.ink + (get(printer, "getInkLevel") or 0)
  end
  self.supplies, self.suppliesAt = supplies, os.clock()
end

--- Print at most one page on each printer. True when a page came out, so there may be more to do.
function Server:step()
  self.dirty = false
  self:_commands()
  -- Finished jobs whose records could not be written yet.
  for _, job in ipairs(ordered(self.records)) do
    if not active(job) then self:_close(job) end
  end
  if #self:queue() == 0 then
    self.blocked = 0
    return false
  end
  local printers = self.printers()
  local names = {}
  for name in pairs(printers) do names[#names + 1] = name end
  table.sort(names)
  local progress = false
  for _, job in ipairs(self:queue()) do
    -- A job bound to a printer which is gone stays with it while a page of its is inside.
    if job.printer and not printers[job.printer] then
      if job.cancel then self:_finish(job, "failed", "cancelled")
      elseif job.phase then self:_wait(job, "its printer is gone")
      else job.printer, job.state = nil, "waiting" end
    end
  end
  for _, name in ipairs(names) do
    local job
    for _, other in ipairs(self:queue()) do
      if other.printer == name then job = other break end
    end
    if not job then
      for _, other in ipairs(self:queue()) do
        if not other.printer and other.state == "waiting" then job = other break end
      end
    end
    if job then
      job.printer, job.state = name, "printing"
      progress = self:_page(job, printers[name]) or progress
    end
  end
  self:_supplies()
  if progress then self.blocked = 0 end
  return progress
end

--- Seconds until step() is worth calling again; a request or release wakes sooner (trunkline_print_wake).
function Server:delay(progress)
  if progress or self.dirty then return 0.05 end
  local waiting = false
  for _, job in ipairs(self:queue()) do
    waiting = waiting or job.state == "waiting" or job.state == "printing"
  end
  if not waiting then
    self.blocked = 0
    return 10
  end
  self.blocked = math.min(#RETRY, self.blocked + 1)
  return RETRY[self.blocked]
end

---------------------------------------------------------------------------- on the network
--- Put a server on the network on port config.port. options.scheduler: a net.scheduler to join; without one, call
-- handle.run(). options.tick() runs before each step. Returns {scheduler, run(), close()}.
function printserver.serve(server, options)
  options = options or {}
  local net = require("trunkline.net")
  local config = server.config
  local scheduler = options.scheduler or net.scheduler(function(err) server.log:write(tostring(err)) end)
  local listener, code, message = net.serve(config.port, function(conn)
    local session = {}
    while true do
      local line = conn:readLine(30, 65536)
      if not line then return end
      local request = json.decode(line)
      local reply = server:handle(request, session, conn.remoteAddress)
      local text = json.encode(reply)
      if not text or not conn:send(text .. "\n") then return end
    end
  end, { scheduler = scheduler, maxClients = 6, idleTimeout = 30 })
  if not listener then return nil, code, message end
  local handle = { scheduler = scheduler }
  scheduler:spawn(function()
    while true do
      if options.tick then
        local ok, err = pcall(options.tick)
        if not ok then
          if err == "Terminated" then error(err, 0) end
          server.log:write(tostring(err))
        end
      end
      local ok, more = pcall(server.step, server)
      if not ok then
        if more == "Terminated" then error(more, 0) end
        server.log:write(tostring(more))
        more = false
      end
      if options.drawn then pcall(options.drawn) end
      local wait = server:delay(more)
      if more or server.dirty then
        os.sleep(0.05)
      else
        local timer = os.startTimer(wait)
        while true do
          local event, id = os.pullEvent()
          if event == "timer" and id == timer then break end
          local printers = event == "peripheral" or event == "peripheral_detach"
          if printers then pcall(server._supplies, server) end
          if event == "trunkline_print_wake" or printers then
            os.cancelTimer(timer)
            break
          end
        end
      end
    end
  end)
  function handle.run() return scheduler:run() end
  function handle.close()
    listener.close()
  end
  return handle
end

return printserver
