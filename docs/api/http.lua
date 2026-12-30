---@meta trunkline.http
--- On: computer, turtle
---
--- HTTP and HTTPS client and server over Trunkline, with cookies and URL helpers.
--- This is not the `http` global of CC: Tweaked, which stays as it is. Only GET, HEAD and POST, and no chunked
--- transfer. A request to an `https://` address is only answered by a server which proves it owns the name, and is
--- never redirected to `http://`.
---
--- A handler gets `trunkline.web.Request` and `trunkline.web.Response`, described with `trunkline.web`.

--- Requests, servers, cookies and URLs.
--- A server and a visitor in one program:
--- ```lua
--- local http = require("trunkline.http")
--- local net = require("trunkline.net")
--- local server = http.server({ default = { root = "/lamp", handlers = {
---   ["/lamp"] = function(request, response) return "lamp " .. (request.query.on or "off") end } } })
--- local tasks = net.scheduler()
--- server:start(tasks)
--- tasks:spawn(function()
---   local answer = assert(http.get("http://10.0.0.1/lamp?on=yes"))
---   print(answer.status, answer.body)
---   tasks:stop()
--- end)
--- tasks:run()
--- ```
---@class trunkline.http
---@field MAX_HEADER integer  Bytes of a header block: 16384.
---@field MAX_BODY integer  Default largest body in bytes: 262144.
---@field SECURE_PORT integer  443.
---@field MAX_COOKIE_BYTES integer  Of one cookie jar: 32768.
---@field MAX_COOKIE_HOSTS integer  Hosts in one jar: 64.
---@field FIRST_LINE_TIMEOUT number  Seconds a new connection has for its first line: 5.
---@field reasons table<integer, string>  Status to words.
---@field PASS table  A handler returns it to leave the request to the page file of the same name.
local http = {}

--- Percent-encodes everything but letters, digits, `- . _ ~`.
--- ```lua
--- print(require("trunkline.http").urlencode("iron ore & coal"))
--- ```
---@param text any  Turned into text with `tostring`.
---@return string encoded
function http.urlencode(text) end

--- Percent-decodes.
--- ```lua
--- print(require("trunkline.http").urldecode("oak+log%21", true))
--- ```
---@param text string
---@param plus? boolean  Also turn "+" into a space (forms and queries). Default false.
---@return string decoded
function http.urldecode(text, plus) end

--- A query or form body as a table (the last value of a name wins) and as a list in order. At most 256 pairs.
--- ```lua
--- local map, list = require("trunkline.http").parseQuery("a=1&a=2")
--- print(map.a, #list)
--- ```
---@param text? string  Default "".
---@return table<string, string> map
---@return string[][] list  Each is `{name, value}`.
function http.parseQuery(text) end

--- A query from a table of names (sorted) or an ordered list of `{name, value}`.
--- ```lua
--- print(require("trunkline.http").buildQuery({ crop = "wheat", rows = 4 }))
--- ```
---@param values table
---@return string query
function http.buildQuery(values) end

--- Splits a URL. A bare domain means `http://`.
--- Fails: invalid
--- ```lua
--- local url = require("trunkline.http").parseUrl("arcade.mc/play?level=2")
--- print(url.scheme, url.host, url.port, url.path, url.query)
--- ```
---@param url string  At most 2048 characters.
---@return trunkline.http.Url? parts
---@return string? code
---@return string? message
function http.parseUrl(url) end

--- The URL made of its parts.
---@param parts trunkline.http.Url
---@return string url
function http.formatUrl(parts) end

--- A link of a page resolved against the page's address.
--- Fails: invalid
--- ```lua
--- local http = require("trunkline.http")
--- print(http.resolveUrl("http://station.mc/a/b", "../times"))
--- ```
---@param base string
---@param reference string
---@return string? url
---@return string? code
---@return string? message
function http.resolveUrl(base, reference) end

--- A cookie jar: cookies per exact host with Path and Max-Age, 32 per host, 4096 bytes a line, the oldest dropped.
--- ```lua
--- local jar = require("trunkline.http").cookieJar()
--- jar:store("inn.mc", { "room=4; Path=/" })
--- print(jar:header("inn.mc", "/key"))
--- ```
---@return trunkline.http.Jar jar
function http.cookieJar() end

--- One request, following redirects. A method other than GET, HEAD and POST is `invalid`.
--- Fails: invalid, not_found, unreachable, timeout, refused, reset, closed, insecure, limit, untrusted, expired, tls_failed, too_large
--- ```lua
--- local http = require("trunkline.http")
--- local answer, code, message = http.request({ url = "http://peer.mc:7/", timeout = 3 })
--- print(answer and answer.status or (code .. ": " .. message))
--- ```
---@async
---@param options trunkline.http.RequestOptions
---@return trunkline.http.Answer? answer
---@return string? code
---@return string? message
function http.request(options) end

--- `request` with GET.
--- Fails: invalid, not_found, unreachable, timeout, refused, reset, closed, insecure, limit, untrusted, expired, tls_failed, too_large
--- ```lua
--- local http = require("trunkline.http")
--- print(select(2, http.get("http://no-such-mine.mc/")))
--- ```
---@async
---@param url string
---@param headers? table<string, string>  Default none.
---@return trunkline.http.Answer? answer
---@return string? code
---@return string? message
function http.get(url, headers) end

--- `request` with POST. A table body is sent as a form.
--- Fails: invalid, not_found, unreachable, timeout, refused, reset, closed, insecure, limit, untrusted, expired, tls_failed, too_large
---@async
---@param url string
---@param body string|table
---@param headers? table<string, string>  Default: a form content type.
---@return trunkline.http.Answer? answer
---@return string? code
---@return string? message
function http.post(url, body, headers) end

--- `& < > " '` as entities, for text put into HTML.
--- ```lua
--- print(require("trunkline.http").escapeHtml("<Bo's mine>"))
--- ```
---@param text any
---@return string html
function http.escapeHtml(text) end

--- A URL path as safe file-name parts, or nil and a status (400, 403, 414). Separators, dot segments, hidden
--- files and reserved characters are refused.
--- ```lua
--- local http = require("trunkline.http")
--- print(http.safeSegments("/a/../b"))
--- ```
---@param path string
---@return string[]? parts
---@return integer? status
function http.safeSegments(path) end

--- A web server. It serves files below a root, `.lhtml` pages and the applications in `<root>/app/`. An error when
--- a secure default site has no certificate name.
--- ```lua serves
--- local http = require("trunkline.http")
--- local server = http.server({ default = { root = "/station", handlers = {
---   ["/next"] = function(request, response) return "Train at noon" end } } })
--- server:run()
--- ```
---@param options? trunkline.http.ServerOptions  Default: every field's own default.
---@return trunkline.http.Server server
function http.server(options) end

--- A parsed address.
--- Example: { scheme = "http", host = "arcade.mc", port = 80, path = "/play", query = "level=2" }
---@class trunkline.http.Url
---@field scheme? "http"|"https"  Missing means "http" to `formatUrl`.
---@field host string
---@field port integer
---@field path string  Starts with "/".
---@field query? string  Without "?". Missing without one.
---@field fragment? string  Without "#". Missing without one.

--- For `http.request`.
---@class trunkline.http.RequestOptions
---@field url? string  Without it the request is `invalid`.
---@field method? string  "GET", "HEAD" or "POST". Default "GET".
---@field headers? table<string, string>  Host, Content-Length and Connection are set for you. Default none.
---@field body? string  Default none.
---@field timeout? number  Seconds for everything. Default 15.
---@field maxBytes? integer  Largest answer. Default 262144.
---@field redirects? integer  Most redirects followed; 0 returns the redirect. Default 5.
---@field jar? trunkline.http.Jar  Cookies to send and keep. Default none.

--- What a request returns.
--- Example: { status = 200, reason = "OK", headers = { ["content-type"] = "text/html" }, body = "hi", url = "http://farm.mc/", method = "GET", cookies = {}, secure = false }
---@class trunkline.http.Answer
---@field status integer
---@field reason string
---@field headers table<string, string>  Names in lower case; repeated ones joined with ", ".
---@field body string
---@field url string  After redirects.
---@field method string  Of the last request.
---@field cookies string[]  The Set-Cookie lines.
---@field secure boolean  Over https.

--- For `http.server`.
---@class trunkline.http.ServerOptions
---@field port? integer  Default 80.
---@field securePort? integer  Default 443.
---@field sites? table<string, trunkline.cfg.Site|string>  By host name; a site is its folder or a table (see `trunkline.cfg.Site`; `handlers` = path to function, answered before any file). Default none.
---@field default? trunkline.cfg.Site|string  For any other name. Default: `/www` when there are no `sites`.
---@field logger? trunkline.log.Log|fun(line: string)  Default none.
---@field maxBody? integer  Default 262144.
---@field maxClients? integer  Default: that of `net.serve`.
---@field idleTimeout? number  Seconds. Default 15.
---@field rate? table|boolean  `{requests, per}` for each client address; false switches it off. Default 60 in 10 s.

--- A cookie jar.
--- Probe: require("trunkline.http").cookieJar()
---@class trunkline.http.Jar
---@field private hosts table
---@field private sequence integer
local Jar = {}

--- Keeps the Set-Cookie lines of one answer. A Secure cookie is only set or replaced by https.
---@param host string
---@param lines? string[]  Default none.
---@param secure? boolean  The lines came over https. Default false.
function Jar:store(host, lines, secure) end

--- The Cookie header for a request, or nil.
---@param host string
---@param path string
---@param secure? boolean  The request is https. Default false: Secure cookies are left out.
---@return string? header
function Jar:header(host, path, secure) end

--- The cookies which outlive the session, for saving.
---@return table[] cookies  `{host, name, value, path, expires, secure?}`.
function Jar:export() end

--- Takes back what `export` gave; ended and damaged entries are passed over.
---@param list table[]
function Jar:import(list) end

--- Forgets everything.
function Jar:clear() end

---@private
function Jar:_all() end

---@private
function Jar:_add(host, cookie) end

---@private
function Jar:_trim() end

--- What `http.server` gives.
--- Probe: require("trunkline.http").server({ default = { root = "/probe-web" }, securePort = 8443 })
---@class trunkline.http.Server
---@field port integer
---@field securePort integer
---@field maxBody integer
---@field maxClients? integer  Missing unless set.
---@field idleTimeout number
---@field private logger function
---@field private sites table
---@field private default? table  Missing with sites and no default.
---@field private limiter? table  Missing when rate is false.
---@field private certNames table
---@field private certName? string  Missing without secure sites.
---@field private certSignature? string  Missing until certificates are read.
---@field private certBundle? table  Missing until certificates are read.
local Server = {}

--- Listens on a `net.scheduler` and returns a handle with `close()`. A server with a secure site also listens on
--- `securePort`.
--- Fails: in_use, limit, invalid
---@param scheduler? trunkline.net.Scheduler  Without it the call does not return.
---@return table? handle  `{port, securePort?, close()}`.
---@return string? code
---@return string? message
function Server:start(scheduler) end

--- Serves until terminated.
--- Fails: in_use, limit, invalid
---@async
---@return true? ok
---@return string? code
---@return string? message
function Server:run() end

--- Answers one parsed request without the network, as `Server:run` would. For tests.
--- ```lua
--- local server = require("trunkline.http").server({ default = { root = "/bell", handlers = {
---   ["/"] = function() return "ding" end } } })
--- local answer = server:process({ method = "GET", path = "/", queryString = "", headers = {}, body = "" })
--- print(answer.status, answer.body)
--- ```
---@param request table  `{method, path, queryString, headers, body, host?, remoteAddress?, secure?}`.
---@return table response  `{status, headers, cookies?, body}`.
function Server:process(request) end

---@private
function Server:siteFor(host) end

---@private
function Server:logFor(host) end

---@private
function Server:_certificates() end

---@private
function Server:_covered(host, serverName) end

---@private
function Server:_upgrade(request, site) end

---@private
function Server:_process(request, site) end

---@private
function Server:read(conn, first) end

---@private
function Server:handle(conn) end

---@private
function Server:_serve(port, scheduler, handler) end

---@private
function Server:_secureHandle(conn) end

return http
