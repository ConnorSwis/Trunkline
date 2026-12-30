-- Content: drafts, releases, rollback, access by code, preview, handoff and its web side.
local content = require("trunkline.content")
local http = require("trunkline.http")
local store = require("trunkline.store")

local function has(text, part)
  if not text:find(part, 1, true) then error("no " .. part .. " in: " .. text, 2) end
end

local function fresh(name, options)
  fs.delete("/content/" .. name)
  return assert(content.open("/content/" .. name, options))
end

test("only pages, text and pictures can be written, within the limits", function()
  local held = fresh("a", { quota = 100000 })
  for _, path in ipairs({ "a.lua", "a.lhtml", "app/a.html", ".hidden.txt", "../a.txt", "a/b/c.html", "A.html", "" }) do
    local ok, code = held:put(path, "x")
    eq(ok, nil, path)
    eq(code, "invalid", path)
  end
  truthy(held:put("index.html", "<title>One</title>"))
  truthy(held:put("pics/logo.nfp", "0"))
  eq(select(2, held:put("big.txt", string.rep("x", content.MAX_FILE + 1))), "limit")
  truthy(held:put("big.txt", string.rep("x", 60000)))
  eq(select(2, held:put("more.txt", string.rep("y", 60000))), "quota")
  eq(held:read("more.txt"), nil)
  truthy(held:delete("big.txt"))
  truthy(held:put("more.txt", string.rep("y", 60000)))
  eq(select(2, held:delete("big.txt")), "not_found")
end)

test("a release is what was published; rollback brings an old one back; old ones are dropped", function()
  local held = fresh("b", { releases = 3 })
  eq(select(2, held:publish()), "invalid")
  for i = 1, 5 do
    truthy(held:put("index.html", "version " .. i))
    eq(held:publish("v" .. i), i)
  end
  local releases = held:releases()
  eq(#releases, 3)
  eq(releases[1].n, 3)
  eq(releases[3].live, true)
  eq(select(2, held:rollback(1)), "not_found")
  truthy(held:rollback(3))
  eq(held:serve("").body, "version 3")
  eq(held:read("index.html"), "version 5", "the draft is left alone")
  eq(held:read("index.html", 4), "version 4")
  -- Blobs nothing names are gone.
  eq(#fs.list("/content/b/blobs"), 3)
  eq(#fs.list("/content/b/rel"), 3)
end)

test("a damaged or newer state is refused and not overwritten", function()
  local held = fresh("c")
  truthy(held:put("a.txt", "x"))
  local handle = fs.open("/content/c/state", "w")
  handle.write("{ v = 2, next = 1, releases = {}, draft = {}, grants = {} }")
  handle.close()
  eq(select(2, held:put("b.txt", "y")), "invalid")
  eq(select(2, content.open("/content/c")), "invalid")
  has(store.read("/content/c/state"), "v = 2")
end)

test("a code works once and gives its role; revoke ends it; handoff ends the others", function()
  local held = fresh("d")
  local secret, id = held:grant("editor", "ann")
  eq(#secret, 10)
  eq(held:grants()[1].waiting, true)
  local token, got, role = held:redeem(secret:lower())
  eq(got, id)
  eq(role, "editor")
  eq(held:role(token), "editor")
  eq(select(2, held:redeem(secret)), "denied")
  eq(store.read("/content/d/state"):find(token, 1, true), nil, "only the hash of a token is kept")
  local second = held:grant("viewer", "bob")
  local bob, bobId = held:redeem(second)
  eq(select(2, held:handoff("nothing")), "not_found")
  truthy(held:handoff(id))
  eq(held:role(token), "owner")
  eq(select(2, held:role(bob)), "denied")
  eq(select(2, held:revoke(bobId)), "not_found")
  truthy(held:revoke(id))
  eq(select(2, held:role(token)), "denied")
  eq(select(2, held:grant("boss")), "invalid")
end)

local function server(name)
  fs.delete("/www/" .. name)
  fs.makeDir("/www/" .. name)
  local handle = fs.open("/www/" .. name .. "/index.html", "w")
  handle.write("from the folder")
  handle.close()
  fresh(name)
  local made = http.server({ default = { root = "/www/" .. name, secure = true, host = "a.craft",
    content = "/content/" .. name }, rate = false })
  return made, assert(content.open("/content/" .. name, { host = "a.craft" }))
end

local function request(made, path, options)
  options = options or {}
  local query
  path, query = path:match("^([^?]*)%??(.*)$")
  local headers = { cookie = options.cookie }
  if options.body then headers["content-type"] = "application/x-www-form-urlencoded" end
  return made:process({ method = options.body and "POST" or "GET", host = options.host or "a.craft", path = path,
    queryString = query, body = options.body and http.buildQuery(options.body) or "", headers = headers,
    remoteAddress = "10.0.0.7", secure = options.secure ~= false })
end

test("visitors get the live release before the folder, and never the draft", function()
  local made, held = server("e")
  eq(request(made, "/").body, "from the folder")
  truthy(held:put("index.html", "released"))
  eq(request(made, "/").body, "from the folder")
  truthy(held:publish())
  eq(request(made, "/").body, "released")
  truthy(held:put("index.html", "draft"))
  eq(request(made, "/").body, "released")
end)

test("a preview link shows the draft once, to the one who opened it", function()
  local made, held = server("f")
  truthy(held:put("index.html", "released"))
  truthy(held:publish())
  truthy(held:put("index.html", "draft"))
  local key = held:preview()
  local r = request(made, "/.trunkline/preview?k=" .. key)
  eq(r.status, 303)
  local cookie = r.cookies[1]:match("^[^;]+")
  eq(request(made, "/", { cookie = cookie }).body, "draft")
  eq(request(made, "/").body, "released")
  eq(request(made, "/.trunkline/preview?k=" .. key).status, 403)
end)

test("the content API does what the role allows and nothing over plain http", function()
  local made, held = server("g")
  local function api(fields, secure)
    return request(made, "/.trunkline/content", { body = fields, secure = secure })
  end
  local editorCode = held:grant("editor", "ann")
  local r = api({ action = "redeem", code = editorCode })
  eq(r.status, 200, r.body)
  local token = r.body:match("%x+")
  eq(api({ action = "put", token = token, path = "index.html", data = "hello" }).status, 200)
  eq(api({ action = "put", token = token, path = "x.lua", data = "x" }).status, 400)
  eq(api({ action = "publish", token = token }).status, 403)
  eq(api({ action = "list", token = token }).body, "index.html 5\n")
  eq(api({ action = "list", token = string.rep("0", 64) }).status, 403)
  eq(api({ action = "list", token = token }, false).status ~= 200, true)
  local owner = held:redeem(held:grant("owner", "me"))
  eq(api({ action = "publish", token = owner }).body, "1\n")
  eq(request(made, "/").body, "hello")
end)

test("the editor asks for a code and refuses a form without its token", function()
  local made, held = server("h")
  has(request(made, "/.trunkline/content").body, 'name="code"')
  local r = request(made, "/.trunkline/content", { body = { action = "signin", code = held:grant("publisher", "p") } })
  eq(r.status, 303, r.body)
  local cookie = r.cookies[1]:match("^[^;]+")
  local page = request(made, "/.trunkline/content", { cookie = cookie }).body
  has(page, "You are publisher")
  local csrf = page:match('name="_token" value="(%x+)"')
  request(made, "/.trunkline/content", { cookie = cookie, body = { action = "save", path = "a.txt", data = "1" } })
  eq(held:read("a.txt"), nil)
  request(made, "/.trunkline/content",
    { cookie = cookie, body = { action = "save", path = "a.txt", data = "1", _token = csrf } })
  eq(held:read("a.txt"), "1")
  request(made, "/.trunkline/content",
    { cookie = cookie, body = { action = "grant", role = "owner", _token = csrf } })
  eq(#held:grants(), 1, "a publisher cannot give access")
end)

test("a request for a name the server has no certificate for is misdirected", function()
  local made = server("i")
  eq(request(made, "/", { host = "other.craft" }).status, 421)
  eq(request(made, "/").status, 200)
end)
