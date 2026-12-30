-- Web server helpers without a network: limits, error pages, logs, sessions, users, forms and cookies.
local http = require("trunkline.http")
local web = require("trunkline.web")
local limit = require("trunkline.limit")

local function put(path, text)
  local h = assert(fs.open(path, "w"))
  h.write(text)
  h.close()
end

local function read(path)
  if not fs.exists(path) then return "" end
  local h = assert(fs.open(path, "r"))
  local text = h.readAll()
  h.close()
  return text
end

put("/www/a/index.html", "<h1>A</h1>")
put("/www/a/errors/404.html", "<h1>Lost</h1>")
put("/www/a/oops.html", "<h1>Broken</h1>")
put("/www/a/app/boom.lua", [[return function() error("x") end]])
put("/www/a/app/gone.lua", [[return function(q, r) r.status = 404 r:write("own page") end]])
put("/www/a/app/count.lua", [[
local web = require("trunkline.web")
return function(request, response)
  local session = web.sessions({ name = "s" }):get(request, response)
  session.data.n = (session.data.n or 0) + 1
  return tostring(session.data.n)
end]])
put("/www/a/app/peek.lua", [[
local web = require("trunkline.web")
return function(request, response)
  return tostring(web.sessions({ name = "s" }):get(request, response).data.n)
end]])
put("/www/b/index.html", "<h1>B</h1>")

local shared = {}
local server = http.server({
  sites = {
    ["a.craft"] = { root = "/www/a", log = "/srv/webd/a.log", errors = { [500] = "oops.html" } },
    ["b.craft"] = { root = "/www/b" },
  },
  logger = function(line) shared[#shared + 1] = line end,
})

local function ask(host, path, cookie)
  return server:process({ method = "GET", host = host, path = path, queryString = "", body = "",
    headers = cookie and { cookie = cookie } or {} })
end

test("error pages come from the site, by folder or by configuration", function()
  local r = ask("a.craft", "/nothing")
  eq(r.status, 404); eq(r.body, "<h1>Lost</h1>")
  r = ask("a.craft", "/boom")
  eq(r.status, 500); eq(r.body, "<h1>Broken</h1>")
  eq(ask("a.craft", "/gone").body, "own page")
  truthy(ask("b.craft", "/nothing").body:find("404 Not Found", 1, true))
end)

test("each site can have its own log", function()
  ask("a.craft", "/boom")
  truthy(read("/srv/webd/a.log"):find("error in /boom", 1, true), "site log")
  eq(#shared, 0, "nothing for site a in the shared log")
  server:logFor("b.craft")("for b")
  eq(shared[1], "for b")
end)

test("sessions persist per visitor and are shared by a site's applications", function()
  local first = ask("a.craft", "/count")
  eq(first.body, "1")
  truthy(first.cookies[1]:find("HttpOnly", 1, true))
  local cookie = first.cookies[1]:match("^[^;]+")
  eq(ask("a.craft", "/count", cookie).body, "2")
  eq(ask("a.craft", "/peek", cookie).body, "2")
  eq(ask("a.craft", "/count").body, "1")
  eq(ask("a.craft", "/count", "s=" .. ("0"):rep(32)).body, "1", "a forged id starts again")
end)

test("sessions expire and are bounded", function()
  local store = web.sessions({ name = "short", ttl = 10, max = 2 })
  local now = 0
  store.clock = function() return now end
  local response = { setCookie = function() end }
  local a = store:get({ cookies = {} }, response)
  eq(store:get({ cookies = { short = a.id } }, response), a)
  now = 11
  truthy(store:get({ cookies = { short = a.id } }, response) ~= a)
  store:get({ cookies = {} }, response); store:get({ cookies = {} }, response)
  eq(store.count, 2)
end)

test("users register, sign in and are slowed after wrong passwords", function()
  local users = web.users("/srv/users", { iterations = 100, attempts = 3 })
  eq(users:register("steve", "diamond1"), true)
  local ok, code = users:register("Steve", "another1")
  eq(ok, nil); eq(code, "exists")
  eq(select(2, users:register("x/../y", "diamond1")), "invalid")
  eq(select(2, users:register("alex", "short")), "invalid")
  truthy(not read("/srv/users/steve"):find("diamond1", 1, true), "password stored in clear")
  eq(users:check("steve", "diamond1"), true)
  eq(select(2, users:check("steve", "wrong")), "denied")
  eq(select(2, users:check("steve", "wrong")), "denied")
  eq(select(2, users:check("steve", "diamond1")), "rate_limited")
end)

test("forms are built, escaped and validated", function()
  local spec = { fields = {
    { name = "title", required = true, max = 10 },
    { name = "text", type = "textarea" },
    { name = "kind", type = "select", options = { "a", "b" } },
    { name = "size", type = "radio", options = { "s", "l" } },
    { name = "agree", type = "checkbox" },
  } }
  local page = web.form(spec, "tok", { title = '<"x>', kind = "b" }, { title = "Bad" })
  truthy(page:find("&lt;&quot;x&gt;", 1, true))
  truthy(page:find('name="_token" value="tok"', 1, true))
  truthy(page:find("<option selected>b", 1, true))
  local values, errors = web.validate(spec, { title = "  ", kind = "z" })
  eq(values, nil); truthy(errors.title); truthy(errors.kind)
  values = truthy(web.validate(spec, { title = " hi ", kind = "a", size = "l", text = "1\n2" }))
  eq(values.title, "hi"); eq(values.text, "1\n2")
  truthy(web.checkToken({ token = "abc" }, { form = { _token = "abc" } }))
  truthy(not web.checkToken({ token = "abc" }, { form = { _token = "abd" } }))
  truthy(not web.checkToken({ token = "abc" }, { form = {} }))
end)

test("request limits refill with time and stay bounded", function()
  local bucket = limit.new(2, 10, 3)
  local now = 0
  bucket.clock = function() return now end
  truthy(bucket:take("a")); truthy(bucket:take("a"))
  local ok, wait = bucket:take("a")
  eq(ok, false); eq(wait, 5)
  truthy(bucket:take("b"))
  now = 5
  truthy(bucket:take("a"))
  truthy(bucket:take("c")); eq(bucket:take("d"), false)
  eq(bucket.count, 3)
  now = 30
  truthy(bucket:take("d")); eq(bucket.count, 1)
end)

test("only cookies with a lifetime are saved", function()
  local jar = http.cookieJar()
  jar:store("a.craft", { "keep=1; Max-Age=60", "session=2" })
  local saved = jar:export()
  eq(#saved, 1); eq(saved[1].name, "keep")
  local other = http.cookieJar()
  other:import(saved)
  eq(other:header("a.craft", "/"), "keep=1")
  eq(other:header("b.craft", "/"), nil)
  other:import("damaged"); other:import({ 1, { host = 2 } })
  eq(other:header("a.craft", "/"), "keep=1")
  other:clear()
  eq(other:header("a.craft", "/"), nil)
end)
