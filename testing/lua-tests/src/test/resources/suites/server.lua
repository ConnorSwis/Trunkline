-- The request router of the web server, on a real file system, without a network.
local http = require("trunkline.http")

local function put(path, text)
  local h = assert(fs.open(path, "w"))
  h.write(text)
  h.close()
end

put("/www/a/index.html", "<h1>A</h1>")
put("/www/a/sub/index.html", "<h1>Sub</h1>")
put("/www/a/note.txt", "note")
put("/www/a/app/echo.lua", [[return function(req, res)
  res:write("echo ", req.form.msg or req.query.msg or "", " ", req.pathInfo)
end]])
put("/www/a/app/boom.lua", [[return function() error("secret detail") end]])
put("/www/b/index.html", "<h1>B</h1>")
put("/secret.txt", "TOPSECRET")

local lines = {}
local server = http.server({
  sites = { ["a.craft"] = { root = "/www/a" }, ["b.craft"] = { root = "/www/b" } },
  logger = function(line) lines[#lines + 1] = line end,
})

local function ask(method, host, path, query, body)
  return server:process({
    method = method, host = host, path = path, queryString = query or "", body = body or "",
    headers = body and { ["content-type"] = "application/x-www-form-urlencoded" } or {},
  })
end

test("sites are chosen by Host", function()
  eq(ask("GET", "a.craft", "/").body, "<h1>A</h1>")
  eq(ask("GET", "b.craft", "/").body, "<h1>B</h1>")
  eq(ask("GET", "c.craft", "/").status, 404)
end)

test("static files, directory redirect and missing pages", function()
  local r = ask("GET", "a.craft", "/note.txt")
  eq(r.body, "note"); eq(r.headers["Content-Type"], "text/plain; charset=utf-8")
  r = ask("GET", "a.craft", "/sub")
  eq(r.status, 301); eq(r.headers.Location, "/sub/")
  eq(ask("GET", "a.craft", "/sub/").body, "<h1>Sub</h1>")
  eq(ask("GET", "a.craft", "/nothing").status, 404)
  eq(ask("POST", "a.craft", "/note.txt", "", "x=1").status, 405)
end)

test("dynamic handlers get query, form and path information", function()
  eq(ask("GET", "a.craft", "/echo", "msg=hi+there").body, "echo hi there ")
  eq(ask("POST", "a.craft", "/echo", "", "msg=po%26st").body, "echo po&st ")
  eq(ask("GET", "a.craft", "/echo/more/path").body, "echo  /more/path")
end)

test("a failing handler gives 500 without leaking details", function()
  local r = ask("GET", "a.craft", "/boom")
  eq(r.status, 500)
  truthy(not r.body:find("secret detail"), "error text leaked")
  truthy(lines[#lines]:find("secret detail"), "error not logged")
end)

test("traversal and source disclosure are refused", function()
  local attempts = {
    "/../secret.txt", "/%2e%2e/secret.txt", "/..%2f..%2fsecret.txt", "/a/../../secret.txt",
    "/....//secret.txt", "/..\\..\\secret.txt", "/%5c..%5csecret.txt", "/.../secret.txt",
    "/.. /secret.txt", "/%00", "/sub/%2e%2e/%2e%2e/%2e%2e/secret.txt", "/app/echo.lua",
    "/APP/echo.lua", "/%61pp/echo.lua", "/app./echo.lua", "/app%20/echo.lua", "/./app/echo.lua",
    "//app//echo.lua", "/app%3f/echo.lua", "/ap%70/boom.lua", "/*.lua", "/app*", "/%zz",
  }
  for _, path in ipairs(attempts) do
    local r = ask("GET", "a.craft", path)
    truthy(r.status == 400 or r.status == 403 or r.status == 404, path .. " gave " .. r.status)
    truthy(not r.body:find("TOPSECRET") and not r.body:find("return function"), path .. " leaked")
  end
end)

test("LUA-7: application source of a nested site is not served by the outer site", function()
  put("/nest/index.html", "outer")
  put("/nest/inner/index.html", "inner")
  put("/nest/inner/app/admin.lua", "local SECRET = 'db-password-123'\nreturn function() end")
  put("/nest/inner/App2.txt", "not an application")
  local nested = http.server({
    sites = { ["in.craft"] = { root = "/nest/inner" } }, default = { root = "/nest" },
  })
  local function get(path)
    return nested:process({ method = "GET", path = path, queryString = "", body = "", headers = {} })
  end
  for _, path in ipairs({ "/inner/app/admin.lua", "/inner/APP/admin.lua", "/inner/app/", "/inner/app" }) do
    local r = get(path)
    truthy(r.status == 404 or r.status == 403, path .. " gave " .. r.status)
    truthy(not r.body:find("db-password", 1, true), path .. " leaked")
  end
  eq(get("/inner/").body, "inner")
  eq(get("/inner/App2.txt").body, "not an application")
end)
