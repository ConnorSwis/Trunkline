-- Trunkline: mail server storage, protocol and outbound queue (used by maild).
--
-- Nothing is cached in memory between events: every operation reads the files again and finishes its changes
-- without yielding, so admin commands run beside the daemon cannot be overwritten and a crash loses nothing that
-- was acknowledged.
--
-- <data>/users/<domain>/<name>/account      login verifier and next message number
-- <data>/users/<domain>/<name>/<folder>/*   one file per message: a summary line, then the message
-- <data>/users/<domain>/<name>/<folder>.index   the summary lines again, so that listing opens one file; it is
--                                           checked against the names and sizes of the files and rebuilt
-- <data>/queue/*                            one file per accepted message still to be delivered
local net = require("trunkline.net")
local dns = require("trunkline.dns")
local json = require("trunkline.json")
local auth = require("trunkline.auth")
local store = require("trunkline.store")
local mail = require("trunkline.mail")

local server = {}

local MINIMUM_FILE = 500      -- CC charges at least this much of the disk for a file
local BOUNCE_RESERVE = 16384  -- a full mailbox can still be told that mail bounced
local FILE_LIMIT = 131072
local INDEX_LIMIT = 1048576

local function now() return math.floor(os.epoch("utc") / 1000) end

local function crypto() return net.raw().crypto end

local function randomHex(bytes) return crypto().toHex(crypto().randomBytes(bytes)) end

---------------------------------------------------------------------------- configuration
function server.defaults()
  return {
    port = mail.PORT,
    domains = {},
    aliases = {},          -- ["postmaster@a.craft"] = {"alice@a.craft"}
    data = "/srv/maild",
    log = "/srv/maild/maild.log",
    quota = 131072,        -- bytes per mailbox
    maxMessages = 200,
    submitLimit = 30,      -- messages per account ...
    submitWindow = 600,    -- ... in this many seconds
    deliverLimit = 60,     -- deliveries accepted per source address per minute
    queueLimit = 48,       -- messages waiting, all accounts
    queuePerAccount = 12,
    reserve = 16384,       -- free bytes of the computer's disk which new mail must leave
    retry = { 60, 300, 900, 3600 },
    expire = 86400,
    timeout = 10,          -- seconds for each step of talking to another server
    iterations = auth.ITERATIONS,
  }
end

--- The configuration in a file merged over the defaults, or nil, code, message.
function server.loadConfig(path)
  local config, code, message = store.readTable(path, {})
  if not config then return nil, code, message end
  for key, value in pairs(server.defaults()) do
    if config[key] == nil then config[key] = value end
    if type(config[key]) ~= type(value) then return nil, "invalid", path .. ": bad " .. key end
  end
  return config
end

function server.isLocal(config, domain)
  for _, own in ipairs(config.domains) do
    if tostring(own):lower() == domain then return true end
  end
  return false
end

---------------------------------------------------------------------------- files
-- A crash in the middle of a replace leaves ".name.bak" (the old file) and perhaps ".name.tmp".
local function recover(dir)
  if not fs.isDir(dir) then return end
  for _, name in ipairs(fs.list(dir)) do
    local path = fs.combine(dir, name)
    local original = name:match("^%.(.+)%.bak$")
    if original then
      if fs.exists(fs.combine(dir, original)) then
        fs.delete(path)
      else
        fs.move(path, fs.combine(dir, original))
      end
    elseif name:match("^%..+%.tmp$") then
      fs.delete(path)
    end
  end
end

local function files(dir)
  local out = {}
  if not fs.isDir(dir) then return out end
  recover(dir)
  for _, name in ipairs(fs.list(dir)) do
    if name:sub(1, 1) ~= "." then out[#out + 1] = name end
  end
  table.sort(out)
  return out
end

local function cost(bytes) return math.max(MINIMUM_FILE, bytes) end

local function firstLine(path)
  local handle = fs.open(path, "rb")
  if not handle then return nil end
  local line = handle.readLine()
  handle.close()
  return line and json.decode(line, FILE_LIMIT)
end

local function readRecord(path)
  local data = store.read(path)
  if not data then return nil end
  local head, body = data:match("^([^\n]*)\n(.*)$")
  if not head then return nil end
  local summary, content = json.decode(head, FILE_LIMIT), json.decode(body, FILE_LIMIT)
  if not summary or not content then return nil end
  return summary, content
end

local function recordText(summary, content)
  return mail.encode(summary) .. "\n" .. mail.encode(content)
end

---------------------------------------------------------------------------- accounts
local function userDir(config, address)
  local _, name, domain = mail.parseAddress(address)
  return fs.combine(config.data, "users", domain, name)
end

local function accountPath(config, address)
  return fs.combine(userDir(config, address), "account")
end

--- The account record of a local address, or nil.
function server.account(config, address)
  local full, _, domain = mail.parseAddress(address)
  if not full or not server.isLocal(config, domain) then return nil end
  local record = store.readTable(accountPath(config, full))
  if type(record) ~= "table" or record.removeAt
      or not (type(record.verifier) == "string" or record.member) then return nil end
  return record
end

local function checkPassword(password)
  if type(password) ~= "string" or #password < 4 or #password > 256 then
    return nil, "invalid", "the password needs 4 to 256 characters"
  end
  return true
end

local function writeAccount(config, address, record)
  return store.writeTable(accountPath(config, address), record)
end

function server.addUser(config, address, password)
  local full, _, domain = mail.parseAddress(address)
  if not full then return nil, "invalid", "the address must look like name@domain" end
  if full:match("^mailer%-daemon@") then return nil, "invalid", "that name is reserved" end
  if not server.isLocal(config, domain) then
    return nil, "not_found", domain .. " is not one of this server's domains"
  end
  if server.account(config, full) then return nil, "exists", full .. " already exists" end
  if config.aliases[full] then return nil, "exists", full .. " is an alias" end
  local ok, code, message = checkPassword(password)
  if not ok then return nil, code, message end
  local login
  login, code, message = auth.register(password, config.iterations)
  if not login then return nil, code, message end
  login.nextUid, login.created = 1, now()
  return writeAccount(config, full, login)
end

function server.setPassword(config, address, password)
  local record = server.account(config, address)
  if not record then return nil, "not_found", "no such user: " .. tostring(address) end
  if record.member then return nil, "denied", "a member's password is changed at the members server" end
  local ok, code, message = checkPassword(password)
  if not ok then return nil, code, message end
  local login
  login, code, message = auth.register(password, config.iterations)
  if not login then return nil, code, message end
  record.salt, record.iterations, record.verifier = login.salt, login.iterations, login.verifier
  return writeAccount(config, address, record)
end

--- Delete an account and all its mail.
function server.removeUser(config, address)
  if not server.account(config, address) then return nil, "not_found", "no such user: " .. tostring(address) end
  fs.delete(userDir(config, address))
  return true
end

---------------------------------------------------------------------------- members
-- A member's mailbox holds no verifier: membersd checks the password. A local account of the same name wins.
function server.memberBox(config, address, tag, off)
  local full, _, domain = mail.parseAddress(address)
  if not full or not server.isLocal(config, domain) then return nil end
  local record = store.readTable(accountPath(config, full))
  if type(record) == "table" and record.removeAt then
    fs.delete(userDir(config, full))
    record = nil
  end
  if type(record) == "table" and record.verifier then return nil end
  if type(record) ~= "table" or not record.member then
    if config.aliases[full] then return nil end
    record = { member = true, nextUid = 1, created = now() }
  elseif record.tag == tag and record.off == off then
    return record
  end
  record.tag, record.off = tag, off
  if not writeAccount(config, full, record) then return nil end
  return record
end

--- Bring the mailboxes in line with what a members client has heard. removed as client:sync() returns it.
function server.syncMembers(config, client, removed)
  if not server.isLocal(config, client.domain) then return end
  for name, person in pairs(client.people) do
    local address = name .. "@" .. client.domain
    if person.on then
      server.memberBox(config, address, person.tag, nil)
    elseif server.account(config, address) and server.account(config, address).member then ---@diagnostic disable-line: undefined-field
      server.memberBox(config, address, person.tag or server.account(config, address).tag, true) ---@diagnostic disable-line: undefined-field
    end
  end
  for _, gone in ipairs(removed or {}) do
    local address = gone.name .. "@" .. client.domain
    local record = server.account(config, address)
    if record and record.member then
      if gone.mail == "delete" then
        fs.delete(userDir(config, address))
      else
        record.off, record.removeAt = true, now() + 7 * 86400
        writeAccount(config, address, record)
      end
    end
  end
  -- Kept mail of removed members goes after a week.
  for _, domain in ipairs(config.domains) do
    for _, name in ipairs(files(fs.combine(config.data, "users", domain))) do
      local record = store.readTable(accountPath(config, name .. "@" .. domain))
      if type(record) == "table" and record.removeAt and record.removeAt <= now() then
        fs.delete(userDir(config, name .. "@" .. domain))
      end
    end
  end
end

function server.users(config)
  local out = {}
  for _, domain in ipairs(config.domains) do
    local dir = fs.combine(config.data, "users", domain)
    for _, name in ipairs(files(dir)) do
      local address = name .. "@" .. domain
      if server.account(config, address) then out[#out + 1] = address end
    end
  end
  return out
end

--- The local accounts an address delivers to: aliases are followed, four deep.
function server.expand(config, address)
  local out, seen = {}, {}
  local function walk(current, depth)
    if seen[current] or depth > 4 then return end
    seen[current] = true
    local targets = config.aliases[current]
    if targets then
      for _, target in ipairs(targets) do
        if target == current then
          if server.account(config, current) then out[#out + 1] = current end
        else
          walk(target, depth + 1)
        end
      end
    elseif server.account(config, current) then
      out[#out + 1] = current
    end
  end
  walk(address, 0)
  return out
end

---------------------------------------------------------------------------- mailboxes
local validFolder = {}
for _, name in ipairs(mail.FOLDERS) do validFolder[name] = true end

local function folderDir(config, address, folder)
  return fs.combine(userDir(config, address), folder)
end

--- Bytes charged against the quota, and the number of messages.
function server.usage(config, address)
  local bytes, count = 0, 0
  for _, folder in ipairs(mail.FOLDERS) do
    local dir = folderDir(config, address, folder)
    for _, name in ipairs(files(dir)) do
      bytes = bytes + cost(fs.getSize(fs.combine(dir, name)))
      count = count + 1
    end
  end
  return bytes, count
end

function server.quota(config, address)
  local record = server.account(config, address)
  return record and record.quota or config.quota
end

function server.setQuota(config, address, bytes)
  local record = server.account(config, address)
  if not record then return nil, "not_found", "no such user: " .. tostring(address) end
  if bytes and (bytes < 1024 or bytes ~= math.floor(bytes)) then
    return nil, "invalid", "a quota is at least 1024 bytes"
  end
  record.quota = bytes
  return writeAccount(config, address, record)
end

local function findUid(dir, uid)
  if type(uid) ~= "number" or uid < 1 or uid ~= math.floor(uid) then return nil end
  local prefix = ("%010d-"):format(uid)
  for _, name in ipairs(files(dir)) do
    if name:sub(1, #prefix) == prefix then return name end
  end
end

-- Identifies a message so that a delivery repeated after a lost reply is stored once.
local function deliveryKey(from, id)
  return crypto().toHex(crypto().sha256(from .. "\n" .. id)):sub(1, 16)
end

local function alreadyStored(config, address, key)
  for _, folder in ipairs({ "inbox", "trash" }) do
    for _, name in ipairs(files(folderDir(config, address, folder))) do
      if name:sub(-#key) == key then return true end
    end
  end
  return false
end

--- Put a message into a folder of a local account. message = {id, date, from, to, subject, body, headers,
-- attachments}. Options: folder ("inbox"), read, bounce (may use the reserve above the quota).
-- @return uid, or nil, code, message, permanent
function server.put(config, address, message, options)
  options = options or {}
  local folder = options.folder or "inbox"
  local record = server.account(config, address)
  if not record then return nil, "not_found", "no such user: " .. address, true end
  local key = deliveryKey(message.from, message.id)
  if folder == "inbox" and alreadyStored(config, address, key) then return 0 end

  local first = {}
  for i = 1, math.min(#message.to, 4) do first[i] = message.to[i] end
  local summary = {
    id = message.id, from = message.from, to = json.array(first), more = #message.to - #first,
    date = message.date, subject = message.subject, read = options.read == true,
    attachments = #(message.attachments or {}),
  }
  local content = {
    to = json.array(message.to), body = message.body, headers = message.headers,
    attachments = json.array(message.attachments),
  }
  summary.size = #mail.encode(content)
  local data = recordText(summary, content)

  -- Refused mail stays with its sender, who tries again; nothing already stored is ever removed for room. A
  -- notice of failure may use the reserve.
  local free = fs.getFreeSpace(config.data)
  if not options.bounce and type(free) == "number" and free < cost(#data) + config.reserve then
    return nil, "storage_full", "the server's disk is full", false
  end

  local quota = record.quota or config.quota
  local limit, most = quota, config.maxMessages
  if options.bounce then limit, most = limit + BOUNCE_RESERVE, most + 8 end
  if cost(#data) > limit then return nil, "limit", address .. ": the message is larger than the mailbox", true end
  local used, count = server.usage(config, address)
  if used + cost(#data) > limit or count >= most then
    return nil, "limit", address .. ": the mailbox is full", false
  end

  local uid = record.nextUid or 1
  record.nextUid = uid + 1
  ---@type any, any, any
  local ok, code, reason = writeAccount(config, address, record)
  if ok then
    local path = fs.combine(folderDir(config, address, folder), ("%010d-%s"):format(uid, key))
    ok, code, reason = store.writeAtomic(path, data)
  end
  if not ok then return nil, code or "limit", "the server's disk is full (" .. tostring(reason) .. ")", false end
  return uid
end

-- The summaries of a folder, oldest first, as {name, summary}, and the number of message files. A file is opened
-- only when the index does not have it at its present size.
local function headers(config, address, folder)
  local dir = folderDir(config, address, folder)
  local path = fs.combine(userDir(config, address), folder .. ".index")
  local known, listed = {}, 0
  local stored = store.read(path)
  if stored and #stored <= INDEX_LIMIT then
    for line in stored:gmatch("[^\n]+") do
      local name, size, head = line:match("^(%S+) (%d+) (.*)$")
      if name then
        known[name] = { size = tonumber(size), head = head }
        listed = listed + 1
      end
    end
  end

  local names = files(dir)
  local out, lines, changed, length = {}, {}, false, 0
  for _, name in ipairs(names) do
    local file = fs.combine(dir, name)
    local size = fs.getSize(file)
    local entry = known[name]
    ---@type string|false|nil, boolean
    local head, fresh = entry and entry.size == size and entry.head, false
    if not head then
      local handle = fs.open(file, "rb")
      if handle then
        head, fresh = handle.readLine(), true
        handle.close()
      end
    end
    local summary = head and json.decode(head, FILE_LIMIT)
    if summary then
      out[#out + 1] = { name = name, summary = summary }
      local line = ("%s %d %s"):format(name, size, head)
      length = length + #line + 1
      if length <= INDEX_LIMIT then lines[#lines + 1] = line end
      changed = changed or fresh
    end
  end

  if changed or #lines ~= listed then
    -- Only a copy of what the files say: if it cannot be written it is dropped, and its room is given back.
    if #lines == 0 or not store.writeAtomic(path, table.concat(lines, "\n")) then fs.delete(path) end
  end
  return out, #names
end

function server.folders(config, address)
  local out = {}
  for i, folder in ipairs(mail.FOLDERS) do
    local total, unread = 0, 0
    for _, entry in ipairs((headers(config, address, folder))) do
      total = total + 1
      if not entry.summary.read then unread = unread + 1 end
    end
    out[i] = { name = folder, total = total, unread = unread }
  end
  return out
end

--- Newest first. @return messages, total
function server.list(config, address, folder, offset, limit)
  if not validFolder[folder] then return nil, "invalid", "no such folder" end
  offset = math.max(0, math.floor(tonumber(offset) or 0))
  limit = math.max(1, math.min(25, math.floor(tonumber(limit) or 25)))
  local entries, total = headers(config, address, folder)
  local out, bytes = {}, 0
  -- The offset counts from the newest; a damaged file, which has no summary, is passed over.
  for i = #entries - offset, 1, -1 do
    local summary = entries[i].summary
    summary.uid = tonumber(entries[i].name:match("^%d+"))
    summary.to = json.array(summary.to)
    bytes = bytes + #mail.encode(summary)
    if bytes > 60000 then break end
    out[#out + 1] = summary
    if #out >= limit then break end
  end
  return out, total
end

local function locate(config, address, folder, uid)
  if not validFolder[folder] then return nil, "invalid", "no such folder" end
  local dir = folderDir(config, address, folder)
  local name = findUid(dir, uid)
  if not name then return nil, "not_found", "no such message" end
  return fs.combine(dir, name), name
end

--- The whole message; reading it marks it read, unless peek.
function server.fetch(config, address, folder, uid, peek)
  local path, code, message = locate(config, address, folder, uid)
  if not path then return nil, code, message end
  local summary, content = readRecord(path)
  if not summary then return nil, "invalid", "that message is damaged" end
  local wasRead = summary.read
  if not wasRead and not peek then
    summary.read = true
    -- Failure only leaves it unread.
    store.writeAtomic(path, recordText(summary, {
      to = json.array(content.to), body = content.body, headers = content.headers,
      attachments = json.array(content.attachments),
    }))
  end
  return {
    uid = uid, id = summary.id, from = summary.from, date = summary.date, subject = summary.subject,
    read = wasRead == true, to = json.array(content.to), body = content.body, headers = content.headers or {},
    attachments = json.array(content.attachments),
  }
end

function server.mark(config, address, folder, uid, read)
  local path, code, message = locate(config, address, folder, uid)
  if not path then return nil, code, message end
  local summary, content = readRecord(path)
  if not summary then return nil, "invalid", "that message is damaged" end
  summary.read = read == true
  summary.to = json.array(summary.to)
  content.to, content.attachments = json.array(content.to), json.array(content.attachments)
  return store.writeAtomic(path, recordText(summary, content))
end

function server.move(config, address, folder, uid, to)
  local path, name, message = locate(config, address, folder, uid)
  if not path then return nil, name, message end
  if not validFolder[to] then return nil, "invalid", "no such folder" end
  if to == folder then return true end
  local target = folderDir(config, address, to)
  if not fs.exists(target) then fs.makeDir(target) end
  fs.move(path, fs.combine(target, name))
  return true
end

--- To the trash; a message already in the trash is removed for good.
function server.delete(config, address, folder, uid)
  if folder ~= "trash" then return server.move(config, address, folder, uid, "trash") end
  local path, code, message = locate(config, address, folder, uid)
  if not path then return nil, code, message end
  fs.delete(path)
  return true
end

---------------------------------------------------------------------------- outbound queue
local function queueDir(config) return fs.combine(config.data, "queue") end

-- The first line of each queued file as last read, so that a waiting message is opened again only when rewritten.
local queued = {}

--- {id, next, attempts, created, from, to, error} for every waiting message, oldest first. Only to be read.
function server.queue(config)
  local out, kept = {}, {}
  local dir = queueDir(config)
  for _, name in ipairs(files(dir)) do
    local path = fs.combine(dir, name)
    local attributes = fs.attributes(path)
    local stamp, known = attributes.modified .. ":" .. attributes.size, queued[path]
    ---@type table|false|nil
    local entry = known and known.stamp == stamp and known.entry
    if not entry then
      entry = firstLine(path)
      if entry then entry.id = name end
    end
    if entry then
      kept[path] = { stamp = stamp, entry = entry }
      out[#out + 1] = entry
    end
  end
  queued = kept
  return out
end

local function writeEntry(config, id, entry, message)
  entry.to = json.array(entry.to)
  message.to, message.attachments = json.array(message.to), json.array(message.attachments)
  local path = fs.combine(queueDir(config), id)
  queued[path] = nil -- our own rewrite is read again, whatever the file's time says
  return store.writeAtomic(path, recordText(entry, message))
end

function server.dequeue(config, id)
  if type(id) ~= "string" or not id:match("^[%w%-]+$") then return nil, "invalid", "bad queue id" end
  local path = fs.combine(queueDir(config), id)
  if not fs.exists(path) then return nil, "not_found", "nothing queued as " .. id end
  fs.delete(path)
  return true
end

--- Make every waiting message due now.
function server.flush(config)
  local count = 0
  for _, listed in ipairs(server.queue(config)) do
    local entry, message = readRecord(fs.combine(queueDir(config), listed.id))
    if entry then
      entry.next = 0
      if writeEntry(config, listed.id, entry, message) then count = count + 1 end
    end
  end
  return count
end

---------------------------------------------------------------------------- delivering
local function newId(domain) return randomHex(16) .. "@" .. domain end

-- Tell a local sender what could not be delivered. A bounce has an empty envelope sender, so it can never
-- itself be bounced. False when the notice cannot be stored now but might be later.
local function bounce(config, log, id, from, message, failures)
  local _, _, domain = mail.parseAddress(from)
  local lines, addresses = { "Your message could not be delivered.", "" }, {}
  for address in pairs(failures) do addresses[#addresses + 1] = address end
  table.sort(addresses)
  for _, address in ipairs(addresses) do
    -- The reason may quote another server, so it is made plain text first.
    local reason = tostring(failures[address]):gsub("%c", " ")
    if not utf8.len(reason) then reason = reason:gsub("[\128-\255]", "?") end
    lines[#lines + 1] = address .. ": " .. mail.truncate(reason, 200)
  end
  lines[#lines + 1] = ""
  lines[#lines + 1] = "--- your message ---"
  lines[#lines + 1] = "Subject: " .. message.subject
  lines[#lines + 1] = ""
  lines[#lines + 1] = mail.truncate(message.body, 2048)
  local notice = {
    id = "bounce-" .. deliveryKey(id, table.concat(addresses, ",")) .. "@" .. domain,
    date = now(), from = "mailer-daemon@" .. domain, to = { from },
    subject = mail.truncate("Undelivered: " .. message.subject, mail.MAX_SUBJECT),
    body = table.concat(lines, "\n"), headers = {}, attachments = {},
  }
  local uid, _, reason, permanent = server.put(config, from, notice, { bounce = true })
  if uid then
    log("bounce to " .. from .. " for " .. table.concat(addresses, " "))
  elseif permanent then
    log("dropped bounce to " .. from .. ": " .. tostring(reason))
  else
    log("bounce to " .. from .. " waits: " .. tostring(reason))
    return false
  end
  return true
end

--- Offer a message for some recipients of one remote domain to its mail server.
-- @return delivered {address = true}, failed {address = {reason, permanent}}
local function deliverRemote(config, domain, recipients, from, message)
  local delivered, failed = {}, {}
  local function all(reason, permanent)
    for _, address in ipairs(recipients) do failed[address] = { reason, permanent } end
    return delivered, failed
  end

  local records, code, problem = dns.mx(domain)
  if not records then
    if code == "not_found" then return all(domain .. " does not accept mail (no MX record)", true) end
    return all("cannot look up " .. domain .. ": " .. tostring(problem), false)
  end

  local _, _, ownDomain = mail.parseAddress(from)
  local last = "no mail server answered"
  for i = 1, math.min(#records, 4) do
    local host = records[i].d
    local conn
    ---@cast host string
    conn, code, problem = net.connect(host, mail.PORT, config.timeout)
    if not conn then
      last = host .. ": " .. tostring(code)
    else
      local function request(value)
        local sent = conn:send(mail.encode(value) .. "\n", config.timeout)
        if not sent then return nil end
        local line = conn:readLine(config.timeout, mail.MAX_LINE)
        return line and json.decode(line, mail.MAX_LINE)
      end
      local reply = request({ op = "hello", domain = ownDomain })
      if reply and reply.ok == true then
        reply = request({
          op = "deliver", from = from, to = recipients,
          message = {
            id = message.id, date = message.date, subject = message.subject, body = message.body,
            headers = message.headers, attachments = json.array(message.attachments),
          },
        })
      end
      conn:close()
      if not reply then
        last = host .. ": the connection was lost"
      elseif reply.ok ~= true then
        return all(host .. " refused: " .. tostring(reply.message), reply.permanent == true)
      else
        local accepted, refused = {}, {}
        for _, address in ipairs(type(reply.delivered) == "table" and reply.delivered or {}) do
          accepted[address] = true
        end
        for _, item in ipairs(type(reply.failed) == "table" and reply.failed or {}) do
          if type(item) == "table" and type(item.to) == "string" then refused[item.to] = item end
        end
        for _, address in ipairs(recipients) do
          if accepted[address] then
            delivered[address] = true
          elseif refused[address] then
            failed[address] = { tostring(refused[address].message), refused[address].permanent == true }
          else
            failed[address] = { host .. " did not answer for this address", false }
          end
        end
        return delivered, failed
      end
    end
  end
  return all(last, false)
end

local function deliverLocal(config, address, message)
  local targets = server.expand(config, address)
  if #targets == 0 then return "no such user: " .. address, true end
  local reason, temporary = nil, false
  local stored = 0
  for _, target in ipairs(targets) do
    local uid, _, problem, permanent = server.put(config, target, message)
    if uid then
      stored = stored + 1
    else
      reason = problem
      if not permanent then temporary = true end
    end
  end
  if not reason then return nil end
  return reason, not temporary
end

--- One delivery attempt for a queued message.
function server.process(config, id, log)
  local path = fs.combine(queueDir(config), id)
  local entry, message = readRecord(path)
  if not entry then
    if fs.exists(path) then
      log("discarding damaged queue entry " .. id)
      fs.delete(path)
    end
    return
  end
  local delivered, failed, remote, domains = {}, {}, {}, {}
  for _, address in ipairs(entry.to) do
    local _, _, domain = mail.parseAddress(address)
    if not domain then
      failed[address] = { "bad address", true }
    elseif server.isLocal(config, domain) then
      local reason, permanent = deliverLocal(config, address, message)
      if reason then failed[address] = { reason, permanent } else delivered[address] = true end
    else
      if not remote[domain] then
        remote[domain] = {}
        domains[#domains + 1] = domain
      end
      table.insert(remote[domain], address)
    end
  end
  for _, domain in ipairs(domains) do
    local ok, bad = deliverRemote(config, domain, remote[domain], entry.from, message)
    for address in pairs(ok) do delivered[address] = true end
    for address, failure in pairs(bad) do failed[address] = failure end
  end

  -- The network calls above yield: an admin may have removed the entry meanwhile.
  if not fs.exists(path) then return end
  local expired = now() - entry.created >= config.expire
  local waiting, bounced, lastError = {}, {}, nil
  for _, address in ipairs(entry.to) do
    local failure = failed[address]
    if delivered[address] then
      log("delivered " .. message.id .. " to " .. address)
    elseif failure and (failure[2] or expired) then
      bounced[address] = failure[2] and failure[1] or ("gave up after retrying: " .. failure[1])
    else
      waiting[#waiting + 1] = address
      lastError = failure and failure[1]
    end
  end
  if next(bounced) then
    if entry.from == "" then
      log("dropped undeliverable bounce " .. message.id)
    elseif not bounce(config, log, message.id, entry.from, message, bounced) then
      -- The sender has no room to be told: keep the message rather than lose it silently, for a while.
      if now() - entry.created < 2 * config.expire then
        for address, reason in pairs(bounced) do
          waiting[#waiting + 1] = address
          lastError = reason
        end
      else
        log("gave up telling " .. entry.from .. " about " .. message.id)
      end
    end
  end
  if #waiting == 0 then
    fs.delete(path)
    return
  end
  entry.to = waiting
  entry.attempts = entry.attempts + 1
  local delay = tonumber(config.retry[math.min(entry.attempts, #config.retry)]) or 60
  entry.next = now() + delay
  if not expired then entry.next = math.min(entry.next, entry.created + config.expire) end
  entry.error = mail.truncate(tostring(lastError), 200)
  writeEntry(config, id, entry, message)
  log(("deferred %s (%s)"):format(message.id, entry.error))
end

---------------------------------------------------------------------------- protocol
-- Sliding windows: true when another event is allowed for key.
local function limiter()
  local buckets, size = {}, 0
  return function(key, limit, window, record)
    local time = os.clock()
    local bucket = buckets[key]
    if not bucket then
      if size >= 256 then buckets, size = {}, 0 end
      bucket = {}
      buckets[key], size = bucket, size + 1
    end
    while bucket[1] and time - bucket[1] >= window do table.remove(bucket, 1) end
    if #bucket >= limit then return false end
    if record ~= false then bucket[#bucket + 1] = time end
    return true
  end
end

local function failure(code, message, extra)
  local reply = { ok = false, code = code, message = message }
  for key, value in pairs(extra or {}) do reply[key] = value end
  return reply
end

-- Does the connection come from one of the domain's mail hosts? nil when DNS cannot say now.
local function fromMailHost(domain, source)
  local records, code = dns.mx(domain)
  if not records then
    if code == "not_found" then return false end
    return nil
  end
  local unknown = false
  for i = 1, math.min(#records, 8) do
    local list
    list, code = dns.resolve(records[i].d, "A")
    if list then
      for _, rr in ipairs(list) do
        if rr.t == "A" and rr.a == source then return true end
      end
    elseif code ~= "not_found" then
      unknown = true
    end
  end
  if unknown then return nil end
  return false
end

local handlers = {}

function handlers.hello(context, request)
  local domain = dns.parseName(request.domain)
  if not domain then return failure("invalid", "bad domain") end
  context.hello = domain
  return { ok = true, domain = context.config.domains[1] }
end

function handlers.deliver(context, request)
  local config, conn = context.config, context.conn
  if not context.hello then return failure("invalid", "say hello first") end
  if not context.allow("deliver " .. conn.remoteAddress, config.deliverLimit, 60) then
    return failure("rate_limited", "too many deliveries, try later")
  end
  local from, domain = request.from, context.hello
  if from ~= "" then
    local _
    from, _, domain = mail.parseAddress(from)
    if not from then return failure("invalid", "bad sender", { permanent = true }) end
  end
  if server.isLocal(config, domain) then
    context.log("refused " .. conn.remoteAddress .. " claiming our domain " .. domain)
    return failure("denied", "mail from " .. domain .. " must be submitted by logging in", { permanent = true })
  end
  local verified = fromMailHost(domain, conn.remoteAddress)
  if verified == nil then return failure("unreachable", "cannot check the sender's MX record now") end
  if not verified then
    context.log("refused " .. conn.remoteAddress .. ": not a mail server of " .. domain)
    return failure("denied", conn.remoteAddress .. " is not a mail server of " .. domain)
  end

  if type(request.to) ~= "table" or #request.to == 0 or #request.to > mail.MAX_RECIPIENTS then
    return failure("invalid", "bad recipient list", { permanent = true })
  end
  local raw = request.message
  local message, code, problem = mail.checkMessage(raw)
  if not message then return failure(code, problem, { permanent = true }) end
  local id, date = raw.id, raw.date
  if type(id) ~= "string" or #id > 128 or not id:match("^[%w%._@%-]+$") or type(date) ~= "number"
      or date ~= math.floor(date) or date < 0 or date > 1e11 then
    return failure("invalid", "bad message id or date", { permanent = true })
  end
  ---@cast message table
  message.id, message.date = id, date
  message.from = from ~= "" and from or ("mailer-daemon@" .. domain)

  -- The To line shows everyone the sender addressed, not only the recipients on this server.
  message.to = {}
  for part in tostring(message.headers.To or ""):gmatch("[^,%s]+") do
    local address = mail.parseAddress(part)
    if address and #message.to < mail.MAX_RECIPIENTS then message.to[#message.to + 1] = address end
  end

  local delivered, failed, envelope = {}, {}, {}
  for _, value in ipairs(request.to) do
    local address, _, recipientDomain = mail.parseAddress(value)
    local reason, permanent
    if not address then
      reason, permanent = "bad address", true
    elseif not server.isLocal(config, recipientDomain) then
      reason, permanent = "this server does not relay mail to " .. recipientDomain, true
    else
      envelope[#envelope + 1] = address
    end
    if reason then failed[#failed + 1] = { to = tostring(value):sub(1, 200), code = "denied", message = reason, permanent = permanent } end
  end
  if #message.to == 0 then message.to = envelope end
  for _, address in ipairs(envelope) do
    local reason, permanent = deliverLocal(config, address, message)
    if reason then
      local kind = reason:match("^no such user") and "not_found" or "limit"
      failed[#failed + 1] = { to = address, code = kind, message = reason, permanent = permanent }
    else
      delivered[#delivered + 1] = address
      context.log("received " .. id .. " from " .. message.from .. " for " .. address)
    end
  end
  return { ok = true, delivered = json.array(delivered), failed = json.array(failed) }
end

local function tooManyFailures(context)
  return not context.allow("auth " .. context.conn.remoteAddress, 5, 60, false)
end

handlers["auth-start"] = function(context, request)
  context.user, context.challenge = nil, nil
  if tooManyFailures(context) then return failure("rate_limited", "too many failed logins, wait a minute") end
  local address, _, domain = mail.parseAddress(request.account)
  if not address then return failure("invalid", "the account must look like name@domain") end
  local config = context.config
  local record = server.account(config, address)
  local nonce = auth.nonce()
  context.challenge = { address = address, domain = domain, nonce = nonce }
  -- Members of the domain are asked for at the members server; a local account of the same name wins.
  local client = context.members
  if client and client.domain == domain and server.isLocal(config, domain) and not (record and record.verifier)
      and not config.aliases[address] then
    local name = address:match("^[^@]+")
    local asked, code, problem = client:challenge(name)
    if not asked then
      context.challenge = nil
      return failure(code, problem)
    end
    context.challenge.member = name
    return { ok = true, salt = asked.salt, iterations = asked.iterations, nonce = nonce }
  end
  -- An unknown account gets a stable, plausible salt so that names cannot be probed here.
  local salt = record and record.salt
    or crypto().toHex(crypto().hmacSha256(context.secret, address)):sub(1, 32)
  return { ok = true, salt = salt, iterations = record and record.iterations or config.iterations, nonce = nonce }
end

handlers["auth-proof"] = function(context, request)
  local challenge = context.challenge
  context.challenge = nil
  if not challenge then return failure("invalid", "start with auth-start") end
  if tooManyFailures(context) then return failure("rate_limited", "too many failed logins, wait a minute") end
  if challenge.member then
    local person, code, problem = context.members:verify(challenge.member, challenge.domain, challenge.nonce,
      request.proof)
    if not person then
      if code ~= "denied" then return failure(code, problem) end
      context.allow("auth " .. context.conn.remoteAddress, 5, 60)
      context.log("failed login for " .. challenge.address .. " from " .. context.conn.remoteAddress)
      return failure("denied", "wrong address or password")
    end
    local box = server.memberBox(context.config, challenge.address, person.tag, nil)
    if not box then return failure("limit", "the server could not make your mailbox") end
    context.user = { address = challenge.address, member = true, tag = person.tag }
    return { ok = true, address = challenge.address }
  end
  local record = server.account(context.config, challenge.address)
  if not record or not record.verifier or not auth.check(record.verifier, mail.SERVICE, challenge.domain, challenge.address,
      challenge.nonce, request.proof) then
    context.allow("auth " .. context.conn.remoteAddress, 5, 60)
    context.log("failed login for " .. challenge.address .. " from " .. context.conn.remoteAddress)
    return failure("denied", "wrong address or password")
  end
  context.user = { address = challenge.address, verifier = record.verifier }
  return { ok = true, address = challenge.address }
end

-- Everything below acts only on the mailbox which was logged in to; no request names another.
local private = {}

function private.folders(context)
  local config, address = context.config, context.user.address
  local used, count = server.usage(config, address)
  return { ok = true, folders = server.folders(config, address), used = used, quota = server.quota(config, address),
    messages = count, maxMessages = config.maxMessages }
end

function private.list(context, request)
  local list, total, problem = server.list(context.config, context.user.address, request.folder,
    request.offset, request.limit)
  if not list then return failure(total, problem) end
  return { ok = true, total = total, messages = json.array(list) }
end

function private.fetch(context, request)
  local message, code, problem = server.fetch(context.config, context.user.address, request.folder, request.uid,
    request.peek == true)
  if not message then return failure(code, problem) end
  return { ok = true, message = message }
end

local function outcome(ok, code, problem)
  if not ok then return failure(code, problem) end
  return { ok = true }
end

function private.move(context, request)
  return outcome(server.move(context.config, context.user.address, request.folder, request.uid, request.to))
end

function private.delete(context, request)
  return outcome(server.delete(context.config, context.user.address, request.folder, request.uid))
end

function private.mark(context, request)
  return outcome(server.mark(context.config, context.user.address, request.folder, request.uid, request.read))
end

function private.submit(context, request)
  local config, from = context.config, context.user.address
  local _, _, domain = mail.parseAddress(from)
  if type(request.to) ~= "table" then return failure("invalid", "no recipient") end
  ---@type string[]?, any, any
  local to, code, problem = mail.parseRecipients(request.to)
  if not to then return failure(code, problem) end
  -- bcc is in the envelope only: it is never written into the message.
  ---@type string[]?
  local all = to
  if type(request.bcc) == "table" and #request.bcc > 0 then
    local both = {}
    for _, address in ipairs(to) do both[#both + 1] = address end
    for _, address in ipairs(request.bcc) do
      if type(address) ~= "string" then return failure("invalid", "bad address") end
      both[#both + 1] = address
    end
    all, code, problem = mail.parseRecipients(both)
    if not all then return failure(code, problem) end
  end
  local message
  message, code, problem = mail.checkMessage(request.message)
  if not message then return failure(code, problem) end
  for name in pairs(message.headers) do
    if name:lower() == "bcc" then message.headers[name] = nil end
  end
  for _, address in ipairs(all --[[@as string[] ]]) do
    local _, _, recipientDomain = mail.parseAddress(address)
    if server.isLocal(config, recipientDomain) and #server.expand(config, address) == 0 then
      return failure("not_found", "no such user: " .. address)
    end
  end
  local mine = 0
  local queue = server.queue(config)
  for _, entry in ipairs(queue) do
    if entry.from == from then mine = mine + 1 end
  end
  if mine >= config.queuePerAccount or #queue >= config.queueLimit then
    return failure("limit", "too many messages are still waiting to be delivered")
  end
  if not context.allow("submit " .. from, config.submitLimit, config.submitWindow) then
    return failure("rate_limited", "you are sending too fast, try again later")
  end

  ---@cast message table
  message.id, message.date, message.from, message.to = newId(domain), now(), from, to
  -- The receiving server applies the same rules to what is sent, including the To line added here.
  message.headers.To = table.concat(to, ", ")
  local checked
  checked, code, problem = mail.checkMessage({ subject = message.subject, body = message.body,
    headers = message.headers, attachments = message.attachments })
  if not checked then return failure(code, problem) end
  local uid
  uid, code, problem = server.put(config, from, message, { folder = "sent", read = true })
  if not uid then return failure(code, problem) end
  local queueId = ("%d-%s"):format(message.date, randomHex(6))
  local ok, writeCode, writeProblem = writeEntry(config, queueId,
    { from = from, to = all, created = message.date, attempts = 0, next = 0 }, message)
  if not ok then
    server.delete(config, from, "sent", uid)
    server.delete(config, from, "trash", uid)
    return failure(writeCode, "the server's disk is full (" .. tostring(writeProblem) .. ")")
  end
  context.wake()
  return { ok = true, id = message.id, uid = uid }
end

--- Answer one decoded request. context = {config, conn, log, allow, secret, wake}
function server.handle(context, request)
  local op = request.op
  if type(op) ~= "string" then return failure("invalid", "missing op") end
  if handlers[op] then return handlers[op](context, request) end
  if not private[op] then return failure("invalid", "unknown op") end
  local user = context.user
  local record = user and server.account(context.config, user.address)
  local stale
  if user and user.member then
    stale = not record or not record.member or record.off or record.tag ~= user.tag
  else
    stale = not record or record.verifier ~= user.verifier
  end
  if stale then
    context.user = nil
    return failure("denied", "log in first")
  end
  return private[op](context, request)
end

--- Listen and deliver on a net scheduler. Options: scheduler (required), config (function returning the
-- current configuration or nil, code, message), log (function(line)).
function server.start(options)
  local scheduler, load = options.scheduler, options.config
  local log = options.log or function(_) end
  local config, code, message = load()
  if not config then return nil, code, message end

  local secretPath = fs.combine(config.data, "secret")
  local secret = store.read(secretPath)
  if not secret then
    secret = randomHex(32)
    local ok
    ok, code, message = store.writeAtomic(secretPath, secret)
    if not ok then return nil, code, message end
  end
  for _, address in ipairs(server.users(config)) do
    recover(userDir(config, address))
    for _, folder in ipairs(mail.FOLDERS) do recover(folderDir(config, address, folder)) end
  end

  local allow = limiter()
  local wanted, closed = false, false
  local function wake()
    wanted = true
    os.queueEvent("trunkline_mail_queue")
  end

  local sources = {}
  local function session(conn)
    local source = conn.remoteAddress
    sources[source] = (sources[source] or 0) + 1
    local ok, err = pcall(function()
      local context = { conn = conn, log = log, allow = allow, secret = secret, wake = wake,
        members = options.members }
      local function reply(value) return conn:send(mail.encode(value) .. "\n", 30) end
      if sources[source] > 4 then
        reply(failure("limit", "too many connections from your computer"))
        return
      end
      local bad = 0
      for _ = 1, 200 do
        local line, readCode = conn:readLine(60, mail.MAX_LINE)
        if not line then
          if readCode == "too_large" then reply(failure("too_large", "line too long")) end
          return
        end
        local request = json.decode(line, mail.MAX_LINE)
        local answer
        if request and request.op == "quit" then
          return
        elseif request then
          local current, _, problem = load()
          if not current then
            log("configuration: " .. tostring(problem))
            answer = failure("unreachable", "the mail server is misconfigured")
          else
            context.config = current
            local handled, result = pcall(server.handle, context, request)
            if handled then
              answer = result
            else
              log("error: " .. tostring(result))
              answer = failure("unreachable", "the server could not do that")
            end
          end
        else
          answer, bad = failure("invalid", "malformed request"), bad + 1
        end
        if not reply(answer) or bad >= 3 then return end
      end
    end)
    sources[source] = sources[source] - 1
    if sources[source] == 0 then sources[source] = nil end
    if not ok then error(err, 0) end
  end

  local listener
  listener, code, message = net.serve(config.port, session, {
    scheduler = scheduler, maxClients = 12, idleTimeout = 60,
    onError = function(err) log("error: " .. tostring(err)) end,
  })
  if not listener then return nil, code, message end

  if options.members then
    scheduler:spawn(function()
      options.members:watch(function(removed)
        local current = load()
        if current then server.syncMembers(current, options.members, removed) end
      end)
    end)
  end

  local busy, running = {}, 0
  scheduler:spawn(function()
    while not closed do
      wanted = false
      local current = load()
      if current then
        for _, entry in ipairs(server.queue(current)) do
          if running >= 3 then break end
          if not busy[entry.id] and (tonumber(entry.next) or 0) <= now() then
            busy[entry.id], running = true, running + 1
            scheduler:spawn(function()
              local ok, err = pcall(server.process, current, entry.id, log)
              if not ok then log("delivery error: " .. tostring(err)) end
              busy[entry.id], running = nil, running - 1
            end)
          end
        end
      end
      net.wait(function() return wanted or closed end, 1)
    end
  end)

  return {
    close = function()
      closed = true
      listener.close()
    end,
  }
end

return server
