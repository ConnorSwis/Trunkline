-- Trunkline: HTTP and HTTPS subset client and server (docs/protocols/basics.md, secure.md 2). The CC
-- `http` global is not touched; require "trunkline.http".
local net = require("trunkline.net")
local limit = require("trunkline.limit")

local http = {}

http.MAX_HEADER = 16384
http.MAX_BODY = 262144
http.SECURE_PORT = 443
local defaultPorts = { http = 80, https = 443 }

local reasons = {
  [200] = "OK", [201] = "Created", [204] = "No Content", [301] = "Moved Permanently", [302] = "Found",
  [303] = "See Other", [304] = "Not Modified", [307] = "Temporary Redirect", [308] = "Permanent Redirect",
  [400] = "Bad Request", [401] = "Unauthorized", [403] = "Forbidden", [404] = "Not Found",
  [405] = "Method Not Allowed", [408] = "Request Timeout", [413] = "Content Too Large",
  [414] = "URI Too Long", [421] = "Misdirected Request", [429] = "Too Many Requests",
  [431] = "Request Header Fields Too Large", [500] = "Internal Server Error",
  [501] = "Not Implemented", [503] = "Service Unavailable",
}
http.reasons = reasons

---------------------------------------------------------------------------- URLs and forms
function http.urlencode(text)
  return (tostring(text):gsub("[^%w%-%._~]", function(c) return ("%%%02X"):format(c:byte()) end))
end

--- Percent-decode; plus also turns "+" into a space (forms and query strings).
function http.urldecode(text, plus)
  if plus then text = text:gsub("%+", " ") end
  return (text:gsub("%%(%x%x)", function(h) return string.char(tonumber(h, 16)) end))
end

--- name -> value table (last wins), plus the ordered list of {name, value}.
function http.parseQuery(text)
  local map, list = {}, {}
  for pair in tostring(text or ""):gmatch("[^&]+") do
    local name, value = pair:match("^([^=]*)=(.*)$")
    if not name then name, value = pair, "" end
    name, value = http.urldecode(name, true), http.urldecode(value, true)
    map[name] = value
    list[#list + 1] = { name, value }
    if #list >= 256 then break end
  end
  return map, list
end

local function formEncode(text)
  return (http.urlencode(text):gsub("%%20", "+"))
end

--- Accepts a name -> value table or an ordered list of {name, value}.
function http.buildQuery(values)
  local pairsList = {}
  if values[1] then
    pairsList = values
  else
    local names = {}
    for name in pairs(values) do names[#names + 1] = name end
    table.sort(names)
    for _, name in ipairs(names) do pairsList[#pairsList + 1] = { name, values[name] } end
  end
  local out = {}
  for _, pair in ipairs(pairsList) do out[#out + 1] = formEncode(pair[1]) .. "=" .. formEncode(pair[2]) end
  return table.concat(out, "&")
end

local function escapeUrlPart(text)
  return (text:gsub('[^%w%-%._~!%$&\'%(%)%*%+,;=:@/%?%%]', function(c) return ("%%%02X"):format(c:byte()) end))
end

--- {scheme, host, port, path, query?, fragment?}. Bare domains are accepted.
function http.parseUrl(url)
  if type(url) ~= "string" then return nil, "invalid", "URL must be a string" end
  url = url:match("^%s*(.-)%s*$")
  if url == "" or #url > 2048 or url:find("[%z\1-\31\127]") then return nil, "invalid", "bad URL" end
  local scheme, rest = url:match("^([%a][%w+.%-]*)://(.*)$")
  if scheme then
    scheme = scheme:lower()
    if not defaultPorts[scheme] then return nil, "invalid", "only http:// and https:// are supported" end
  else
    scheme, rest = "http", url
  end
  local authority, tail = rest:match("^([^/?#]*)(.*)$")
  local host, port = authority:match("^([^:]*):(%d+)$")
  if not host then host = authority end
  host = host:lower()
  if host:sub(-1) == "." then host = host:sub(1, -2) end
  if host == "" or not host:match("^[a-z0-9_%-%.]+$") then return nil, "invalid", "bad host in URL" end
  port = port and tonumber(port) or defaultPorts[scheme]
  if port < 1 or port > 65535 then return nil, "invalid", "bad port in URL" end
  local before, fragment = tail:match("^([^#]*)#(.*)$")
  if before then tail = before end
  local path, query = tail:match("^([^?]*)%?(.*)$")
  if not path then path = tail end
  if path == "" then path = "/" end
  return {
    scheme = scheme, host = host, port = port, path = escapeUrlPart(path),
    query = query and escapeUrlPart(query), fragment = fragment,
  }
end

function http.formatUrl(parts)
  local scheme = parts.scheme or "http"
  local out = scheme .. "://" .. parts.host
  if parts.port ~= defaultPorts[scheme] then out = out .. ":" .. parts.port end
  out = out .. parts.path
  if parts.query then out = out .. "?" .. parts.query end
  if parts.fragment then out = out .. "#" .. parts.fragment end
  return out
end

local function removeDots(path)
  local out = {}
  local trailing = false
  for segment in (path .. "/"):gmatch("([^/]*)/") do out[#out + 1] = segment end
  local kept = {}
  for i = 2, #out do
    local segment = out[i]
    if segment == "." then
      trailing = i == #out
    elseif segment == ".." then
      table.remove(kept)
      trailing = i == #out
    else
      kept[#kept + 1] = segment
      trailing = false
    end
  end
  local result = "/" .. table.concat(kept, "/")
  if trailing and result:sub(-1) ~= "/" then result = result .. "/" end
  return result
end

--- Resolve a link against the URL of the page it appears on.
function http.resolveUrl(base, reference)
  local parts, code, message = http.parseUrl(base)
  if not parts then return nil, code, message end
  reference = tostring(reference):match("^%s*(.-)%s*$")
  if reference:match("^[%a][%w+.%-]*:") then
    local absolute
    absolute, code, message = http.parseUrl(reference)
    if not absolute then return nil, code, message end
    return http.formatUrl(absolute)
  end
  if reference:sub(1, 2) == "//" then return http.resolveUrl(base, parts.scheme .. ":" .. reference) end
  local before, fragment = reference:match("^([^#]*)#(.*)$")
  if before then reference = before end
  if reference ~= "" then
    local path, query = reference:match("^([^?]*)%?(.*)$")
    if not path then path = reference end
    if path ~= "" then
      if path:sub(1, 1) ~= "/" then path = parts.path:match("^(.*/)") .. path end
      parts.path = escapeUrlPart(removeDots(path))
    end
    parts.query = query and escapeUrlPart(query)
    parts.fragment = fragment
  else
    parts.fragment = fragment
  end
  return http.formatUrl(parts)
end

---------------------------------------------------------------------------- cookies
local Jar = {}
Jar.__index = Jar

-- Limits for the whole jar, so that no set of sites can fill the computer's disk.
http.MAX_COOKIE_BYTES = 32 * 1024
http.MAX_COOKIE_HOSTS = 64
local COOKIE_OVERHEAD = 80 -- what one saved entry costs besides its strings

--- Cookies scoped to the exact host, with Path and Max-Age. The oldest go when the jar is full.
function http.cookieJar()
  return setmetatable({ hosts = {}, sequence = 0 }, Jar)
end

-- Every cookie, oldest first.
function Jar:_all()
  local all = {}
  for host, jar in pairs(self.hosts) do
    for _, cookie in ipairs(jar) do all[#all + 1] = { host = host, cookie = cookie } end
  end
  table.sort(all, function(a, b) return a.cookie.at < b.cookie.at end)
  return all
end

function Jar:_add(host, cookie)
  self.sequence = self.sequence + 1
  cookie.at = self.sequence
  local jar = self.hosts[host] or {}
  self.hosts[host] = jar
  jar[#jar + 1] = cookie
  if #jar > 32 then table.remove(jar, 1) end
end

local function cost(host, cookie)
  return #host + #cookie.name + #cookie.value + #cookie.path + COOKIE_OVERHEAD
end

function Jar:_trim()
  local all = self:_all()
  local bytes, hosts, newest = 0, 0, {}
  for _, each in ipairs(all) do
    bytes = bytes + cost(each.host, each.cookie)
    if not newest[each.host] then hosts = hosts + 1 end
    newest[each.host] = each.cookie.at
  end
  local function remove(host, cookie)
    local jar = self.hosts[host]
    for i = #jar, 1, -1 do
      if jar[i] == cookie then
        table.remove(jar, i)
        bytes = bytes - cost(host, cookie)
      end
    end
    if #jar == 0 then
      self.hosts[host] = nil
      hosts = hosts - 1
    end
  end
  -- Whole hosts first, the one unused for longest before the others.
  while hosts > http.MAX_COOKIE_HOSTS do
    local oldest
    for host in pairs(self.hosts) do
      if not oldest or newest[host] < newest[oldest] then oldest = host end
    end
    while self.hosts[oldest] do remove(oldest, self.hosts[oldest][1]) end
  end
  for _, each in ipairs(all) do
    if bytes <= http.MAX_COOKIE_BYTES then break end
    if self.hosts[each.host] then remove(each.host, each.cookie) end
  end
end

--- secure: the lines arrived over https. Only those may set a Secure cookie, or replace one.
function Jar:store(host, lines, secure)
  for _, line in ipairs(lines or {}) do
    local name, value, attributes = line:match("^%s*([^=;%s]+)%s*=%s*([^;]*)(.*)$")
    if name and #line <= 4096 then
      local path = attributes:match(";%s*[Pp]ath%s*=%s*([^;]*)") or "/"
      local age = tonumber(attributes:match(";%s*[Mm]ax%-[Aa]ge%s*=%s*(%-?%d+)"))
      local only = (attributes:lower() .. ";"):find(";%s*secure%s*;") ~= nil
      local jar = self.hosts[host] or {}
      local refused = only and not secure
      for _, old in ipairs(jar) do
        refused = refused or (not secure and old.secure and old.name == name) == true
      end
      if not refused then
        for i = #jar, 1, -1 do
          if jar[i].name == name and jar[i].path == path then table.remove(jar, i) end
        end
        if #jar == 0 then self.hosts[host] = nil end
        if not age or age > 0 then
          self:_add(host, { name = name, value = value, path = path, secure = only or nil,
            expires = age and (os.epoch("utc") + age * 1000) })
        end
      end
    end
  end
  self:_trim()
end

--- The Cookie header for a request. Secure cookies are only given when the request is https.
function Jar:header(host, path, secure)
  local out = {}
  local now = os.epoch("utc")
  for _, cookie in ipairs(self.hosts[host] or {}) do
    local prefix = cookie.path
    local matches = path == prefix or (path:sub(1, #prefix) == prefix
      and (prefix:sub(-1) == "/" or path:sub(#prefix + 1, #prefix + 1) == "/"))
    if matches and (secure or not cookie.secure) and (not cookie.expires or cookie.expires > now) then
      out[#out + 1] = cookie.name .. "=" .. cookie.value
    end
  end
  if #out > 0 then return table.concat(out, "; ") end
end

--- The cookies which outlive the session, for saving.
function Jar:export()
  local out, now = {}, os.epoch("utc")
  for _, each in ipairs(self:_all()) do
    local cookie = each.cookie
    if cookie.expires and cookie.expires > now then
      out[#out + 1] = { host = each.host, name = cookie.name, value = cookie.value, path = cookie.path,
        expires = cookie.expires, secure = cookie.secure }
    end
  end
  return out
end

function Jar:import(list)
  local now = os.epoch("utc")
  -- The list is oldest first; the limits keep the newest.
  list = type(list) == "table" and list or {}
  for i = math.max(1, #list - 511), #list do
    local cookie = list[i]
    if type(cookie) == "table" and type(cookie.host) == "string" and type(cookie.name) == "string"
        and type(cookie.value) == "string" and type(cookie.path) == "string"
        and type(cookie.expires) == "number" and cookie.expires > now then
      self:_add(cookie.host, { name = cookie.name, value = cookie.value, path = cookie.path,
        expires = cookie.expires, secure = cookie.secure == true or nil })
    end
  end
  self:_trim()
end

function Jar:clear()
  self.hosts = {}
end

---------------------------------------------------------------------------- shared parsing
-- Header lines up to the blank line. Returns headers (lower-case names) and every Set-Cookie value.
local function readHeaders(conn, deadline)
  local headers, cookies, total, count = {}, {}, 0, 0
  while true do
    local line, code, message = conn:readLine(math.max(0.05, deadline - os.clock()), http.MAX_HEADER)
    if not line then return nil, code, message end
    if line == "" then return headers, cookies end
    total = total + #line + 2
    count = count + 1
    if total > http.MAX_HEADER or count > 100 then return nil, "too_large", "header block too large" end
    local name, value = line:match("^([%w!#%$%%&'%*%+%-%.%^_`|~]+):[ \t]*(.-)[ \t]*$")
    if not name then return nil, "invalid", "malformed header" end
    name = name:lower()
    if name == "set-cookie" then cookies[#cookies + 1] = value end
    if headers[name] then
      if name == "content-length" and headers[name] ~= value then
        return nil, "invalid", "conflicting Content-Length"
      end
      if name ~= "content-length" then headers[name] = headers[name] .. ", " .. value end
    else
      headers[name] = value
    end
  end
end

---------------------------------------------------------------------------- client
local function validHeader(name, value)
  return type(name) == "string" and name:match("^[%w%-_]+$") ~= nil and not tostring(value):find("[%z\r\n]")
end

local function exchange(parts, method, headers, body, deadline, maxBytes, progress)
  local function remaining() return math.max(0.05, deadline - os.clock()) end
  local conn, code, message
  if progress then
    progress("name")
    net.resolve(parts.host, { timeout = remaining() })
    progress("connection")
  end
  if parts.scheme == "https" then
    -- No other way in: a site which cannot prove its name is not talked to.
    conn, code, message = require("trunkline.secure").connect(parts.host, parts.port, remaining())
  else
    conn, code, message = net.connect(parts.host, parts.port, remaining())
  end
  if not conn then return nil, code, message end
  if progress then progress("answer") end

  local target = parts.path .. (parts.query and ("?" .. parts.query) or "")
  local lines = {
    method .. " " .. target .. " HTTP/1.1",
    "Host: " .. parts.host .. (parts.port ~= defaultPorts[parts.scheme] and (":" .. parts.port) or ""),
    "Connection: close",
  }
  for name, value in pairs(headers) do
    local lower = tostring(name):lower()
    if not validHeader(name, value) then
      conn:close()
      return nil, "invalid", "bad header " .. tostring(name)
    end
    if lower ~= "host" and lower ~= "content-length" and lower ~= "connection" then
      lines[#lines + 1] = name .. ": " .. value
    end
  end
  if body or method == "POST" then lines[#lines + 1] = "Content-Length: " .. #(body or "") end
  local sent, sendCode, sendMessage = conn:send(table.concat(lines, "\r\n") .. "\r\n\r\n" .. (body or ""), remaining())

  local function fail(c, m)
    conn:close()
    -- A server may answer and hang up before reading a large request: report that first.
    if not sent then return nil, sendCode, sendMessage end
    return nil, c, m
  end

  local line
  line, code, message = conn:readLine(remaining(), 8192)
  if not line then return fail(code, message) end
  local status, reason = line:match("^HTTP/1%.%d (%d%d%d) ?(.*)$")
  if not status then return fail("invalid", "not an HTTP response") end
  status = tonumber(status)
  local received, cookies = readHeaders(conn, deadline)
  if not received then return fail(cookies, "bad response headers") end

  local data = ""
  if method ~= "HEAD" and status ~= 204 and status ~= 304 then
    if received["transfer-encoding"] then return fail("invalid", "chunked responses are not supported") end
    local length = received["content-length"]
    if length then
      if not length:match("^%d+$") then return fail("invalid", "bad Content-Length") end
      length = tonumber(length)
      if length > maxBytes then return fail("too_large", "response of " .. length .. " bytes is too large") end
      data, code, message = conn:readExactly(length, remaining())
      if not data then return fail(code, message) end
    else
      local chunks, size = {}, 0
      while true do
        local chunk, c, m = conn:receive(8192, remaining())
        if not chunk then
          if c == "closed" then break end
          return fail(c, m)
        end
        size = size + #chunk
        if size > maxBytes then return fail("too_large", "response is too large") end
        chunks[#chunks + 1] = chunk
      end
      data = table.concat(chunks)
    end
  end
  conn:close()
  return { status = status, reason = reason, headers = received, body = data, cookies = cookies }
end

--- request{url, method, headers, body, timeout, maxBytes, redirects, jar}. An https URL is only answered by a
-- server which proves it owns the name, and is never redirected to http ("insecure").
-- @return {status, reason, headers, body, url, method, cookies, secure}, or nil, code, message
function http.request(options)
  if type(options) ~= "table" then error("expected a table", 2) end
  local method = (options.method or "GET"):upper()
  if method ~= "GET" and method ~= "HEAD" and method ~= "POST" then
    return nil, "invalid", "unsupported method " .. method
  end
  local url, body = options.url, options.body
  local redirects = options.redirects or 5
  local deadline = os.clock() + (options.timeout or 15)
  while true do
    local parts, code, message = http.parseUrl(url)
    if not parts then return nil, code, message end
    local headers = {}
    for name, value in pairs(options.headers or {}) do headers[name] = value end
    local secure = parts.scheme == "https"
    if options.jar then headers["Cookie"] = options.jar:header(parts.host, parts.path, secure) or headers["Cookie"] end
    local response
    response, code, message = exchange(parts, method, headers, body, deadline, options.maxBytes or http.MAX_BODY,
      options.progress)
    if not response then return nil, code, message end
    if options.jar then options.jar:store(parts.host, response.cookies, secure) end
    response.secure = secure
    -- After a redirect this is the method which fetched the page, so that a reload does not post again.
    response.url, response.method = http.formatUrl(parts), method
    local status, location = response.status, response.headers["location"]
    if (status == 301 or status == 302 or status == 303 or status == 307 or status == 308)
        and location and redirects > 0 then
      redirects = redirects - 1
      url, code, message = http.resolveUrl(response.url, location)
      if not url then return nil, code, message end
      if secure and url:sub(1, 6) ~= "https:" then
        return nil, "insecure", "the secure page tried to send you to an unprotected one"
      end
      if status ~= 307 and status ~= 308 and method ~= "HEAD" then method, body = "GET", nil end
    elseif location and redirects == 0 and options.redirects ~= 0 and status >= 300 and status < 400 then
      return nil, "limit", "too many redirects"
    else
      return response
    end
  end
end

function http.get(url, headers)
  return http.request({ url = url, headers = headers })
end

function http.post(url, body, headers)
  local all = { ["Content-Type"] = "application/x-www-form-urlencoded" }
  for name, value in pairs(headers or {}) do all[name] = value end
  if type(body) == "table" then body = http.buildQuery(body) end
  return http.request({ url = url, method = "POST", body = body, headers = all })
end

---------------------------------------------------------------------------- server
local types = {
  html = "text/html; charset=utf-8", htm = "text/html; charset=utf-8", txt = "text/plain; charset=utf-8",
  lua = "text/plain; charset=utf-8", css = "text/css", json = "application/json", bimg = "image/bimg",
  nfp = "image/nfp",
}

local function escapeHtml(text)
  return (tostring(text):gsub('[&<>"\']', {
    ["&"] = "&amp;", ["<"] = "&lt;", [">"] = "&gt;", ['"'] = "&quot;", ["'"] = "&#39;",
  }))
end
http.escapeHtml = escapeHtml

local function errorResponse(status, detail)
  local title = status .. " " .. (reasons[status] or "Error")
  return {
    status = status, headers = { ["Content-Type"] = types.html },
    body = "<html><head><title>" .. title .. "</title></head><body><h1>" .. title .. "</h1><p>"
      .. escapeHtml(detail or "") .. "</p></body></html>",
  }
end

--- Split a URL path into safe file-name segments, or nil, status.
function http.safeSegments(path)
  if path:sub(1, 1) ~= "/" then return nil, 400 end
  local segments = {}
  for piece in path:gmatch("[^/]+") do
    if piece:gsub("%%%x%x", ""):find("%", 1, true) then return nil, 400 end
    local segment = http.urldecode(piece)
    -- Refuse anything a file system could reinterpret: separators, dot segments, hidden files,
    -- trailing dots and spaces, short names and reserved characters.
    if #segment > 128 or not segment:match("^[%w _%-%.!%$'%(%)%+,;=@]+$")
        or segment:sub(1, 1) == "." or segment:sub(1, 1) == " "
        or segment:sub(-1) == "." or segment:sub(-1) == " " then
      return nil, 403
    end
    segments[#segments + 1] = segment
    if #segments > 32 then return nil, 414 end
  end
  return segments
end

local function loadApp(path, shared)
  local env = setmetatable({ require = shared.require, package = shared.package }, { __index = _G })
  local chunk, err = loadfile(path, "t", env)
  if not chunk then return nil, err end
  local ok, handler = pcall(chunk)
  if not ok then return nil, handler end
  if type(handler) ~= "function" then return nil, path .. " did not return a function" end
  return handler
end

local function loadRoutes(site, logger, keep)
  local routes, failures = {}, {}
  local appDir = fs.combine(site.root, "app")
  -- One module cache per site, so that its applications share sessions and libraries.
  local shared = setmetatable({}, { __index = _G })
  shared.require, shared.package = require("cc.require").make(shared, "/" .. appDir)
  -- After a reload the Trunkline modules stay, so that nobody is signed out by an edit.
  for name, module in pairs(keep and keep.package.loaded or {}) do
    if name:match("^trunkline%.") then shared.package.loaded[name] = module end
  end
  -- Applications answer with values of this module (http.PASS), so they must get this copy of it.
  shared.package.loaded["trunkline.http"] = http
  local function scan(dir, prefix, depth)
    for _, name in ipairs(fs.list(dir)) do
      local path = fs.combine(dir, name)
      if fs.isDir(path) then
        if depth < 8 then scan(path, prefix .. name .. "/", depth + 1) end
      elseif name:match("%.lua$") then
        local route = prefix .. name:sub(1, -5)
        if name == "index.lua" then route = prefix:sub(1, -2) end
        local handler, err = loadApp("/" .. path, shared)
        if not handler then
          logger("error loading /" .. path .. ": " .. tostring(err))
          failures[route] = tostring(err)
        end
        routes[route] = handler or false
      end
    end
  end
  if fs.isDir(appDir) then scan(appDir, "", 0) end
  return routes, shared, failures
end

-- What the files under app/ looked like, to notice a change.
local function appSignature(site)
  local out = {}
  local function walk(dir, depth)
    for _, name in ipairs(fs.list(dir)) do
      local path = fs.combine(dir, name)
      if fs.isDir(path) then
        if depth < 8 then walk(path, depth + 1) end
      else
        local attributes = fs.attributes(path)
        out[#out + 1] = path .. ":" .. attributes.modified .. ":" .. attributes.size
      end
    end
  end
  local appDir = fs.combine(site.root, "app")
  if fs.isDir(appDir) then walk(appDir, 0) end
  return table.concat(out, "\n")
end

local Server = {}
Server.__index = Server

--- What an application returns to leave a request to the page file of the same name.
http.PASS = setmetatable({}, { __name = "trunkline.pass" })

---------------------------------------------------------------------------- pages and development mode
local function engine(site)
  if not site.engine then
    local lhtml = require("trunkline.lhtml")
    site.engine = lhtml.new(site.root, { require = function(name) return site.shared.require(name) end })
  end
  return site.engine
end

-- A site is in development while <root>/.dev exists (`site dev`): changes to app/ are loaded at once, and the
-- owner sees what went wrong. The owner is this computer itself, or whoever opened ?dev=<the key in that file>.
local function development(server, site, request)
  local path = fs.combine(site.root, ".dev")
  if not fs.exists(path) or fs.isDir(path) then return nil end
  local signature = appSignature(site)
  if signature ~= site.signature then
    site.signature = signature
    site.routes, site.shared, site.failures = loadRoutes(site, site.logger or server.logger, site.shared)
  end
  local handle = fs.open(path, "r")
  local key = handle and (handle.readAll() or ""):match("^%s*(%x+)") or nil
  if handle then handle.close() end
  local address = request.remoteAddress
  local own = address == "127.0.0.1"
  if not own and address then
    local ok, mine = pcall(function() return require("trunkline.net").localAddress() end)
    own = ok and mine == address
  end
  local cookie = (request.headers["cookie"] or ""):match("trunkline_dev=(%x+)")
  local asked = key ~= nil and (request.queryString or ""):match("dev=(%x+)") == key
  return { owner = own or asked or key ~= nil and cookie == key, remember = asked and key or nil }
end

-- The page file which answers a path: x.lhtml for /x, index.lhtml for a folder. Names starting with _ are parts
-- of pages (layouts, includes), and nothing below app/ is a page.
local function findPage(site, request, segments, appDirs)
  for _, segment in ipairs(segments) do
    if segment:sub(1, 1) == "_" then return nil end
  end
  if segments[1] and segments[1]:lower() == "app" then return nil end
  local relative = table.concat(segments, "/")
  local path = fs.combine(site.root, relative)
  local slash = request.path:sub(-1) == "/"
  local function file(name)
    local full = fs.combine(site.root, name)
    if not fs.exists(full) or fs.isDir(full) then return nil end
    for _, appDir in ipairs(appDirs) do
      if full:lower():sub(1, #appDir + 1) == appDir .. "/" then return nil end
    end
    return name
  end
  local found
  if fs.isDir(path) then
    found = file(fs.combine(relative, "index.lhtml"))
    if found and not slash then
      return { status = 301, headers = { Location = request.path .. "/" }, body = "" }
    end
  elseif not slash or #segments == 0 then
    if relative:lower():match("%.lhtml$") then
      found = file(relative)
    elseif relative ~= "" then
      found = file(relative .. ".lhtml")
    end
  end
  if not found then return nil end
  return nil, function(req)
    return req.render(found)
  end
end
-- Whether a certificate for name serves host.
local function covers(name, host)
  return name == host or (name:sub(1, 2) == "*." and host:match("^[^.]+%.(.+)$") == name:sub(3))
end

-- The certificate names of the secure sites, or none when no site is secure. The first is what a client which
-- asks for a name nobody has gets.
local function certificateNames(server, options)
  local hosts = {}
  for host, site in pairs(server.sites) do
    if site.secure then hosts[#hosts + 1] = host end
  end
  table.sort(hosts)
  local default = server.default
  if default and default.secure then
    local config = options.default
    local host = config.host
    if not host and #hosts == 0 then
      local stored = require("trunkline.secure").list()
      host = #stored == 1 and stored[1].host or nil
      if not host then error("the secure default site needs host = \"<name>\"", 0) end
    end
    if host then hosts[#hosts + 1] = host:lower() end
  end
  if #hosts == 0 then return {} end
  local secure = require("trunkline.secure")
  local names, seen = {}, {}
  for _, host in ipairs(hosts) do
    -- A wildcard certificate stands for several hosts.
    local cert = secure.loadCert(host)
    local name = cert and cert.host or host
    if not seen[name] then
      seen[name] = true
      names[#names + 1] = name
    end
  end
  if #names > secure.MAX_CERTIFICATES then
    error("one server can have " .. secure.MAX_CERTIFICATES .. " https certificates", 0)
  end
  return names
end

--- server{port, securePort, sites = {[host] = {root=, log?, errors?, secure?, redirect?, handlers?}},
-- default = {root=, host?, secure?, redirect?}, logger, maxBody, maxClients, idleTimeout, rate = {requests=, per=}}
-- A secure site is also served over https with the stored certificate of its name (`cert <name>`); redirect sends
-- plain visitors there. Every secure site may have its own certificate, chosen by the name the client asks for;
-- certificates stored later (customers' own domains) are used without a restart. A site with content = "<folder>"
-- serves the live release of trunkline.content before its root.
-- handlers = {[path] = function(request, response)} answer before any file.
-- logger is a log object or a function(line). A site's log is a path or a log object and replaces the logger for
-- its requests. errors = {[status] = file} under the root; without it "errors/<status>.html" is used if present.
-- rate limits each client address; false switches it off. report is a function(line) which also gets every line
-- about an error, whichever log it went to.
function http.server(options)
  options = options or {}
  local logger = options.logger
  if type(logger) == "table" then
    local object = logger
    logger = function(line) object:write(line) end
  end
  local function reporting(write)
    local report = options.report
    if not report then return write end
    return function(line)
      write(line)
      if line:sub(1, 5) == "error" then report(line) end
    end
  end
  local self = setmetatable({
    port = options.port or 80, maxBody = options.maxBody or http.MAX_BODY,
    maxClients = options.maxClients, idleTimeout = options.idleTimeout or 15,
    logger = reporting(logger or function() end), sites = {},
  }, Server)
  local rate = options.rate
  if rate ~= false then
    rate = rate or {}
    self.limiter = limit.new(rate.requests or 60, rate.per or 10)
  end
  local function site(config)
    if type(config) == "string" then config = { root = config } end
    local out = { root = fs.combine(config.root or "/www"), errors = config.errors, handlers = config.handlers,
      secure = config.secure and true or false, redirect = config.redirect and true or false,
      content = type(config.content) == "string" and config.content or nil }
    local siteLog = config.log
    if type(siteLog) == "string" then siteLog = require("trunkline.log").open(siteLog) end
    if type(siteLog) == "table" then
      out.logger = function(line) siteLog:write(line) end
    elseif type(siteLog) == "function" then
      out.logger = siteLog
    end
    if out.logger then out.logger = reporting(out.logger) end
    out.signature = appSignature(out)
    out.routes, out.shared, out.failures = loadRoutes(out, out.logger or self.logger)
    return out
  end
  for host, config in pairs(options.sites or {}) do self.sites[host:lower()] = site(config) end
  if options.default then
    self.default = site(options.default)
  elseif not next(self.sites) then
    self.default = site({ root = "/www" })
  end
  self.securePort = options.securePort or http.SECURE_PORT
  self.certNames = certificateNames(self, options)
  self.certName = self.certNames[1]
  return self
end

local function readFile(path)
  local handle = fs.open(path, "rb")
  if not handle then return nil end
  local data = handle.readAll() or ""
  handle.close()
  return data
end

local function static(site, request, segments, appDirs)
  -- Application source is never served, whatever the case of the name.
  if segments[1] and segments[1]:lower() == "app" then return nil end
  local path = fs.combine(site.root, table.concat(segments, "/"))
  -- Page source is never served, whatever the case of the name.
  if path:lower():match("%.lhtml$") then return nil end
  if site.root ~= "" and path ~= site.root and path:sub(1, #site.root + 1) ~= site.root .. "/" then return nil end
  if fs.isDir(path) then
    local index = fs.combine(path, "index.html")
    if not fs.exists(index) or fs.isDir(index) then return nil end
    if request.path:sub(-1) ~= "/" then
      return { status = 301, headers = { Location = request.path .. "/" }, body = "" }
    end
    path = index
  elseif request.path:sub(-1) == "/" and #segments > 0 then
    return nil
  end
  if not fs.exists(path) or fs.isDir(path) then return nil end
  -- Nor is it when one site's root lies inside another's.
  local lower = path:lower()
  for _, appDir in ipairs(appDirs) do
    if lower:sub(1, #appDir + 1) == appDir .. "/" then return nil end
  end
  local data = readFile(path)
  if not data then return nil end
  local extension = path:match("%.([%w]+)$")
  return {
    status = 200, body = data,
    headers = { ["Content-Type"] = types[extension and extension:lower()] or "application/octet-stream" },
  }
end

local Response = {}
Response.__index = Response

function Response:write(...)
  for i = 1, select("#", ...) do self.parts[#self.parts + 1] = tostring((select(i, ...))) end
end

function Response:send(body)
  self.parts = { tostring(body) }
end

function Response:setHeader(name, value)
  if not validHeader(name, value) then error("bad header", 2) end
  self.headers[name] = tostring(value)
end

--- Over https the cookie is Secure, so it is never sent over http; options.secure = false changes that.
function Response:setCookie(name, value, options)
  options = options or {}
  local cookie = name .. "=" .. value .. "; Path=" .. (options.path or "/")
  if options.maxAge then cookie = cookie .. "; Max-Age=" .. math.floor(options.maxAge) end
  if options.httpOnly then cookie = cookie .. "; HttpOnly" end
  local secure = options.secure
  if secure == nil then secure = self.secure end
  if secure then cookie = cookie .. "; Secure" end
  if not tostring(name):match("^[%w_%-]+$") or tostring(value):find("[%z\r\n;]") or cookie:find("[\r\n]") then
    error("bad cookie", 2)
  end
  self.cookies[#self.cookies + 1] = cookie
end

function Response:redirect(url, status)
  self.status = status or 303
  self:setHeader("Location", url)
end

local function dynamic(site, request, segments)
  local parts = {}
  for i = 1, #segments do parts[i] = segments[i] end
  local rest = {}
  if parts[1] == "_site" then return nil end
  while true do
    local handler = site.routes[table.concat(parts, "/")]
    if handler == false then return errorResponse(500, "This application failed to load.") end
    -- The index route only serves the site root itself.
    if handler and (#parts > 0 or #segments == 0) then return nil, handler, table.concat(rest, "/") end
    if #parts == 0 then return nil end
    table.insert(rest, 1, table.remove(parts))
  end
end

function Server:siteFor(host)
  return (host and self.sites[host]) or self.default
end

function Server:logFor(host)
  local site = self:siteFor(host)
  return site and site.logger or self.logger
end

-- A site's own page for an error status, keeping the status and headers.
local function customError(site, response)
  if not site or response.status < 400 then return response end
  local name = site.errors and site.errors[response.status] or ("errors/" .. response.status .. ".html")
  local path = fs.combine(site.root, name)
  local inside = site.root == "" or path:sub(1, #site.root + 1) == site.root .. "/"
  if inside and fs.exists(path) and not fs.isDir(path) then
    local data = readFile(path)
    if data then
      response.body = data
      response.headers["Content-Type"] = types.html
    end
  end
  return response
end

--- Produce the response for a parsed request {method, path, queryString, headers, body, remoteAddress}.
function Server:process(request)
  local site = self:siteFor(request.host)
  local response, replaceable = self:_process(request, site)
  -- A page an application wrote itself is left alone.
  if replaceable ~= false then return customError(site, response) end
  return response
end

local ENDORSEMENTS = "/.well-known/trunkline-endorsements"

-- The certificates to offer now: those of the sites first, then whatever else is stored here. Read again when
-- the folder of certificates has changed.
function Server:_certificates()
  local secure = require("trunkline.secure")
  local signature = {}
  if fs.isDir(secure.CERT_DIR) then
    for _, file in ipairs(fs.list(secure.CERT_DIR)) do
      if file:match("%.cert$") then
        local attributes = fs.attributes(fs.combine(secure.CERT_DIR, file))
        signature[#signature + 1] = file .. ":" .. attributes.modified .. ":" .. attributes.size
      end
    end
  end
  signature = table.concat(signature, ";")
  if signature == self.certSignature and self.certBundle then return self.certBundle end
  local list, seen = {}, {}
  local function add(cert)
    if cert and not seen[cert.host] and #list < secure.MAX_CERTIFICATES then
      seen[cert.host] = true
      list[#list + 1] = cert
    end
  end
  for _, name in ipairs(self.certNames) do add((secure.loadCert(name))) end
  for _, cert in ipairs(secure.list()) do add(cert) end
  self.certSignature, self.certBundle = signature, list
  return list
end

-- Whether a certificate of this server serves host; serverName is the name the client asked for, when known.
function Server:_covered(host, serverName)
  if not self.certName or type(host) ~= "string" then return false end
  local secure = require("trunkline.secure")
  if serverName then
    local chosen = secure.loadCert(serverName)
    if chosen then return covers(chosen.host, host) end
  end
  for _, name in ipairs(self.certNames) do
    if covers(name, host) then return true end
  end
  return secure.loadCert(host) ~= nil
end

local function contentOf(site)
  if site.content and not site.store then
    local opened, code, message = require("trunkline.content").open(site.content)
    if not opened then return nil, message or code end
    site.store = opened
  end
  return site.store
end

local MANIFEST = "/.well-known/trunkline-app.json"

-- The web app manifest: from the content of the site, else a file of its folder.
local function manifest(site, request)
  local data
  local contents = contentOf(site)
  if contents then
    local found = contents:serve("trunkline-app.json", false, request.headers["cookie"])
    data = found and found.status == 200 and found.body or nil
  end
  if not data then
    for _, name in ipairs({ ".well-known/trunkline-app.json", "trunkline-app.json" }) do
      local path = fs.combine(site.root, name)
      if fs.exists(path) and not fs.isDir(path) then
        local handle = fs.open(path, "rb")
        if handle then
          data = handle.readAll() or ""
          handle.close()
          break
        end
      end
    end
  end
  if data then
    return { status = 200, body = data, headers = { ["Content-Type"] = types.json } }
  end
end

-- The answer which sends a plain request to the secure address, or nil.
function Server:_upgrade(request, site)
  local host = request.host
  if request.secure or not (site.secure and site.redirect and self.certName) then return nil end
  if not (host and host:match("^[a-z0-9%-%.]+$") and self:_covered(host)) then return nil end
  if request.target and request.target:sub(1, 1) ~= "/" then return nil end
  local port = self.securePort ~= http.SECURE_PORT and (":" .. self.securePort) or ""
  local target = request.target or request.path
  return { status = 301, headers = { Location = "https://" .. host .. port .. target }, body = "" }
end

function Server:_process(request, site)
  local host = request.host
  if not site or (request.secure and not site.secure) then
    return errorResponse(404, "No site is configured for " .. tostring(host))
  end
  -- A name the certificate does not cover was not proven to the client.
  if request.secure and self.certName and not self:_covered(host, request.serverName) then
    return errorResponse(421, "This connection is not for " .. tostring(host)), false
  end
  local upgrade = self:_upgrade(request, site)
  if upgrade then return upgrade, false end
  if request.secure and request.path == ENDORSEMENTS and request.method ~= "POST" then
    local list = require("trunkline.trust").stored(host)
    if #list == 0 then return errorResponse(404, "Nobody has vouched for this site.") end
    return { status = 200, headers = { ["Content-Type"] = types.json },
      body = textutils.serialiseJSON(list) }, false
  end
  if request.path:sub(1, 16) == "/.trunkline/pkg/" and fs.isDir(fs.combine(site.root, ".pkg")) then
    local cert = require("trunkline.secure").loadCert(host)
    return require("trunkline.pkg").serve(site.root, request, cert and cert.host or self.certName), false
  end
  local dev = development(self, site, request)
  local early, handler, pathInfo, segments, status, catchAll
  local appDirs = {}
  local function addAppDir(each) appDirs[#appDirs + 1] = fs.combine(each.root, "app"):lower() end
  for _, each in pairs(self.sites) do addAppDir(each) end
  if self.default then addAppDir(self.default) end
  local mounted = site.handlers
    -- trunkline.confirm mounts one handler for all its ids.
    and (site.handlers[request.path] or site.handlers[request.path:match("^(/%.trunkline/confirm/)%x+$")])
  if mounted then
    handler, pathInfo = mounted, ""
  elseif site.content and (request.path == "/.trunkline/content" or request.path == "/.trunkline/preview") then
    local contents, problem = contentOf(site)
    if not contents then
      self:logFor(host)("content: " .. tostring(problem))
      return errorResponse(500, "The content of this site cannot be read.")
    end
    handler, pathInfo = function(q, r) contents:handle(q, r) end, ""
  elseif request.path == MANIFEST and request.secure and request.method ~= "POST" then
    local found = manifest(site, request)
    if found then return found, false end
    -- A manifest made by a program: app/notify.lua, else app/_site.lua.
    local route = site.routes.notify
    if route == nil then route = site.routes._site end
    if route == nil then return errorResponse(404, "There is no page at " .. request.path), false end
    if route == false then return errorResponse(500, "This application failed to load."), false end
    handler, pathInfo = route, ""
  else
    -- Hidden paths are refused, except the phone's calls for confirming and for notices: the application
    -- app/confirm.lua or app/notify.lua takes them, else app/_site.lua.
    local helper, operation = request.path:match("^/%.trunkline/(%a+)/(%w+)$")
    if helper == "confirm" or helper == "notify" then
      segments = { helper, operation }
    else
      segments, status = http.safeSegments(request.path)
    end
    if not segments then return errorResponse(status, "That path is not allowed.") end
    early, handler, pathInfo = dynamic(site, request, segments)
    -- app/_site.lua sees everything which is not a file or an application of its own.
    if not early and not handler and site.routes._site ~= nil then
      if site.routes._site == false then
        handler, pathInfo = function() error(site.failures._site, 0) end, ""
      else
        handler, pathInfo, catchAll = site.routes._site, "", true
      end
    end
  end

  -- A real file wins over an application reached only by prefix.
  if segments and request.method ~= "POST" and (not handler or pathInfo ~= "" or catchAll) then
    local contents = contentOf(site)
    if contents then
      local found = contents:serve(table.concat(segments, "/"), request.path:sub(-1) == "/",
        request.headers["cookie"], request.path)
      if found then return found end
    end
    local file = static(site, request, segments, appDirs)
    if file then return file end
  end
  if early then
    if early.status == 500 and dev and dev.owner then
      return errorResponse(500, table.concat({ "This application failed to load.",
        next(site.failures) and select(2, next(site.failures)) or "" }, " ")), false
    end
    return early
  end
  if not handler and segments then
    local redirect
    redirect, handler = findPage(site, request, segments, appDirs)
    if redirect then return redirect end
    if handler then pathInfo = "" end
  end
  if not handler then
    if request.method == "POST" and static(site, request, segments, appDirs) then
      local response = errorResponse(405, "This page does not accept POST.")
      response.headers["Allow"] = "GET, HEAD"
      return response
    end
    return errorResponse(404, "There is no page at " .. request.path)
  end

  request.pathInfo = pathInfo ~= "" and ("/" .. pathInfo) or ""
  request.query = http.parseQuery(request.queryString)
  local contentType = request.headers["content-type"] or ""
  request.form = contentType:find("application/x-www-form-urlencoded", 1, true)
    and http.parseQuery(request.body) or {}
  request.cookies = {}
  for name, value in (request.headers["cookie"] or ""):gmatch("([^=;%s]+)=([^;]*)") do
    request.cookies[name] = value
  end
  local response = setmetatable({ status = 200, headers = {}, cookies = {}, parts = {},
    secure = request.secure and true or nil }, Response)
  if dev and dev.remember then
    response:setCookie("trunkline_dev", dev.remember, { httpOnly = true })
  end
  request.render = function(name, vars)
    local values = { request = request, response = response, query = request.query, form = request.form,
      c = request.context }
    for key, value in pairs(vars or {}) do values[key] = value end
    return engine(site):render(name, values)
  end
  -- Whether wrap() leaves the title to the body: a layout has its own heading.
  request.hasLayout = function() return engine(site):exists("_layout.lhtml") end
  -- A body in the site's _layout.lhtml, when it has one.
  request.wrap = function(title, body)
    local pages = engine(site)
    if pages:exists("_layout.lhtml") then
      return pages:wrap("_layout.lhtml", body, { title = title, request = request, response = response,
        query = request.query, form = request.form, c = request.context })
    end
    return "<title>" .. escapeHtml(title) .. "</title><h1>" .. escapeHtml(title) .. "</h1>" .. body
  end
  local ok, result = pcall(handler, request, response)
  if ok and result == http.PASS then
    local redirect, page = nil, nil
    if segments then redirect, page = findPage(site, request, segments, appDirs) end
    if redirect then return redirect end
    if not page then return errorResponse(404, "There is no page at " .. request.path) end
    ok, result = pcall(page, request, response)
  end
  if not ok then
    self:logFor(host)("error in " .. request.path .. ": " .. tostring(result))
    -- Visitors learn nothing about the code; the owner of a site in development sees file and line.
    if dev and dev.owner then return errorResponse(500, tostring(result)), false end
    return errorResponse(500, "The application failed.")
  end
  if type(result) == "string" then response:write(result) end
  if not response.headers["Content-Type"] then response.headers["Content-Type"] = types.html end
  local body = table.concat(response.parts)
  return { status = response.status, headers = response.headers, cookies = response.cookies, body = body },
    body == ""
end

local function serialise(response, method, keepAlive)
  local lines = { ("HTTP/1.1 %d %s"):format(response.status, reasons[response.status] or "Status") }
  for name, value in pairs(response.headers) do
    if name:lower() ~= "content-length" and name:lower() ~= "connection" then
      lines[#lines + 1] = name .. ": " .. value
    end
  end
  for _, cookie in ipairs(response.cookies or {}) do lines[#lines + 1] = "Set-Cookie: " .. cookie end
  lines[#lines + 1] = "Content-Length: " .. #response.body
  lines[#lines + 1] = "Connection: " .. (keepAlive and "keep-alive" or "close")
  local head = table.concat(lines, "\r\n") .. "\r\n\r\n"
  if method == "HEAD" then return head end
  return head .. response.body
end

-- How long a new connection has to send its first request line.
http.FIRST_LINE_TIMEOUT = 5

-- One request from a connection. Returns request, or nil and an error status (nil status: just close).
function Server:read(conn, first)
  local timeout = first and math.min(self.idleTimeout, http.FIRST_LINE_TIMEOUT) or self.idleTimeout
  local line, code = conn:readLine(timeout, 8192)
  if not line then return nil, code == "too_large" and 414 or nil end
  local method, target, version = line:match("^(%u+) (%S+) (HTTP/1%.%d)$")
  if not method or not version then return nil, 400 end
  local headers, problem = readHeaders(conn, os.clock() + self.idleTimeout)
  if not headers then return nil, problem == "too_large" and 431 or 400 end
  local request = {
    method = method, target = target, headers = headers, body = "",
    remoteAddress = conn.remoteAddress, secure = conn.secure and true or false, serverName = conn.serverName,
  }
  request.path, request.queryString = target:match("^([^?]*)%?(.*)$")
  if not request.path then request.path, request.queryString = target, "" end
  local host = headers["host"]
  if not host then return nil, 400, request end
  request.host = host:lower():gsub(":%d+$", ""):gsub("%.$", "")
  if method ~= "GET" and method ~= "HEAD" and method ~= "POST" then return nil, 501, request end
  if headers["transfer-encoding"] then return nil, 501, request end
  local length = headers["content-length"]
  if length then
    if not length:match("^%d+$") then return nil, 400, request end
    length = tonumber(length)
    if length > self.maxBody then return nil, 413, request end
    if length > 0 then
      request.body = conn:readExactly(length, 60)
      if not request.body then return nil, nil, request end
    end
  end
  return request
end

function Server:handle(conn)
  for served = 1, 20 do
    local request, status, partial = self:read(conn, served == 1)
    local response
    local allowed, wait = true, nil
    if self.limiter and (request or status) then allowed, wait = self.limiter:take(tostring(conn.remoteAddress)) end
    if not allowed then
      local seen = request or partial
      response = customError(seen and self:siteFor(seen.host), errorResponse(429, "Try again in " .. wait .. "s."))
      response.headers["Retry-After"] = tostring(wait)
      request, partial = nil, seen
    elseif request then
      local ok, result = pcall(self.process, self, request)
      if ok then
        response = result
      else
        self.logger("error: " .. tostring(result))
        response = errorResponse(500)
      end
    elseif status then
      response = customError(partial and self:siteFor(partial.host), errorResponse(status))
    else
      return
    end
    local keepAlive = request ~= nil and (request.headers["connection"] or ""):lower() == "keep-alive"
    local seen = request or partial or {}
    -- The query is left out: it can carry keys and private words.
    local target = tostring(seen.target or "-"):match("^[^?]*")
    self:logFor(seen.host)(('%d %s %s "%s %s" %d %d'):format(os.epoch("utc") / 1000, tostring(conn.remoteAddress),
      tostring(seen.host or "-"), tostring(seen.method or "-"), target, response.status, #response.body))
    if not conn:send(serialise(response, seen.method, keepAlive)) then return end
    if not keepAlive then return end
  end
end

function Server:_serve(port, scheduler, handler)
  return net.serve(port, handler, {
    scheduler = scheduler, maxClients = self.maxClients, idleTimeout = self.idleTimeout,
    onError = function(err) self.logger("error: " .. tostring(err)) end,
  })
end

-- A connection on the secure port: the handshake first, with the certificate as it is stored now.
function Server:_secureHandle(conn)
  local secure = require("trunkline.secure")
  local certificates = self:_certificates()
  if #certificates == 0 then
    self.logger("error: no certificate for " .. tostring(self.certName))
    return
  end
  if secure.wrapServer(conn, certificates, 10) then self:handle(conn) end
end

--- Listen on a net scheduler (returns the server handle). A server with a secure site also listens on
-- securePort.
function Server:start(scheduler)
  local plain, code, message = self:_serve(self.port, scheduler, function(conn) self:handle(conn) end)
  if not plain or not self.certName then return plain, code, message end
  local secured
  secured, code, message = self:_serve(self.securePort, scheduler, function(conn) self:_secureHandle(conn) end)
  if not secured then
    plain.close()
    return nil, code, message
  end
  return { port = self.port, securePort = self.securePort, close = function()
    plain.close()
    secured.close()
  end }
end

--- Serve until terminated.
function Server:run()
  local scheduler = net.scheduler(function(err) self.logger("error: " .. tostring(err)) end)
  local handle, code, message = self:start(scheduler)
  if not handle then return nil, code, message end
  local ok, err = pcall(scheduler.run, scheduler)
  handle.close()
  if not ok then error(err, 0) end
  return true
end

return http
