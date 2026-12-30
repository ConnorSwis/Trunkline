---@meta trunkline.app
--- On: computer
---
--- The skeleton of a web application: routes, sign-in, roles, forms, messages, pages of lists and JSON.
--- Use it from `app/_site.lua` and return `app:handler()`.
---
--- Built-in pages: `/signin`, `/signout` (POST), `/join` where `signup` is on, and `/signin/go`, `/signin/return`
--- where `signInWith` is set. A route of yours with the same path wins. Every POST must carry the session's token
--- (`c:token()` or `c:formHtml`), except hooks and the phone's calls to `/.trunkline/confirm/`.
--- An installable app (the manifest and notices) is described in `trunkline.notify`.

--- Make an application.
--- A whole site: a public list and a form which needs a sign-in. In a site the last line is
--- `return app:handler()`.
--- ```lua
--- local app = require("trunkline.app").new({ name = "wheat", signup = true })
--- app:get("/", function(c) c:page("Wheat", "<p>Ripe: " .. #c.db:table("ripe"):find({}) .. "</p>") end)
--- app:post("/ripe", "user", function(c)
---   c.db:table("ripe"):insert({ by = c.user.name })
---   c:flash("Noted.")
---   c:redirect("/")
--- end)
--- local server = require("trunkline.http").server({ default = { root = "/w", handlers = { ["/"] = app:handler() } } })
--- local answer = server:process({ method = "GET", path = "/", queryString = "", headers = {}, body = "", host = "wheat.mc" })
--- print(answer.status, answer.body)
--- ```
---@class trunkline.app
local app = {}

--- A new application. Its data (settings, database, accounts) is in `data`.
--- ```lua
--- local app = require("trunkline.app").new({ name = "maze" })
--- app:get("/scores/:level", function(c) c:json({ level = c.params.level }) end)
--- print(app.data)
--- ```
---@param options? trunkline.app.Options  Default: every field's own default.
---@return trunkline.App app
function app.new(options) end

--- For `app.new`. `<data>/config` (a textutils table) may hold `members`, `signup` and `signInWith`.
---@class trunkline.app.Options
---@field name? string  Name of the data folder and cookie. Default "site".
---@field data? string  Folder. Default `/srv/sites/<name>`.
---@field users? string  Account folder. Default `<data>/users`.
---@field cookie? string  Session cookie name. Default `s_<name>`.
---@field signup? boolean  Visitors may open accounts. Default false.
---@field members? table|boolean  The domain's members: false switches them off, or an object with `check(name, password, address)` and `active(name)`. Default: the members server of this computer or the one `webd members join` named.
---@field signInWith? string  Members host of another domain, such as `members.acme.craft`. Default none.

--- The application: routes and roles.
--- Probe: require("trunkline.app").new({ name = "probe" })
---@class trunkline.App
---@field name string
---@field data string  Its folder.
---@field config table  `<data>/config`, or empty.
---@field db trunkline.db.Database  See `trunkline.db`.
---@field users trunkline.web.Users
---@field signup boolean
---@field members? table  Missing when there are no members.
---@field signInWith? string  Missing unless set.
---@field sessions trunkline.web.Sessions
---@field private roles table
---@field private signups table
---@field private verify function
---@field private routes table
---@field private hooks table
---@field private confirms? table  Missing until confirm().
local App = {}

--- A route for GET. A part such as `:id` of the path is put in `c.params`. With `role`, a visitor who is not
--- signed in is sent to `/signin`, one without the role gets 403. "user" means anybody signed in.
--- The function writes with the Context, or returns a string which is added to the body.
--- ```lua
--- local app = require("trunkline.app").new({ name = "station" })
--- app:get("/train/:line", function(c) return "Line " .. c.params.line end)
--- app:get("/desk", "staff", function(c) return "Timetable" end)
--- ```
---@param pattern string
---@param role? string|fun(c: trunkline.app.Context): any?  Without it anybody may; the function may come here.
---@param work? fun(c: trunkline.app.Context): any?  Omitted when the function is the second argument.
---@return trunkline.App app
function App:get(pattern, role, work) end

--- A route for POST, as `get`. The form's token has been checked.
--- ```lua
--- local app = require("trunkline.app").new({ name = "door" })
--- app:post("/open", "owner", function(c) redstone.setOutput("back", true) end)
--- ```
---@param pattern string
---@param role? string|fun(c: trunkline.app.Context): any?  Without it anybody may; the function may come here.
---@param work? fun(c: trunkline.app.Context): any?  Omitted when the function is the second argument.
---@return trunkline.App app
function App:post(pattern, role, work) end

--- Receives events which other computers send with `trunkline.hooks`, signed with this key.
--- ```lua
--- local app = require("trunkline.app").new({ name = "alarm" })
--- app:hook("/in", ("ab"):rep(32), function(event) print(event.type) end)
--- ```
---@param path string
---@param key string
---@param work fun(event: table)
---@return trunkline.App app
function App:hook(path, key, work) end

--- This application's `trunkline.confirm` object, kept in its data folder. The app answers the phone's calls.
--- ```lua
--- local app = require("trunkline.app").new({ name = "vault" })
--- app:post("/open", function(c)
---   local id, link = app:confirm():ask("Open the vault?", { next = "/done" })
---   c:page("Confirm", '<a href="' .. link .. '">Confirm</a>')
--- end)
--- ```
---@return trunkline.confirm.Store confirms
function App:confirm() end

--- What `app/_site.lua` returns: a handler for `http.server`.
---@return fun(request: trunkline.web.Request, response: trunkline.web.Response) handler
function App:handler() end

--- Gives or takes a role (a word of letters, digits, _ and -). "owner" may do everything. A role given to a name
--- nobody has yet goes to the first one who takes it. `busy`: who has the name cannot be told just now.
--- Fails: invalid, busy, limit, data_unreadable
--- ```lua
--- local app = require("trunkline.app").new({ name = "club" })
--- app:setRole("ada", "staff")
--- app:setRole("ada", "staff", false) -- take it again
--- ```
---@param name string
---@param role string
---@param on? boolean  Default true.
---@return true|integer? ok  True, or the id of the new row.
---@return string? code
---@return string? message
function App:setRole(name, role, on) end

--- The roles of whoever has this name now, as a set.
--- ```lua
--- local app = require("trunkline.app").new({ name = "zoo" })
--- app:setRole("ada", "keeper")
--- print(app:rolesOf("ada").keeper)
--- ```
---@param name string
---@return table<string, boolean> roles
function App:rolesOf(name) end

--- The uid of whoever has this name now: an account of this site first, then a member. nil when nobody does or it
--- cannot be told.
---@param name string
---@return string? uid
function App:uidOf(name) end

---@private
function App:_row(name) end

---@private
function App:_bind(row, uid) end

---@private
function App:_roles(name, uid) end

---@private
function App:_user(session, request) end

---@private
function App:_signInPage(c, message) end

---@private
function App:_builtin(c) end

---@private
function App:_route(method, pattern, role, work) end

---@private
function App:_match(method, path) end

---@private
function App:_dispatch(request, response) end

--- What a route's function gets as `c`; pages see it too.
--- No probe: it is made for one request.
---@class trunkline.app.Context
---@field app trunkline.App
---@field request trunkline.web.Request
---@field response trunkline.web.Response
---@field query table<string, string>
---@field form table<string, string>
---@field params table<string, string>  The `:name` parts of the route.
---@field db trunkline.db.Database
---@field config table
---@field user? trunkline.app.User  Missing when nobody is signed in.
---@field errors? table  What `check` refused. Missing until then.
local Context = {}

--- The visitor's session (`trunkline.web`), made if there is none.
---@return trunkline.web.Session session
function Context:session() end

--- The hidden field which every form that posts needs.
---@return string html
function Context:token() end

--- HTML of a small form which posts: one button, for what needs no box to type in. It carries the form's token and
--- `fields` as hidden values, which the route reads in `c.form`. Path, label, names and values are escaped, so give
--- them as they are.
--- ```lua
--- local app = require("trunkline.app").new({ name = "gate" })
--- app:get("/", function(c) c:page("Gate", c:button("/open", "Open", { side = "back" })) end)
--- app:post("/open", function(c) redstone.setOutput(c.form.side, true) end)
--- ```
---@param path string  Where it posts to.
---@param label string  What the button says.
---@param fields? table<string, string|number>  Sent along unseen. Without it, only the token goes.
---@return string html
function Context:button(path, label, fields) end

--- A message for the next page the visitor sees; at most 4 wait.
---@param message any
function Context:flash(message) end

--- The waiting messages as HTML, and forgets them.
---@return string html
function Context:messages() end

--- Whether somebody is signed in, holds this role, or is owner. "user" or nil means anybody signed in.
---@param role? string  Default: anybody signed in.
---@return boolean is
function Context:is(role) end

--- Sends the visitor elsewhere.
---@param url string
---@param status? integer  Default 303.
function Context:redirect(url, status) end

--- The full address of a path of this site.
---@param path string
---@return string url
function Context:url(path) end

--- Writes a template of the site. The page sees `c` and the values given.
---@async
---@param page string
---@param vars? table  Default none.
function Context:render(page, vars) end

--- Writes HTML of your own inside the site's layout.
---@async
---@param title string
---@param ... string  HTML.
function Context:page(title, ...) end

--- A 404 page.
---@async
function Context:notFound() end

--- Answers with JSON.
---@param value any
---@param status? integer  Default 200.
function Context:json(value, status) end

--- The values of a form which passed its checks, or nil; `self.errors` then says why.
---@param spec trunkline.web.FormSpec
---@return table? values
function Context:check(spec) end

--- HTML of a form, with its token, refilled and with the errors of `check`.
---@param spec trunkline.web.FormSpec
---@return string html
function Context:formHtml(spec) end

--- One screenful of a list: the items of the page asked for with `?page=`.
---@param list any[]
---@param size? integer  Items on a page. Default 5.
---@return any[] items
---@return trunkline.app.Pages pages
function Context:paginate(list, size) end

--- Signs in with a name and password: an account of this site first, then a member of the domain. A member's
--- password is taken over https only.
--- Fails: denied, rate_limited, insecure, unreachable
---@async
---@param name string
---@param password string
---@return true? ok
---@return string? code
---@return string? message
function Context:signIn(name, password) end

--- Makes an account of this site and signs in. Only where `signup` is on; 5 an hour for one address.
--- Fails: denied, rate_limited, exists, invalid, limit
---@async
---@param name string
---@param password string
---@return true? ok
---@return string? code
---@return string? message
function Context:register(name, password) end

--- Ends the session.
function Context:signOut() end

---@private
function Context:_enter(user) end

--- Who is signed in.
--- Example: { name = "ada", uid = "u1", display = "Ada", roles = { user = true }, via = "local" }
---@class trunkline.app.User
---@field name string  For another domain's account, `name@domain`.
---@field uid? string  Missing when it is not known.
---@field display string
---@field roles table<string, boolean>
---@field via "local"|"members"|"remote"

--- What `paginate` says about the page.
--- Example: { page = 1, pages = 3, links = "" }
---@class trunkline.app.Pages
---@field page integer
---@field pages integer
---@field links string  HTML for Previous and Next; "" for one page.

return app
