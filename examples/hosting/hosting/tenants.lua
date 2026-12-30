-- trunkline.tenants: several customers' sites on one computer (docs/SHARING.md): accounts, space, their files,
-- serving them with a few ready parts, and their own domains. No customer code is ever run, because CC's Lua
-- cannot bound the memory a program takes. trunkline.hostd builds a storefront on top.
-- Failures return nil, code, message. Codes: denied invalid not_found expired revoked used_up full limit busy
-- rate_limited storage_full quota conflict review.
local http = require("trunkline.http")
local store = require("trunkline.store")
local web = require("trunkline.web")
local limit = require("trunkline.limit")
-- The members package, loaded when a host is opened: a customer's 'hostd put' needs this folder alone.
local function portal() return require("accounts.portal") end
local secure = require("trunkline.secure")

local tenants = {}

tenants.MAX_FILE, tenants.MAX_FILES, tenants.FILE_COST = 12288, 20, 256
tenants.MAX_ENTRIES, tenants.MAX_TEXT = 30, 200
tenants.RESERVE = 40000 -- disk kept free for the computer itself
tenants.MAX_DOMAINS, tenants.MAX_PENDING = 4, 8 -- per customer; requests waiting, for the whole host
-- A server has 32 certificates; one is the host's own.
tenants.MAX_SERVED = 31
tenants.PENDING_HOURS = 24
tenants.COUNTER_SECONDS = 60
tenants.CHECK_SECONDS = 3600

tenants.TYPES = { html = "text/html; charset=utf-8", txt = "text/plain; charset=utf-8", nfp = "image/nfp",
  bimg = "image/bimg" }
local RESERVED = { www = true, mail = true, admin = true, host = true, api = true, ns = true, ftp = true,
  bank = true, root = true, secure = true, login = true, support = true }

local function now() return os.epoch("utc") end

function tenants.validName(name)
  return type(name) == "string" and #name >= 2 and #name <= 20 and name:match("^[a-z0-9][a-z0-9%-]*$") ~= nil
    and name:sub(-1) ~= "-" and not RESERVED[name]
end

--- A customer's file name: at most one folder, known kinds only, nothing hidden and no code.
function tenants.validPath(path)
  if type(path) ~= "string" or #path > 48 then return false end
  local folder, file = path:match("^([^/]+)/([^/]+)$")
  if not folder then file = path end
  if folder and not folder:match("^[a-z0-9][a-z0-9_%-]*$") then return false end
  local base, extension = file:match("^([a-z0-9][a-z0-9_%-]*)%.(%a+)$")
  return base ~= nil and tenants.TYPES[extension] ~= nil
end

--- A customer's own domain in the form it is kept in, or nil.
function tenants.domainName(domain)
  if type(domain) ~= "string" then return nil end
  domain = domain:lower():gsub("%.$", "")
  if #domain > 100 or domain:find("..", 1, true) or domain:sub(1, 1) == "." or domain:match("^[%d%.]+$")
      or not domain:match("^[a-z0-9%-%.]+%.[a-z0-9%-]+$") then return nil end
  return domain
end

local Host = {}
Host.__index = Host
tenants.Host = Host

--- config: domain, quota, maxCustomers, price, days, open, members, signInWith (/etc/hostd.cfg).
function tenants.open(config, dir)
  dir = dir or "/srv/hostd"
  fs.makeDir(fs.combine(dir, "sites"))
  return setmetatable({
    config = config, dir = dir, users = web.users(fs.combine(dir, "users"), { attempts = 20 }),
    -- Members of the domain (after 'hostd members join') and, with signInWith, another domain's.
    accounts = portal().accounts(config, "www." .. tostring(config.domain)),
    signups = limit.new(3, 3600), posts = limit.new(3, 60),
    counts = {}, -- visits not yet written, by customer
  }, Host)
end

function Host:folder(name) return fs.combine(self.dir, "sites/" .. name) end

function Host:info(name)
  if not tenants.validName(name) then return nil end
  local info = store.readTable(fs.combine(self:folder(name), "info"), {})
  if info and info.created then return info end
end

function Host:saveInfo(name, info)
  info.v = 1
  return store.writeTable(fs.combine(self:folder(name), "info"), info)
end

function Host:customers()
  local out = {}
  for _, name in ipairs(fs.list(fs.combine(self.dir, "sites"))) do
    if self:info(name) then out[#out + 1] = name end
  end
  table.sort(out)
  return out
end

--- Every file of a customer: {path, size}, and what they cost against the quota.
function Host:files(name)
  local out, used = {}, 0
  local root = fs.combine(self:folder(name), "files")
  local function scan(dir, prefix)
    if not fs.isDir(dir) then return end
    for _, each in ipairs(fs.list(dir)) do
      local path = fs.combine(dir, each)
      if fs.isDir(path) then
        if prefix == "" then scan(path, each .. "/") end
      elseif tenants.validPath(prefix .. each) then
        local size = fs.getSize(path)
        out[#out + 1] = { path = prefix .. each, size = size }
        used = used + size + tenants.FILE_COST
      end
    end
  end
  scan(root, "")
  table.sort(out, function(a, b) return a.path < b.path end)
  return out, used
end

function Host:read(name, path)
  if not self:info(name) or not tenants.validPath(path) then return nil, "not_found", "no such file" end
  return store.read(fs.combine(self:folder(name), "files/" .. path))
end

function Host:put(name, path, content)
  local info = self:info(name)
  if not info then return nil, "not_found", "no such customer" end
  if info.suspended then return nil, "denied", "This account is suspended." end
  if not tenants.validPath(path) then
    return nil, "invalid", "File names: small letters, digits, - and _, ending .html .txt .nfp or .bimg"
  end
  if type(content) ~= "string" or #content > tenants.MAX_FILE then
    return nil, "limit", "A file holds at most " .. tenants.MAX_FILE .. " bytes."
  end
  local files, used = self:files(name)
  local previous
  for _, file in ipairs(files) do
    if file.path == path then previous = file end
  end
  if not previous and #files >= tenants.MAX_FILES then
    return nil, "limit", "At most " .. tenants.MAX_FILES .. " files."
  end
  local after = used - (previous and previous.size + tenants.FILE_COST or 0) + #content + tenants.FILE_COST
  if after > (info.quota or self.config.quota) then return nil, "limit", "Your space is full." end
  local free = fs.getFreeSpace(self.dir)
  if type(free) == "number" and free - #content < tenants.RESERVE then
    return nil, "limit", "The host's disk is full."
  end
  return store.writeAtomic(fs.combine(self:folder(name), "files/" .. path), content)
end

function Host:delete(name, path)
  if not self:info(name) or not tenants.validPath(path) then return nil, "not_found", "no such file" end
  local file = fs.combine(self:folder(name), "files/" .. path)
  if not fs.exists(file) or fs.isDir(file) then return nil, "not_found", "no such file" end
  fs.delete(file)
  return true
end

function Host:remove(name)
  if not tenants.validName(name) then return nil, "invalid", "bad name" end
  for _, each in ipairs(self:domains(name)) do self:domainRemove(name, each.domain) end
  self.counts[name] = nil
  fs.delete(self:folder(name))
  self.users:remove(name)
  return true
end

-- Room for one more: accounts which never paid and hold nothing go after a day.
function Host:_room()
  local names = self:customers()
  if #names < self.config.maxCustomers then return true end
  if self.config.price > 0 then
    for _, name in ipairs(names) do
      local info = self:info(name)
      if (info.paidUntil or 0) == 0 and now() - info.created > 86400000 and #self:files(name) == 0 then
        self:remove(name)
        return true
      end
    end
  end
  return false
end

local function mayName(self, name)
  if not tenants.validName(name) then
    return nil, "invalid", "Names are 2-20 small letters, digits or -, and some are kept back."
  end
  if not self.config.open then return nil, "denied", "Sign-up is closed. Ask the owner." end
  if self:info(name) or self.users:exists(name) then return nil, "exists", "That name is taken." end
  if not self:_room() then return nil, "limit", "This host is full." end
  return true
end

-- The account id of a name of this host's own, where accounts have one.
function Host:uid(name)
  return self.users.uid and self.users:uid(name) or nil
end

-- Theirs, and not the site of an earlier member who had this name. since: when they were added (seconds);
-- uid: their account id, where accounts have one.
local function theirs(info, identity, since, uid)
  if info.owner ~= identity or portal().newer(since, info.created) then return false end
  -- Without a member behind the visit (a password sign-in) a site with an id wants that very id.
  return info.uid == nil or info.uid == uid or uid == nil and identity ~= nil
end
tenants.theirs = theirs

--- The site which belongs to a member ("ada") or a visitor of another domain ("ada@their.craft").
function Host:owned(identity, since, uid)
  for _, name in ipairs(self:customers()) do
    local info = self:info(name)
    if theirs(info, identity, since, uid) then
      -- A site from before accounts had ids belongs to who holds the name now.
      if uid and not info.uid then
        info.uid = uid
        self:saveInfo(name, info)
      end
      return name
    end
  end
end

local function welcome(self, name)
  self:put(name, "index.html", "<title>" .. name .. "</title><h1>" .. name .. "</h1>\n<p>New here.</p>\n")
end

--- A site for someone signed in with their domain's account. It has no password of its own.
function Host:claimName(name, identity, uid)
  local ok, code, message = mayName(self, name)
  if not ok then return nil, code, message end
  if name ~= identity and self.accounts:taken(name) then return nil, "exists", "That name is taken." end
  ok, code, message = self:saveInfo(name, { created = now(), paidUntil = 0, owner = identity, uid = uid })
  if not ok then return nil, code, message end
  welcome(self, name)
  return true
end

function Host:signup(name, password)
  local ok, code, message = mayName(self, name)
  if not ok then return nil, code, message end
  -- A member's name is not for someone else to open with a password of their own.
  if self.accounts:taken(name) then return nil, "exists", "That name is taken." end
  ok, code, message = self.users:register(name, password)
  if not ok then return nil, code, message end
  ok, code, message = self:saveInfo(name, { created = now(), paidUntil = 0, uid = self:uid(name) })
  if not ok then
    self.users:remove(name)
    return nil, code, message
  end
  welcome(self, name)
  return true
end

function Host:live(info)
  if info.suspended then return false end
  return self.config.price <= 0 or (info.paidUntil or 0) > now()
end

function Host:extend(name, days)
  local info = self:info(name)
  if not info then return nil, "not_found", "no such customer" end
  info.paidUntil = math.max(now(), info.paidUntil or 0) + days * 86400000
  return self:saveInfo(name, info)
end

---------------------------------------------------------------------------- visit counters
-- Counted in memory, written at most once a minute for each customer: a crash may lose that minute.
function Host:_count(name, info)
  local counter = self.counts[name]
  if not counter then
    counter = { add = 0, at = 0 }
    self.counts[name] = counter
  end
  counter.add = counter.add + 1
  local total = (info.count or 0) + counter.add
  if now() - counter.at >= tenants.COUNTER_SECONDS * 1000 then
    info.count = total
    if self:saveInfo(name, info) then counter.add, counter.at = 0, now() end
  end
  return total
end

--- Write the visits counted but not yet saved. force: all of them, such as when the program stops.
function Host:flush(force)
  for name, counter in pairs(self.counts) do
    if counter.add > 0 and (force or now() - counter.at >= tenants.COUNTER_SECONDS * 1000) then
      local info = self:info(name)
      if info then
        info.count = (info.count or 0) + counter.add
        if self:saveInfo(name, info) then counter.add, counter.at = 0, now() end
      end
    end
  end
end

---------------------------------------------------------------------------- customers' pages
local e = http.escapeHtml

local function clean(text, max)
  return (tostring(text or ""):gsub("[%z\1-\31\127]", " "):match("^%s*(.-)%s*$"):sub(1, max))
end

function Host:_parts(name, info, page, path)
  local back = '<input type="hidden" name="back" value="' .. e(path) .. '">'
  local parts = {
    counter = function()
      return "<span>Visits: " .. self:_count(name, info) .. "</span>"
    end,
    guestbook = function()
      local out = { "<h3>Guestbook</h3>" }
      local book = info.guestbook or {}
      for i = #book, math.max(1, #book - 9), -1 do
        out[#out + 1] = "<p><b>" .. e(book[i].who) .. "</b>: " .. e(book[i].text) .. "</p>"
      end
      out[#out + 1] = '<form method="post" action="/_guestbook">' .. back
        .. '<p>Name <input name="who"></p><p>Message <input name="text"></p><input type="submit" value="Sign"></form>'
      return table.concat(out)
    end,
    contact = function()
      return '<h3>Contact</h3><form method="post" action="/_contact">' .. back
        .. '<p>From <input name="who"></p><p>Message <input name="text"></p><input type="submit" value="Send"></form>'
    end,
  }
  local used = {}
  return (page:gsub("{{(%a+)}}", function(part)
    if not parts[part] or used[part] then return nil end
    used[part] = true
    return parts[part]()
  end))
end

local function say(response, status, title, text)
  response.status = status
  response:write("<title>", e(title), "</title><h2>", e(title), "</h2><p>", e(text), "</p>")
end
tenants.say = say

--- Serve a customer's site: files, ready parts and their forms.
function Host:site(name, request, response)
  local info = self:info(name)
  if not info then return say(response, 404, "No site here", "Nobody has this name yet.") end
  if not self:live(info) then return say(response, 503, "Paused", "This site is not open right now.") end
  local part = request.path == "/_guestbook" and "guestbook" or request.path == "/_contact" and "messages"
  if part then
    if request.method ~= "POST" then return say(response, 405, "Not here", "Use the form.") end
    if not self.posts:take(tostring(request.remoteAddress)) then
      return say(response, 429, "Slow down", "Wait a minute, then try again.")
    end
    local who, text = clean(request.form.who, 24), clean(request.form.text, tenants.MAX_TEXT)
    local back = tenants.validPath(request.form.back) and request.form.back or ""
    if text == "" then return say(response, 400, "Empty", "Enter a message first.") end
    info[part] = info[part] or {}
    table.insert(info[part], { who = who ~= "" and who or "someone", text = text, at = now() })
    while #info[part] > tenants.MAX_ENTRIES do table.remove(info[part], 1) end
    self:saveInfo(name, info)
    if part == "messages" then return say(response, 200, "Sent", "The owner of this site will see it.") end
    return response:redirect("/" .. back)
  end
  local path = request.path:sub(2)
  if path == "" or path:sub(-1) == "/" then path = path .. "index.html" end
  local content = tenants.validPath(path) and self:read(name, path)
  if not content then return say(response, 404, "Not found", "There is no page at " .. request.path) end
  local kind = path:match("%.(%a+)$")
  response:setHeader("Content-Type", tenants.TYPES[kind])
  if kind == "html" then content = self:_parts(name, info, content, path) end
  response:write(content)
end

---------------------------------------------------------------------------- customers' own domains
-- {pending = {["<customer> <domain>"] = {tenant, domain, at}}, on = {[domain] = {tenant, expires, warned}}}
function Host:_domains()
  local value = store.readTable(fs.combine(self.dir, "domains"), {})
  if not value then return nil, "invalid", "the list of domains is damaged" end
  value.pending, value.on = value.pending or {}, value.on or {}
  return value
end

function Host:_saveDomains(value)
  return store.writeTable(fs.combine(self.dir, "domains"), value)
end

local function lapse(list)
  for key, request in pairs(list.pending) do
    if now() - request.at >= tenants.PENDING_HOURS * 3600000 then
      list.pending[key] = nil
      -- A served domain keeps its key: it is renewed with it.
      if not (list.on[request.domain] and list.on[request.domain].tenant == request.tenant) then
        fs.delete(secure.CERT_DIR .. "/" .. request.domain .. "@" .. request.tenant .. ".req")
      end
    end
  end
end

--- A customer's domains: {domain, state = "on"|"waiting", expires, pub}.
function Host:domains(name)
  local list = self:_domains()
  if not list then return {} end
  lapse(list)
  local out = {}
  for domain, entry in pairs(list.on) do
    if entry.tenant == name then
      out[#out + 1] = { domain = domain, state = "on", expires = entry.expires, pub = secure.request(domain, name) }
    end
  end
  for _, request in pairs(list.pending) do
    if request.tenant == name and not (list.on[request.domain] and list.on[request.domain].tenant == name) then
      out[#out + 1] = { domain = request.domain, state = "waiting", pub = secure.request(request.domain, name) }
    end
  end
  table.sort(out, function(a, b) return a.domain < b.domain end)
  return out
end

--- The customers waiting for a domain to be signed, and those using it: {tenant, pub}.
function Host:domainRequests(domain)
  domain = tenants.domainName(domain)
  local list = domain and self:_domains()
  if not list then return {} end
  lapse(list)
  local wanted, out = {}, {}
  if list.on[domain] then wanted[list.on[domain].tenant] = true end
  for _, request in pairs(list.pending) do
    if request.domain == domain then wanted[request.tenant] = true end
  end
  for tenant in pairs(wanted) do out[#out + 1] = { tenant = tenant, pub = secure.request(domain, tenant) } end
  table.sort(out, function(a, b) return a.tenant < b.tenant end)
  return out
end

local function count(map, test)
  local n = 0
  for key, value in pairs(map) do
    if not test or test(key, value) then n = n + 1 end
  end
  return n
end

--- A customer asks to use a domain of their own. Makes a key for them and returns its public half, which the
-- owner of the domain signs ('cert sign <domain> <host>'). Nothing is served until that certificate arrives.
function Host:domainRequest(name, domain)
  local info = self:info(name)
  if not info then return nil, "not_found", "no such customer" end
  if info.suspended then return nil, "denied", "This account is suspended." end
  domain = tenants.domainName(domain)
  local own = self.config.domain
  if not domain or own and (domain == own or domain:sub(-#own - 1) == "." .. own) then
    return nil, "invalid", "Give a domain of your own, such as ada.craft."
  end
  local list, code, message = self:_domains()
  if not list then return nil, code, message end
  lapse(list)
  local key = name .. " " .. domain
  local served = list.on[domain] and list.on[domain].tenant == name
  -- A certificate for a name whose key is here too is this computer's own site.
  local stored = secure.loadCert(domain)
  if not list.on[domain] and stored and stored.host == domain
      and require("trunkline.registry").loadKey(secure.domainOf(domain)) then
    return nil, "exists", "This computer already serves that name."
  end
  if not served and not list.pending[key] then
    local mine = count(list.on, function(_, entry) return entry.tenant == name end)
      + count(list.pending, function(_, request) return request.tenant == name
        and not (list.on[request.domain] and list.on[request.domain].tenant == name) end)
    if mine >= tenants.MAX_DOMAINS then return nil, "limit", "At most " .. tenants.MAX_DOMAINS .. " domains." end
    if count(list.pending) >= tenants.MAX_PENDING then
      return nil, "busy", "Too many domains are waiting to be signed. Try later."
    end
  end
  local pub
  pub, code, message = secure.request(domain, name)
  if not pub then return nil, code, message end
  if not served then
    list.pending[key] = { tenant = name, domain = domain, at = now() }
    local ok
    ok, code, message = self:_saveDomains(list)
    if not ok then return nil, code, message end
  end
  return pub
end

--- Take a certificate the owner of the domain signed for this customer's key, and serve the domain for them.
function Host:domainInstall(name, domain, certHex)
  domain = tenants.domainName(domain)
  if not domain or not tenants.validName(name) or not self:info(name) then
    return nil, "not_found", "no such request"
  end
  local list, code, message = self:_domains()
  if not list then return nil, code, message end
  lapse(list)
  local entry = list.on[domain]
  if not (entry and entry.tenant == name) and not list.pending[name .. " " .. domain] then
    return nil, "not_found", "no such request"
  end
  if not entry and count(list.on) >= tenants.MAX_SERVED then
    return nil, "full", "This host serves as many domains as it can."
  end
  local cert
  cert, code, message = secure.installCert(domain, certHex, name)
  if not cert then return nil, code, message end
  -- The owner signed for this customer: whoever had the domain before no longer does.
  if entry and entry.tenant ~= name then
    fs.delete(secure.CERT_DIR .. "/" .. domain .. "@" .. entry.tenant .. ".req")
  end
  for key, request in pairs(list.pending) do
    if request.domain == domain then
      list.pending[key] = nil
      if request.tenant ~= name then fs.delete(secure.CERT_DIR .. "/" .. domain .. "@" .. request.tenant .. ".req") end
    end
  end
  list.on[domain] = { tenant = name, expires = cert.expires }
  local ok
  ok, code, message = self:_saveDomains(list)
  if not ok then return nil, code, message end
  return true
end

--- Stop serving a domain for a customer, and forget its key.
function Host:domainRemove(name, domain)
  domain = tenants.domainName(domain)
  local list, code, message = self:_domains()
  if not list then return nil, code, message end
  local served = domain and list.on[domain] and list.on[domain].tenant == name
  if not domain or not served and not list.pending[tostring(name) .. " " .. domain] then
    return nil, "not_found", "no such domain"
  end
  list.pending[name .. " " .. domain] = nil
  if served then list.on[domain] = nil end
  local ok
  ok, code, message = self:_saveDomains(list)
  if not ok then return nil, code, message end
  -- The list first: a crash leaves an unused certificate, never a served domain without one.
  if served then fs.delete(secure.certPath(domain)) end
  fs.delete(secure.CERT_DIR .. "/" .. domain .. "@" .. name .. ".req")
  return true
end

--- The customer whose domain this is, or nil.
function Host:tenantFor(domain)
  local list = self:_domains()
  local entry = list and list.on[domain]
  return entry and entry.tenant or nil
end

--- What is served under customers' domains: {host, tenant, expires, certificate, key}.
function Host:certificates()
  local list, code, message = self:_domains()
  if not list then return nil, code, message end
  local out = {}
  for domain, entry in pairs(list.on) do
    local cert = secure.loadCert(domain)
    if cert and cert.host == domain then
      out[#out + 1] = { host = domain, tenant = entry.tenant, expires = cert.expires, certificate = cert.cert,
        key = cert.key }
    end
  end
  table.sort(out, function(a, b) return a.host < b.host end)
  return out
end

-- Whether a served domain may stay: false once its owner key no longer vouches, or long after it ran out.
local function stillVouched(domain)
  local cert = secure.loadCert(domain)
  if not cert or cert.host ~= domain then return false end
  local key, cached = secure.ownerKey(domain, { fresh = true })
  -- Without an answer from the registry nothing is decided; a name which is gone is.
  if not key then return cached ~= "not_found" end
  local public, code = require("trunkline.net").raw().secure.verify(cert.cert, key, domain)
  if public or code ~= "untrusted" and code ~= "expired" then return true end
  return code == "expired" and now() - cert.expires < 30 * 86400000
end

--- Drop lapsed requests and domains which changed hands or ran out; write counters. Call now and then: the
-- registry is asked at most once an hour.
function Host:maintain()
  self:flush()
  if self.checked and now() - self.checked < tenants.CHECK_SECONDS * 1000 then return end
  self.checked = now()
  local list = self:_domains()
  if not list then return end
  local before = count(list.pending)
  lapse(list)
  if count(list.pending) ~= before then self:_saveDomains(list) end
  local domains = {}
  for domain in pairs(list.on) do domains[#domains + 1] = domain end
  for _, domain in ipairs(domains) do
    if not stillVouched(domain) then
      -- Asking took a while: act on the list as it is now.
      local current = self:_domains()
      if current and current.on[domain] then self:domainRemove(current.on[domain].tenant, domain) end
    end
  end
end

return tenants
