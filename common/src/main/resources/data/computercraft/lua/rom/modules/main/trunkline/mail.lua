-- Trunkline: mail client and the rules shared with the mail server (docs/protocols/basics.md).
--
-- Wire format: stream port 25, one JSON object per line.
--   any     {"op":"hello","domain"}
--   server  {"op":"deliver","from","to":[..],"message":{id,date,subject,body,headers,attachments}}
--             -> {"ok":true,"delivered":[..],"failed":[{"to","code","message","permanent"}]}
--   client  {"op":"auth-start","account"} -> {"ok":true,"salt","iterations","nonce"}
--           {"op":"auth-proof","proof"}   -> {"ok":true,"address"}
--           The proof is the contract's challenge login with service "mail", serverName = the domain of the
--           address and account = the whole address, both taken from the client's own settings.
--           {"op":"folders"} {"op":"list","folder","offset"?,"limit"?} {"op":"fetch","folder","uid"}
--           {"op":"move","folder","uid","to"} {"op":"delete","folder","uid"} (outside trash: to trash)
--           {"op":"mark","folder","uid","read"} {"op":"submit","to":[..],"bcc"?:[..],"message":{..}} {"op":"quit"}
--           fetch with "peek":true leaves the message unread.
--   errors  {"ok":false,"code","message"}
local net = require("trunkline.net")
local dns = require("trunkline.dns")
local json = require("trunkline.json")
local auth = require("trunkline.auth")
local store = require("trunkline.store")

local mail = {}

mail.PORT = 25
mail.SERVICE = "mail"
mail.ACCOUNT_FILE = "/.trunkline/mail.cfg"
mail.FOLDERS = { "inbox", "sent", "trash" }
mail.MAX_MESSAGE = 32768        -- subject, body, headers and decoded attachments together
mail.MAX_ATTACHMENTS = 16384    -- decoded bytes, all attachments together
mail.MAX_ATTACHMENT_COUNT = 8
mail.MAX_RECIPIENTS = 16
mail.MAX_SUBJECT = 200
mail.MAX_NAME = 64
mail.MAX_ENCODED = 60000        -- one message as JSON; leaves room for the envelope in a 64 KiB line
mail.MAX_LINE = 65536
mail.POLL_SECONDS = 10          -- how often receive() looks
mail.TRIES = 3                  -- how often receive() hands over a message whose handler fails

---------------------------------------------------------------------------- text
--- True for valid UTF-8 without control characters (multiline also allows tab, CR and LF).
function mail.validText(text, multiline)
  if type(text) ~= "string" or not utf8.len(text) then return false end
  if multiline then return not text:find("[%z\1-\8\11\12\14-\31\127]") end
  return not text:find("[%z\1-\31\127]")
end

--- At most max bytes of text, never cutting a UTF-8 character in half.
function mail.truncate(text, max)
  if #text <= max then return text end
  local cut = max
  while cut > 0 do
    local following = text:byte(cut + 1)
    if following < 0x80 or following >= 0xC0 then break end
    cut = cut - 1
  end
  return text:sub(1, cut)
end

--- "local@domain" in lower case, then the two parts; or nil, "invalid", message.
function mail.parseAddress(text)
  if type(text) ~= "string" or #text > 200 then return nil, "invalid", "bad address" end
  local name, domain = text:lower():match("^%s*([^@%s]+)@([^@%s]+)%s*$")
  if not name then return nil, "invalid", "'" .. mail.truncate(text, 40) .. "' is not name@domain" end
  if #name > 32 or not name:match("^[a-z0-9][a-z0-9%._%-]*$") or name:find("..", 1, true)
      or name:sub(-1) == "." then
    return nil, "invalid", "bad name before the @ (letters, digits, . _ -)"
  end
  local parsed = dns.parseName(domain)
  if not parsed or not parsed:find(".", 1, true) or parsed:find("_", 1, true) or #parsed > 128 then
    return nil, "invalid", "bad domain after the @"
  end
  return name .. "@" .. parsed, name, parsed
end

--- A list of distinct addresses from "a@x.craft, b@y.craft".
function mail.parseRecipients(text)
  local list, seen = {}, {}
  local parts = {}
  if type(text) == "table" then
    parts = text
  else
    for part in tostring(text):gmatch("[^,;%s]+") do parts[#parts + 1] = part end
  end
  for _, part in ipairs(parts) do
    local address, _, message = mail.parseAddress(part)
    if not address then return nil, "invalid", message end
    if not seen[address] then
      seen[address] = true
      list[#list + 1] = address
    end
    if #list > mail.MAX_RECIPIENTS then
      return nil, "too_large", "more than " .. mail.MAX_RECIPIENTS .. " recipients"
    end
  end
  if #list == 0 then return nil, "invalid", "no recipient" end
  return list
end

---------------------------------------------------------------------------- attachments
--- Whether a name is acceptable on the wire: a plain file name, never a path.
function mail.validName(name)
  return mail.validText(name) and #name >= 1 and #name <= mail.MAX_NAME
    and not name:find("[/\\]") and name ~= "." and name ~= ".."
end

--- A harmless local file name suggested for a received attachment.
function mail.safeName(name)
  name = tostring(name or ""):match("[^/\\]*$")
  name = name:gsub("[^%w%._%-]", "_"):gsub("^%.+", ""):sub(1, mail.MAX_NAME)
  if name == "" then return "attachment" end
  return name
end

local alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
local digits, values = {}, {}
for i = 1, 64 do
  digits[i - 1] = alphabet:sub(i, i)
  values[alphabet:byte(i)] = i - 1
end

function mail.base64Encode(data)
  local out = {}
  for i = 1, #data, 3 do
    local a, b, c = data:byte(i, i + 2)
    local n = a * 65536 + (b or 0) * 256 + (c or 0)
    out[#out + 1] = digits[math.floor(n / 262144)] .. digits[math.floor(n / 4096) % 64]
      .. (b and digits[math.floor(n / 64) % 64] or "=") .. (c and digits[n % 64] or "=")
  end
  return table.concat(out)
end

--- Strict padded base64, or nil.
function mail.base64Decode(text)
  if type(text) ~= "string" or #text % 4 ~= 0 then return nil end
  local body, padding = text:match("^([A-Za-z0-9+/]*)(=*)$")
  if not body or #padding > 2 then return nil end
  local out = {}
  for i = 1, #text, 4 do
    local a, b, c, d = text:byte(i, i + 3)
    local n = (values[a] or 0) * 262144 + (values[b] or 0) * 4096 + (values[c] or 0) * 64 + (values[d] or 0)
    local count = 3
    if i + 3 == #text then count = 3 - #padding end
    local bytes = string.char(math.floor(n / 65536), math.floor(n / 256) % 256, n % 256)
    out[#out + 1] = bytes:sub(1, count)
  end
  return table.concat(out)
end

---------------------------------------------------------------------------- encoding
-- textutils writes every non-ASCII byte as \uXXXX, which can triple a message; raw UTF-8 is equally
-- valid JSON, so strings are only escaped where they must be.
local escapes = { ['"'] = '\\"', ["\\"] = "\\\\", ["\n"] = "\\n", ["\r"] = "\\r", ["\t"] = "\\t" }

local function escape(c)
  return escapes[c] or ("\\u%04x"):format(c:byte())
end

local function encodeInto(value, out, depth)
  local kind = type(value)
  if value == textutils.empty_json_array then
    out[#out + 1] = "[]"
  elseif kind == "string" then
    out[#out + 1] = '"' .. value:gsub('[%z\1-\31"\\\127]', escape) .. '"'
  elseif kind == "number" then
    out[#out + 1] = value == math.floor(value) and ("%.0f"):format(value) or ("%.14g"):format(value)
  elseif kind == "boolean" then
    out[#out + 1] = tostring(value)
  elseif kind == "table" then
    if depth > json.MAX_DEPTH then error("value is nested too deeply", 0) end
    if #value > 0 then
      out[#out + 1] = "["
      for i = 1, #value do
        if i > 1 then out[#out + 1] = "," end
        encodeInto(value[i], out, depth + 1)
      end
      out[#out + 1] = "]"
    else
      local keys = {}
      for key in pairs(value) do keys[#keys + 1] = tostring(key) end
      table.sort(keys)
      out[#out + 1] = "{"
      for i, key in ipairs(keys) do
        if i > 1 then out[#out + 1] = "," end
        encodeInto(key, out, depth + 1)
        out[#out + 1] = ":"
        encodeInto(value[key], out, depth + 1)
      end
      out[#out + 1] = "}"
    end
  else
    error("cannot encode a " .. kind, 0)
  end
end

--- One JSON value on one line.
function mail.encode(value)
  local out = {}
  encodeInto(value, out, 1)
  return table.concat(out)
end

---------------------------------------------------------------------------- messages
local function invalid(message) return nil, "invalid", message end
local function tooLarge(message) return nil, "too_large", message end

--- A checked copy {subject, body, headers, attachments} of a message, and its size in bytes; or nil, code,
-- message. id and date are not included: the accepting server owns them.
function mail.checkMessage(message)
  if type(message) ~= "table" then return invalid("there is no message") end
  local subject, body = message.subject or "", message.body or ""
  if not mail.validText(subject) then return invalid("the subject is not plain text") end
  if #subject > mail.MAX_SUBJECT then return tooLarge("the subject is over " .. mail.MAX_SUBJECT .. " bytes") end
  if not mail.validText(body, true) then return invalid("the body is not plain text") end
  local size = #subject + #body

  local headers, count = {}, 0
  if message.headers ~= nil then
    if type(message.headers) ~= "table" then return invalid("bad headers") end
    for name, value in pairs(message.headers) do
      count = count + 1
      if count > 16 or type(name) ~= "string" or #name > 32 or not name:match("^[%a][%w%-]*$")
          or not mail.validText(value) or #value > 4096 then
        return invalid("bad headers")
      end
      headers[name] = value
      size = size + #name + #value
    end
  end

  local attachments, total = {}, 0
  local list = message.attachments
  if list ~= nil then
    if type(list) ~= "table" then return invalid("bad attachments") end
    local entries = 0
    for _ in pairs(list) do entries = entries + 1 end
    if entries > mail.MAX_ATTACHMENT_COUNT then return tooLarge("too many attachments") end
    for i = 1, entries do
      local item = list[i]
      if type(item) ~= "table" then return invalid("bad attachments") end
      if not mail.validName(item.name) then return invalid("bad attachment name") end
      local kind = item.type or "application/octet-stream"
      if not mail.validText(kind) or #kind > 64 then return invalid("bad attachment type") end
      if type(item.data) ~= "string" or #item.data > mail.MAX_ATTACHMENTS * 2 then
        return tooLarge("attachments are over " .. mail.MAX_ATTACHMENTS .. " bytes")
      end
      local data = mail.base64Decode(item.data)
      if not data then return invalid("attachment data is not base64") end
      total = total + #data
      if total > mail.MAX_ATTACHMENTS then
        return tooLarge("attachments are over " .. mail.MAX_ATTACHMENTS .. " bytes")
      end
      attachments[i] = { name = item.name, type = kind, data = item.data }
      size = size + #item.name + #data
    end
  end
  if size > mail.MAX_MESSAGE then return tooLarge("the message is over " .. mail.MAX_MESSAGE .. " bytes") end
  local out = { subject = subject, body = body, headers = headers, attachments = json.array(attachments) }
  if #mail.encode(out) > mail.MAX_ENCODED then return tooLarge("the message is too large to send") end
  return out, size
end

--- An attachment table from a file name and its bytes.
function mail.attachment(name, data)
  local extension = name:lower():match("%.(%w+)$")
  local types = { txt = "text/plain", lua = "text/x-lua", nfp = "image/x-nfp", json = "application/json" }
  return { name = mail.safeName(name), type = types[extension] or "application/octet-stream",
    data = mail.base64Encode(data) }
end

local function prefixed(prefix, subject)
  if subject:sub(1, #prefix):lower() == prefix:lower() then return subject end
  return mail.truncate(prefix .. " " .. subject, mail.MAX_SUBJECT)
end

local function quote(body)
  local out = {}
  for line in (mail.truncate(body, 8192) .. "\n"):gmatch("([^\n]*)\n") do out[#out + 1] = "> " .. line end
  return table.concat(out, "\n")
end

--- A draft answering a fetched message {from, to, subject, body, id}. all includes the other recipients.
function mail.reply(message, own, all)
  local to = { message.from }
  -- Replying to something we sent goes to the people it was sent to.
  if message.from == own then to = {} end
  if all or message.from == own then
    for _, address in ipairs(message.to or {}) do
      if address ~= own and address ~= message.from then to[#to + 1] = address end
    end
  end
  if #to == 0 then to = { message.from } end
  return {
    to = table.concat(to, ", "), subject = prefixed("Re:", message.subject or ""),
    body = "\n\n" .. message.from .. " wrote:\n" .. quote(message.body or ""),
    headers = message.id and { ["In-Reply-To"] = message.id } or {}, attachments = {},
  }
end

--- A draft passing a fetched message on, with its attachments.
function mail.forward(message)
  local attachments = {}
  for i, item in ipairs(message.attachments or {}) do
    attachments[i] = { name = item.name, type = item.type, data = item.data }
  end
  return {
    to = "", subject = prefixed("Fwd:", message.subject or ""),
    body = "\n\n---- forwarded ----\nFrom: " .. message.from .. "\nSubject: " .. (message.subject or "")
      .. "\n\n" .. mail.truncate(message.body or "", 24576),
    headers = {}, attachments = attachments,
  }
end

---------------------------------------------------------------------------- the client
local Session = {}
Session.__index = Session

--- The mail hosts of a domain in order of preference, or nil, code, message.
function mail.servers(domain)
  local records, code, message = dns.mx(domain)
  if not records then
    if code == "not_found" then return nil, "not_found", domain .. " has no mail server (MX record)" end
    return nil, code, message
  end
  local out = {}
  for i = 1, math.min(#records, 4) do out[i] = records[i].d end
  return out
end

--- Connect to the server of an address. Options: server (host or address), port (25), timeout (10).
function mail.open(address, options)
  options = options or {}
  local full, _, domain = mail.parseAddress(address)
  if not full then return nil, "invalid", "the address must look like name@domain.craft" end
  local hosts, code, message = { options.server }, nil, nil
  if not options.server then
    hosts, code, message = mail.servers(domain)
    if not hosts then return nil, code, message end
  end
  local timeout = options.timeout or 10
  local conn
  for _, host in ipairs(hosts) do
    conn, code, message = net.connect(host, options.port or mail.PORT, timeout)
    if conn then break end
  end
  if not conn then return nil, code, "cannot reach the mail server: " .. tostring(message) end
  return setmetatable({ conn = conn, address = full, domain = domain, timeout = timeout }, Session)
end

--- One request and its reply. nil, code, message on failure.
function Session:request(message)
  local ok, line = pcall(mail.encode, message)
  if not ok or #line >= mail.MAX_LINE then return nil, "too_large", "the request is too large" end
  local sent, code, reason = self.conn:send(line .. "\n", self.timeout)
  if not sent then return nil, code or "closed", reason or "connection lost" end
  local text
  text, code, reason = self.conn:readLine(self.timeout, mail.MAX_LINE)
  if not text then return nil, code or "closed", reason or "connection lost" end
  local reply = json.decode(text, mail.MAX_LINE)
  if not reply then return nil, "invalid", "malformed reply from the mail server" end
  if reply.ok ~= true then
    return nil, tostring(reply.code or "invalid"), tostring(reply.message or "the server refused")
  end
  return reply
end

--- Log in with a password, or with the table a previous login returned (so it need not be typed again).
-- @return {salt, iterations, verifier} to keep, or nil, code, message
function Session:login(secret)
  local start, code, message = self:request({ op = "auth-start", account = self.address })
  if not start then return nil, code, message end
  local crypto = net.raw().crypto
  local verifier
  if type(secret) == "table" then
    if secret.salt ~= start.salt or secret.iterations ~= start.iterations then
      return nil, "denied", "the saved login is out of date; type your password"
    end
    verifier = crypto.fromHex(secret.verifier)
  else
    if type(start.salt) ~= "string" or #start.salt > 128 or not start.salt:match("^%x+$") or #start.salt % 2 ~= 0 then
      return nil, "invalid", "malformed reply from the mail server"
    end
    verifier, code, message = auth.verifier(secret, crypto.fromHex(start.salt), start.iterations)
    if not verifier then return nil, code, message end
  end
  local proof = auth.proof(verifier, mail.SERVICE, self.domain, self.address, tostring(start.nonce))
  local reply
  reply, code, message = self:request({ op = "auth-proof", proof = crypto.toHex(proof) })
  if not reply then return nil, code, message end
  return { salt = start.salt, iterations = start.iterations, verifier = crypto.toHex(verifier) }
end

--- {folders = {{name, total, unread}}, used, quota, messages, maxMessages}
function Session:folders()
  return self:request({ op = "folders" })
end

--- {total, offset, messages = {{uid, from, to, subject, date, size, read, attachments}}}, newest first.
function Session:list(folder, offset, limit)
  return self:request({ op = "list", folder = folder, offset = offset, limit = limit })
end

--- The whole message: {uid, id, from, to, date, read, subject, body, headers, attachments}. With peek it stays
-- unread.
function Session:fetch(folder, uid, peek)
  local reply, code, message = self:request({ op = "fetch", folder = folder, uid = uid, peek = peek or nil })
  if not reply then return nil, code, message end
  if type(reply.message) ~= "table" then return nil, "invalid", "malformed reply from the mail server" end
  return reply.message
end

function Session:move(folder, uid, to)
  return self:request({ op = "move", folder = folder, uid = uid, to = to })
end

--- Delete: to the trash, or for good when already there.
function Session:delete(folder, uid)
  return self:request({ op = "delete", folder = folder, uid = uid })
end

function Session:mark(folder, uid, read)
  return self:request({ op = "mark", folder = folder, uid = uid, read = read })
end

--- Send {to = "a@x, b@y" or list, bcc?, subject, body, headers, attachments}. Those in bcc get it without
-- anybody seeing their address; `to` needs at least one (your own, for a newsletter). @return {id, uid}
function Session:submit(draft)
  local to, code, message = mail.parseRecipients(draft.to or "")
  if not to then return nil, code, message end
  local bcc
  if draft.bcc ~= nil and draft.bcc ~= "" and not (type(draft.bcc) == "table" and #draft.bcc == 0) then
    bcc, code, message = mail.parseRecipients(draft.bcc)
    if not bcc then return nil, code, message end
  end
  local checked
  checked, code, message = mail.checkMessage(draft)
  if not checked then return nil, code, message end
  return self:request({ op = "submit", to = to, bcc = bcc, message = checked })
end

function Session:close()
  if not self.conn.closed then
    self.conn:send(mail.encode({ op = "quit" }) .. "\n", 2)
    self.conn:close()
  end
end

---------------------------------------------------------------------------- answering mail
-- The unread messages of the inbox, the oldest first.
local function unread(session)
  local found, offset = {}, 0
  repeat
    local reply, code, message = session:list("inbox", offset, 25)
    if not reply then return nil, code, message end
    local page = reply.messages or {}
    for _, summary in ipairs(page) do
      if not summary.read then table.insert(found, 1, summary.uid) end
    end
    offset = offset + #page
  until #page == 0 or offset >= (reply.total or 0)
  return found
end

--- Hand every unread message of the inbox to onMessage(message), then keep looking until stopped() is true.
-- account: {address, password or login, server?}, as mail.loadAccount() gives. A message is marked read only after
-- onMessage returned without an error (and not false); one which fails 3 times is left unread until the next start.
-- Returns true, or nil, code, message when the server does not accept the account.
function mail.receive(account, onMessage, stopped)
  local handled, failures = {}, {}
  stopped = stopped or function() return false end
  local function round(session)
    for _, uid in ipairs(unread(session) or {}) do
      if stopped() then return end
      if not handled[uid] and (failures[uid] or 0) < mail.TRIES then
        local message = session:fetch("inbox", uid, true)
        if message then
          local ok, result = pcall(onMessage, message)
          if not ok and result == "Terminated" then error(result, 0) end
          if ok and result ~= false then
            handled[uid] = true
          else
            failures[uid] = (failures[uid] or 0) + 1
            if not ok then printError("mail: " .. tostring(result)) end
          end
        end
      end
      -- Also a message handled before: when the connection was lost, it is marked on the next one.
      if handled[uid] then session:mark("inbox", uid, true) end
    end
  end
  while not stopped() do
    local session, code, message = mail.open(account.address, { server = account.server })
    if session then
      local login
      login, code, message = session:login(account.login or account.password)
      if login then
        round(session)
      elseif code == "denied" or code == "invalid" then
        session:close()
        return nil, code, message
      end
      session:close()
    elseif code == "invalid" then
      return nil, code, message
    end
    for _ = 1, mail.POLL_SECONDS do
      if stopped() then break end
      sleep(1)
    end
  end
  return true
end

---------------------------------------------------------------------------- the saved account
--- {address, server?, login?}, or nil.
function mail.loadAccount(path)
  local account = store.readTable(path or mail.ACCOUNT_FILE)
  if type(account) ~= "table" or not mail.parseAddress(account.address) then return nil end
  return account
end

function mail.saveAccount(account, path)
  return store.writeTable(path or mail.ACCOUNT_FILE, account)
end

function mail.forgetAccount(path)
  fs.delete(path or mail.ACCOUNT_FILE)
end

return mail
