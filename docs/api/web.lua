---@meta trunkline.web
--- On: computer, turtle
---
--- Helpers for web applications: sessions, accounts and forms. Sessions are in memory; accounts are on disk.
--- A handler of the web server is `function(request, response)`; the two tables are `trunkline.web.Request` and `trunkline.web.Response`.

--- Sessions, users and forms.
---@class trunkline.web
---@field MAX_REMOVED integer  Removed names remembered, 200.
local web = {}

--- One session store per cookie name, shared by every app of a site.
--- ```lua
--- local sessions = require("trunkline.web").sessions({ name = "game", ttl = 600 })
--- print(sessions.name, sessions.ttl)
--- ```
---@param options? trunkline.web.SessionOptions  Default: every field's own default.
---@return trunkline.web.Sessions sessions
function web.sessions(options) end

--- Accounts stored as password verifiers.
--- ```lua
--- local users = require("trunkline.web").users("/srv/players")
--- assert(users:register("ann", "hunter22"))
--- print(users:check("ann", "hunter22"))
--- ```
---@param dir string  Folder for the accounts.
---@param options? trunkline.web.UserOptions  Default: every field's own default.
---@return trunkline.web.Users users
function web.users(dir, options) end

--- HTML for a form, with its values refilled and errors shown.
--- ```lua
--- local web = require("trunkline.web")
--- print(web.form({ action = "/vote", fields = {
---   { name = "choice", type = "radio", options = { "farm", "mine" } },
--- } }))
--- ```
---@param spec trunkline.web.FormSpec
---@param token? string  Adds the hidden anti-forgery field. Omitted: none.
---@param values? table<string, string>  Refills the fields. Default none.
---@param errors? table<string, string>  Messages by field name. Default none.
---@return string html
function web.form(spec, token, values, errors) end

--- Checks a submitted form. Returns the values, or nil, errors by field name and the values.
--- ```lua
--- local web = require("trunkline.web")
--- local spec = { fields = { { name = "team", type = "select", options = { "red", "blue" } } } }
--- local values, errors = web.validate(spec, { team = "green" })
--- print(values and values.team or errors.team)
--- ```
---@param spec trunkline.web.FormSpec
---@param form table<string, string>  Submitted values.
---@return table<string, string>? values
---@return table<string, string>? errors
---@return table<string, string>? entered
function web.validate(spec, form) end

--- True when a POST carries the session's token in `_token`.
---@param session trunkline.web.Session
---@param request trunkline.web.Request  The web server's request.
---@return boolean ok
function web.checkToken(session, request) end

--- For `sessions`.
---@class trunkline.web.SessionOptions
---@field name? string  Cookie name. Default "sid".
---@field ttl? number  Seconds without a visit. Default 1800.
---@field max? integer  Sessions kept. Default 256.

--- For `users`.
---@class trunkline.web.UserOptions
---@field max? integer  Accounts. Default 200.
---@field attempts? integer  Password tries per name per minute. Default 5.
---@field iterations? integer  PBKDF2 iterations. Default 4000.

--- A store of sessions.
--- Probe: require("trunkline.web").sessions({ name = "probe" })
---@class trunkline.web.Sessions
---@field name string
---@field ttl number
---@field max integer
---@field byId table<string, trunkline.web.Session>
---@field count integer
---@field clock function  Seconds.
local Sessions = {}

---@private
function Sessions:_drop(id) end

---@private
function Sessions:_add(session, response) end

--- The visitor's session, made when there is none. Pass the two tables the web server gave the handler: it reads
--- `request.cookies` and `request.secure` and sets the cookie on `response`.
---@param request trunkline.web.Request  The web server's request.
---@param response trunkline.web.Response  The web server's response.
---@return trunkline.web.Session session
function Sessions:get(request, response) end

--- The visitor's session if there is one.
---@param request trunkline.web.Request
---@return trunkline.web.Session? session
function Sessions:peek(request) end

--- A new id and token for the same data. Call after signing someone in.
---@param session trunkline.web.Session
---@param request trunkline.web.Request
---@param response trunkline.web.Response
---@return trunkline.web.Session session
function Sessions:renew(session, request, response) end

--- Ends the visitor's session.
---@param request trunkline.web.Request
---@param response trunkline.web.Response
function Sessions:destroy(request, response) end

--- One visitor's session.
--- Example: { expires = 1806.5, secure = false, token = "3990cdd41da44a3586937473fa101bf0", id = "b209f7b1cf19f2ae66c6b03e9a30d828", data = {} }
---@class trunkline.web.Session
---@field id string  The cookie's value.
---@field token string  For forms.
---@field data table  Yours to fill.
---@field expires number  On the store's clock.
---@field secure boolean  Made over https; never used over http.
---@field signed? boolean  True after `renew`. Missing before.

--- Accounts in one folder.
--- Probe: require("trunkline.web").users("/srv/probe")
---@class trunkline.web.Users
---@field data table  The store holding them.
---@field max integer
---@field iterations integer
---@field attempts table  Rate limiter.
local Users = {}

--- Whether an account exists.
---@param name string
---@return boolean exists
function Users:exists(name) end

--- A new account.
--- Fails: invalid, limit, rate_limited, exists
---@param name string  1 to 32 letters, digits, _ or -; case is ignored.
---@param password string  6 to 128 characters.
---@return true? ok
---@return string? code
---@return string? message
function Users:register(name, password) end

--- An id which stays with the account. A new account under an old name gets another.
--- Fails: not_found
---@param name string
---@return string? uid
---@return string? code
---@return string? message
function Users:uid(name) end

---@private
function Users:_removedPath() end

--- Whether an account of this name was removed.
---@param name string
---@return boolean removed
function Users:wasRemoved(name) end

--- True when the password is right.
--- Fails: denied, rate_limited
---@param name string
---@param password string
---@return true? ok
---@return string? code
---@return string? message
function Users:check(name, password) end

--- Deletes an account.
--- Fails: invalid
---@param name string
---@return true? ok
---@return string? code
---@return string? message
function Users:remove(name) end

--- A form.
--- Example: { action = "/vote", submit = "Vote", fields = { { name = "choice" } } }
---@class trunkline.web.FormSpec
---@field action? string  Missing: the same page.
---@field submit? string  Button label. Default "Send".
---@field fields trunkline.web.Field[]

--- One field of a form.
--- Example: { name = "user", label = "Name", required = true, max = 16 }
---@class trunkline.web.Field
---@field name string
---@field label? string  Default: the name.
---@field type? string  `text`, `password`, `textarea`, `select`, `radio`, `checkbox` or another input type. Default "text".
---@field value? string  Starting value. Default "".
---@field options? string[]  For select and radio. Missing otherwise.
---@field checked? boolean  Checkbox start. Default false.
---@field rows? integer  Textarea. Default 3.
---@field required? boolean  Default false.
---@field max? integer  Longest value in bytes. Default 1024.

--- What a handler gets first: one request. Handlers are the entries of a site's `handlers`, the files of its
--- `app/` folder and `_site.lua`, and pages (which see it as `request`). A handler writes on the response, or
--- returns a string which is added to the body, or returns `http.PASS` to leave the request to the page file.
--- Probe: (function() local seen; require("trunkline.http").server({ port = 80, default = { root = "/probe-www", handlers = { ["/"] = function(q, r) seen = q end } } }):process({ method = "GET", target = "/", path = "/", queryString = "", headers = {}, body = "", host = "x", remoteAddress = "10.0.0.2", secure = false, serverName = "x" }); return seen end)()
---@class trunkline.web.Request
---@field method "GET"|"HEAD"|"POST"
---@field target? string  Path and query as sent. Missing when a test calls the server without one.
---@field path string  Without the query, such as "/shop/list".
---@field queryString string  After the "?", or "".
---@field pathInfo string  What follows the application's own path, with a leading "/", or "".
---@field host string  The Host header in lower case, without port.
---@field headers table<string, string>  Names in lower case.
---@field body string  The raw body, or "".
---@field query table<string, string>  The query, decoded.
---@field form table<string, string>  The body of a `application/x-www-form-urlencoded` request, decoded; else empty.
---@field cookies table<string, string>  The Cookie header, by name.
---@field remoteAddress? string  The visitor's address. Missing when a test calls the server without one.
---@field secure? boolean  True over https. Missing when a test calls the server without one.
---@field serverName? string  The name asked for in the https handshake. Missing over plain http.
---@field context? table  The application object of `trunkline.app`. Missing for other handlers.
local Request = {}

--- Renders a page of the site and returns it as HTML.
---@async
---@param name string  A page file, from the site's root.
---@param vars? table  More names the page sees. Default none.
---@return string html
function Request.render(name, vars) end

--- Whether the site has `_layout.lhtml`.
---@return boolean has
function Request.hasLayout() end

--- `body` inside the site's `_layout.lhtml`; without one, under a title and heading.
---@async
---@param title string
---@param body string  HTML.
---@return string html
function Request.wrap(title, body) end

--- What a handler gets second: the answer being built. Status 200, and `Content-Type` is HTML unless set.
--- ```lua norun: a handler is called by the web server
--- return function(request, response)
---   response:setHeader("Content-Type", "text/plain")
---   response:write("The gate is ", request.query.gate or "shut", "\n")
--- end
--- ```
--- Probe: (function() local seen; require("trunkline.http").server({ port = 80, default = { root = "/probe-www", handlers = { ["/"] = function(q, r) seen = r end } } }):process({ method = "GET", target = "/", path = "/", queryString = "", headers = {}, body = "", host = "x", remoteAddress = "10.0.0.2", secure = false, serverName = "x" }); return seen end)()
---@class trunkline.web.Response
---@field status integer  Set it to answer with another status.
---@field headers table<string, string>  By name; prefer `setHeader`.
---@field cookies string[]  The Set-Cookie lines.
---@field secure? boolean  True over https. Missing otherwise.
---@field private parts string[]
local Response = {}

--- Adds to the body. Each value goes through `tostring`; nothing is escaped.
---@param ... any
function Response:write(...) end

--- Replaces the body.
---@param body any
function Response:send(body) end

--- Sets one header. An error when the name or value is not allowed in a header.
---@param name string
---@param value any
function Response:setHeader(name, value) end

--- Sets a cookie. An error for a name other than letters, digits, _ and -, or a value with ; or a line break.
---@param name string
---@param value string
---@param options? trunkline.web.CookieOptions  Default: every field's own default.
function Response:setCookie(name, value, options) end

--- Sends the visitor elsewhere.
---@param url string
---@param status? integer  Default 303.
function Response:redirect(url, status) end

--- For `setCookie`.
---@class trunkline.web.CookieOptions
---@field path? string  Default "/".
---@field maxAge? number  Seconds. Without it the cookie ends with the browser.
---@field httpOnly? boolean  Default false.
---@field secure? boolean  Default: true when the request came over https.

return web
