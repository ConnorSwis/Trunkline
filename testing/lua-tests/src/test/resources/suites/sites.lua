-- Sites: pages with Lua, the kit around them, tables, payments, events and every template.
local http = require("trunkline.http")
local lhtml = require("trunkline.lhtml")
local db = require("trunkline.db")
local pay = require("biz.pay")
local hooks = require("trunkline.hooks")
local store = require("trunkline.store")

local function put(path, text)
  assert(store.writeAtomic(path, text))
end

local function request(server, path, options)
  options = options or {}
  local query
  path, query = path:match("^([^?]*)%??(.*)$")
  local headers = { cookie = options.cookie }
  if options.body then headers["content-type"] = "application/x-www-form-urlencoded" end
  return server:process({ method = options.method or (options.body and "POST" or "GET"), host = "a.craft",
    path = path, queryString = query, body = options.body or "", headers = headers,
    remoteAddress = options.from or "10.0.0.9", secure = options.secure })
end

local function has(text, part)
  if not text:find(part, 1, true) then error("no " .. part .. " in: " .. text, 2) end
end

local function hasNot(text, part)
  if text:find(part, 1, true) then error("found " .. part .. " in: " .. text, 2) end
end

---------------------------------------------------------------------------- pages
put("/www/p/index.lhtml", [[<?lua layout("_layout.lhtml") title = "Front" ?>
<p><?= query.name ?></p><p><?raw "<i>raw</i>" ?></p>
<?lua for i = 1, 2 do -- a comment ?>
<?= i ?>;
<?lua end ?>
<?lua include("parts/_hello.lhtml", { who = "<you>" }) ?>
<?= "a ?> inside a string" ?>]])
put("/www/p/_layout.lhtml", "<title><?= title ?></title><body><?raw content ?></body>")
put("/www/p/parts/_hello.lhtml", "hello <?= who ?>")
put("/www/p/broken.lhtml", "line one\nline two\n<?lua error('secret detail') ?>")
put("/www/p/outside.lhtml", "<?lua include('../../secret.lhtml') ?>")
put("/secret.lhtml", "TOPSECRET")
put("/www/p/sub/index.lhtml", "sub page")

local server = http.server({ default = { root = "/www/p" }, rate = false })

test("a page runs on the server, escapes values and wraps itself in a layout", function()
  local r = request(server, "/?name=%3Cscript%3E%3C%3Flua+x+%3F%3E")
  eq(r.status, 200)
  has(r.body, "<title>Front</title><body>")
  has(r.body, "&lt;script&gt;&lt;?lua x ?&gt;")
  has(r.body, "<i>raw</i>")
  has(r.body, "1;")
  has(r.body, "hello &lt;you&gt;")
  has(r.body, "a ?&gt; inside a string")
  eq(request(server, "/index").body:find("Front") ~= nil, true)
  eq(request(server, "/sub").status, 301)
  eq(request(server, "/sub/").body, "sub page")
end)

test("page source, parts and files outside the site are never served", function()
  for _, path in ipairs({ "/_layout", "/_layout.lhtml", "/parts/_hello", "/index.LHTML/", "/.dev",
    "/%2e%2e/secret" }) do
    local r = request(server, path)
    truthy(r.status >= 400, path .. " " .. r.status)
    hasNot(r.body, "<?")
  end
  hasNot(request(server, "/index.lhtml").body, "<?lua")
  hasNot(request(server, "/INDEX.LHTML").body, "<?lua")
  local r = request(server, "/outside")
  eq(r.status, 500)
  hasNot(r.body, "TOPSECRET")
end)

test("a visitor sees a plain error; the owner of a site in development sees file and line", function()
  local r = request(server, "/broken")
  eq(r.status, 500)
  hasNot(r.body, "secret detail")
  hasNot(r.body, "broken.lhtml")
  put("/www/p/.dev", "abcdef0123456789\n")
  r = request(server, "/broken")
  hasNot(r.body, "secret detail")
  r = request(server, "/broken?dev=abcdef0123456789")
  has(r.body, "broken.lhtml:3:")
  local cookie = r.cookies
  eq(cookie, nil)
  has(request(server, "/broken", { cookie = "trunkline_dev=abcdef0123456789" }).body, "secret detail")
  hasNot(request(server, "/broken", { cookie = "trunkline_dev=ffff" }).body, "secret detail")
  truthy(request(server, "/?dev=abcdef0123456789").cookies[1]:find("trunkline_dev=", 1, true))
  fs.delete("/www/p/.dev")
end)

test("changed pages show at once, changed applications in development mode", function()
  put("/www/p/app/hi.lua", "return function() return 'one' end")
  put("/www/p/fresh.lhtml", "first")
  local own = http.server({ default = { root = "/www/p" }, rate = false })
  eq(request(own, "/hi").body, "one")
  eq(request(own, "/fresh").body, "first")
  put("/www/p/fresh.lhtml", "second, longer")
  put("/www/p/app/hi.lua", "return function() return 'two, longer' end")
  eq(request(own, "/fresh").body, "second, longer")
  eq(request(own, "/hi").body, "one")
  put("/www/p/.dev", "aa\n")
  eq(request(own, "/hi").body, "two, longer")
  fs.delete("/www/p/.dev")
  fs.delete("/www/p/app")
end)

test("check names the file and the line of a mistake", function()
  put("/www/c/bad.lhtml", "ok\n<?lua for ?>\n")
  put("/www/c/open.lhtml", "\n\n<?= 1 ")
  put("/www/c/good.lhtml", "<?xml is text ?>")
  local problems, count = lhtml.check("/www/c")
  eq(count, 3)
  eq(#problems, 2)
  local all = table.concat(problems, " ")
  has(all, "bad.lhtml")
  has(all, ":2:")
  has(all, "open.lhtml:3:")
end)

---------------------------------------------------------------------------- tables
test("tables keep rows, use indexes, and keep their limits", function()
  local database = db.open("/srv/t")
  local people = database:table("people", { index = { "town" }, max = 3 })
  local a = people:insert({ name = "Ann", town = "x" })
  local b = people:insert({ name = "Bo", town = "y" })
  eq(people:get(a).name, "Ann")
  eq(#people:find({ town = "y" }), 1)
  people:update(b, { town = "x", name = db.NONE })
  eq(people:count({ town = "x" }), 2)
  eq(people:count({ town = "y" }), 0)
  eq(people:get(b).name, nil)
  eq(people:find(nil, { desc = true, limit = 1 })[1].id, b)
  truthy(people:insert({ name = "Cy" }))
  local none, code = people:insert({ name = "Di" })
  eq(none, nil)
  eq(code, "limit")
  none, code = people:insert({ f = print })
  eq(code, "invalid")
  eq(people:delete(a), true)
  eq(db.open("/srv/t"):table("people"):count(), 2)
end)

test("a table survives a crash in the middle of a write, and damage is not overwritten", function()
  local rows = db.open("/srv/u"):table("rows")
  rows:insert({ v = 1 })
  -- As left by a computer which stopped between the two moves of a replace.
  fs.move("/srv/u/rows", "/srv/u/.rows.bak")
  put("/srv/u/.rows.tmp", "{ half")
  eq(db.open("/srv/u"):table("rows"):count(), 1)
  local h = fs.open("/srv/u/rows", "w")
  h.write("{ broken")
  h.close()
  local again = db.open("/srv/u"):table("rows")
  local none, code = again:insert({ v = 2 })
  eq(none, nil)
  eq(code, "invalid")
  eq(store.read("/srv/u/rows"), "{ broken")
end)

---------------------------------------------------------------------------- buttons
test("a button posts the token and escapes its path, label and hidden values", function()
  local app = require("trunkline.app").new({ name = "buttons" })
  app:get("/", function(c)
    return c:button('/x?a="1"&b=<2>', [[Say "it's" <b>]], { z = 7, ['q"<'] = '"><script>' })
      .. c:button("/plain", "Plain")
  end)
  local made = http.server({ default = { root = "/www/none", handlers = { ["/"] = app:handler() } }, rate = false })
  local body = request(made, "/").body
  has(body, '<form method="post" action="/x?a=&quot;1&quot;&amp;b=&lt;2&gt;"><input type="hidden" name="_token" value="')
  has(body, '<input type="hidden" name="q&quot;&lt;" value="&quot;&gt;&lt;script&gt;">'
    .. '<input type="hidden" name="z" value="7">')
  has(body, '<input type="submit" value="Say &quot;it&#39;s&quot; &lt;b&gt;"></form>')
  hasNot(body, "<script>")
  has(body, '<form method="post" action="/plain"><input type="hidden" name="_token"')
end)

---------------------------------------------------------------------------- payments
test("an order is paid only by the bank's receipt for it, and handed over once", function()
  local receipts, issuer = {}, "bank.craft"
  local shop = pay.new({ bank = "bank.craft", account = "shop", data = "/srv/paytest",
    fetch = function(url)
      local ref = url:match("order=(%x+)")
      return receipts[ref] and { status = 200, body = ref } or { status = 404 }
    end,
    verify = function(body, purpose) return purpose == "receipt" and receipts[body] or nil, issuer end })
  local none, code = shop:request(5, { back = "http://shop.craft/paid" })
  eq(code, "invalid")
  eq(shop:request(1.5, { back = "https://shop.craft/paid" }), nil)
  local order = shop:request(5, { back = "https://shop.craft/paid", buyer = "me" })
  has(order.url, "https://bank.craft/pay?")
  has(order.url, "amount=5")
  eq(#order.ref, 32)
  eq(shop:claim(order.ref), nil)
  receipts[order.ref] = { order = order.ref, to = "shop", amount = 1 }
  eq(shop:check(order.ref).state, "new")
  receipts[order.ref] = { order = order.ref, to = "thief", amount = 5 }
  eq(shop:check(order.ref).state, "new")
  receipts[order.ref] = { order = order.ref, to = "shop", amount = 5 }
  issuer = "evil.craft"
  eq(shop:check(order.ref).state, "new")
  issuer = "bank.craft"
  eq(shop:claim(order.ref).amount, 5)
  eq(shop:claim(order.ref), nil)
  for _ = 1, pay.PER_BUYER do truthy(shop:request(1, { back = "https://shop.craft/paid", buyer = "x" })) end
  none, code = shop:request(1, { back = "https://shop.craft/paid", buyer = "x" })
  eq(code, "limit")
end)

---------------------------------------------------------------------------- events
test("events are signed, arrive once, are repeated and then given up", function()
  hooks.CONFIG, hooks.DIR = "/etc/hooks-test.cfg", "/srv/hooks-test"
  local key = hooks.key()
  local got = {}
  local receiver = hooks.receiver(key, function(event) got[#got + 1] = event end)
  put("/www/h/app/event.lua", "return function() end")
  local box = http.server({ default = { root = "/www/h", handlers = { ["/event"] = receiver } }, rate = false })
  assert(hooks.subscribe("http://other.craft/event", key, { "order" }))
  eq(hooks.emit("bad event"), nil)
  truthy(hooks.emit("mail", {}))
  truthy(hooks.emit("order", { item = "cake" }))
  local down = true
  local last
  local function post(_, body, headers)
    if down then return nil end
    local lower = {}
    for k, v in pairs(headers) do lower[k:lower()] = v end
    last = { method = "POST", host = "a.craft", path = "/event", queryString = "", body = body, headers = lower }
    return box:process(last)
  end
  local sent, waiting = hooks.deliver(post)
  eq(sent, 0)
  eq(waiting, 1)
  down = false
  eq(hooks.deliver(post), 0) -- not yet: it backs off
  local real = os.epoch
  os.epoch = function(kind) return real(kind) + 10000 end
  eq(hooks.deliver(post), 1)
  eq(#got, 1)
  eq(got[1].data.item, "cake")
  eq(box:process(last).body, "seen")
  eq(#got, 1)
  last.body = '{"item":"gold"}'
  eq(box:process(last).status, 403)
  down = true
  hooks.emit("order", {})
  os.epoch = function(kind) return real(kind) + 4000000 end
  eq(hooks.deliver(post), 0)
  os.epoch = real
end)

---------------------------------------------------------------------------- the templates and the kit
local App = require("trunkline.app")
local names = { "blank", "blog", "business", "shop", "club", "forum", "status", "home", "form", "event", "payment" }

-- The templates which are examples, under the names these cases use.
for name, folder in pairs({ blog = "blog", business = "business-site", shop = "store", club = "club",
    forum = "forum", status = "status", payment = "payment" }) do
  installExample(folder, name, { version = "1.0", type = "template", title = name })
end

local function make(template)
  fs.delete("/srv/sites/" .. template)
  term.clear()
  local ok = shell.run("site", "new", template, "/www/" .. template, "--title", '"T ' .. template .. '"',
    "--domain", template .. ".craft")
  truthy(ok, template)
  if template == "shop" or template == "payment" then
    local path = "/srv/sites/" .. template .. "/config"
    local config = store.readTable(path, {})
    config.bank, config.account = "bank.craft", "shop"
    assert(store.writeTable(path, config))
  end
  return http.server({ default = { root = "/www/" .. template, secure = true, host = "a.craft" }, rate = false })
end

test("every template can be made, passes the check and serves its front page", function()
  for _, template in ipairs(names) do
    local made = make(template)
    local problems = lhtml.check("/www/" .. template)
    eq(problems[1], nil, template)
    local r = request(made, "/", { secure = true })
    eq(r.status, 200, template .. " " .. r.body)
    has(r.body, "T " .. template)
    hasNot(r.body, "<?")
    hasNot(r.body, "__")
    truthy(fs.exists("/www/" .. template .. "/.dev"), "development mode")
    shell.run("site", "publish")
    truthy(not fs.exists("/www/" .. template .. "/.dev"), "published")
  end
  truthy(store.readTable("/etc/webd.cfg").sites["shop.craft"].root)
end)

-- A visitor with a cookie jar.
local function visitor(site)
  local self = { cookie = nil }
  function self.get(path)
    local r = request(site, path, { cookie = self.cookie, secure = true })
    if r.cookies and r.cookies[1] then self.cookie = r.cookies[1]:match("^[^;]+") end
    return r
  end
  function self.post(path, fields, noToken)
    local token = self.token
    if not token then
      token = self.get("/signin").body:match('name="_token" value="(%x+)"')
    end
    if not noToken then fields._token = token end
    local r = request(site, path, { cookie = self.cookie, body = http.buildQuery(fields), secure = true })
    if r.cookies and r.cookies[1] then self.cookie = r.cookies[1]:match("^[^;]+") end
    return r
  end
  function self.signIn(name, password)
    local r = self.post("/signin", { name = name, password = password })
    return r
  end
  return self
end

local function owner(template)
  local app = App.new({ name = template })
  app.users:register("boss", "secret99")
  app:setRole("boss", "owner")
end

test("blog: only the owner writes, forms need their token, and input stays text", function()
  local site = make("blog")
  owner("blog")
  local anyone, boss = visitor(site), visitor(site)
  local r = anyone.get("/write")
  eq(r.status, 303)
  eq(r.headers.Location, "/signin")
  eq(anyone.post("/write", { title = "x", text = "y" }).status, 303)
  eq(boss.signIn("boss", "wrong-password").body:find("Wrong name", 1, true) ~= nil, true)
  eq(boss.signIn("boss", "secret99").status, 303)
  eq(boss.post("/write", { title = "x", text = "y" }, true).status, 403)
  r = boss.post("/write", { title = "<b>News</b>", text = "<?lua os.shutdown() ?>\nsecond" })
  eq(r.status, 303, r.body)
  r = anyone.get(r.headers.Location)
  has(r.body, "&lt;b&gt;News&lt;/b&gt;")
  has(r.body, "&lt;?lua os.shutdown() ?&gt;")
  has(boss.get("/post/1").body, '<form method="post" action="/delete/1">')
  eq(anyone.get("/post/99").status, 404)
  eq(anyone.get("/_write").status, 404)
  eq(anyone.get("/nothere").status, 404)
  has(anyone.get("/about").body, "writer")
  eq(request(site, "/signin?next=%2F%2Fevil.craft", { secure = true }).status, 200)
end)

test("club: people join, the owner lets them in, and lists come in pages", function()
  local site = make("club")
  owner("club")
  local ann, boss = visitor(site), visitor(site)
  ann.get("/join")
  eq(ann.post("/join", { name = "ann", password = "secret99" }).status, 303)
  has(ann.get("/board").body, "has not let you in")
  eq(ann.post("/board", { text = "hi" }).status, 403)
  eq(ann.get("/people").status, 403)
  boss.signIn("boss", "secret99")
  has(boss.get("/people").body, '<form method="post" action="/people/ann">')
  eq(boss.post("/people/ann", {}).status, 303)
  for i = 1, 9 do eq(ann.post("/board", { text = "note " .. i }).status, 303) end
  local r = ann.get("/board")
  has(r.body, "note 9")
  hasNot(r.body, "note 1<")
  has(r.body, "?page=2")
  has(ann.get("/board?page=2").body, "note 1")
end)

test("business, forum and status do their one thing", function()
  local site = make("business")
  local someone = visitor(site)
  someone.get("/contact")
  local r = someone.post("/contact", { from = "Ann", text = "hello" })
  eq(r.status, 303)
  has(someone.get("/contact").body, "Thank you")
  owner("business")
  local boss = visitor(site)
  boss.signIn("boss", "secret99")
  has(boss.get("/messages").body, "hello")

  site = make("forum")
  local ann = visitor(site)
  ann.get("/join")
  ann.post("/join", { name = "ann", password = "secret99" })
  r = ann.post("/new", { title = "Topic one", text = "first" })
  eq(r.status, 303, r.body)
  eq(ann.post("/t/1", { text = "a reply" }).status, 303)
  has(ann.get("/t/1").body, "a reply")

  site = make("status")
  owner("status")
  boss = visitor(site)
  boss.signIn("boss", "secret99")
  boss.post("/", { name = "mail", state = "up" })
  has(boss.get("/").body, 'content="30"')
  eq(textutils.unserialiseJSON(boss.get("/api.json").body).services.mail, "up")
end)

test("forum: deleting a topic which is no number leaves every reply", function()
  local site = make("forum")
  local ann = visitor(site)
  ann.get("/join")
  ann.post("/join", { name = "ann", password = "secret99" })
  ann.post("/new", { title = "Topic one", text = "first" })
  eq(ann.post("/t/1", { text = "a reply" }).status, 303)
  owner("forum")
  local boss = visitor(site)
  boss.signIn("boss", "secret99")
  boss.get("/")
  eq(boss.post("/t/nothing/delete", {}).status, 404)
  has(ann.get("/t/1").body, "a reply")
end)

test("members.mount leaves a site with its own sign-in alone", function()
  make("club")
  local path = package.path
  package.path = "/rom/examples/members/?.lua;" .. path
  local made, code = require("accounts.members").mount("/www/club")
  package.path = path
  eq(made, nil)
  eq(code, "exists")
  local site = http.server({ default = { root = "/www/club", secure = true, host = "a.craft" }, rate = false })
  owner("club")
  local boss = visitor(site)
  boss.signIn("boss", "secret99")
  eq(boss.get("/board").status, 200, "the site knows who signed in")
  for _, name in ipairs({ "signin", "join", "account" }) do
    eq(fs.exists("/www/club/app/" .. name .. ".lua"), false, name)
  end
end)

test("shop: the owner adds goods, a buyer is sent to the bank", function()
  local site = make("shop")
  owner("shop")
  local boss, buyer = visitor(site), visitor(site)
  boss.signIn("boss", "secret99")
  eq(boss.post("/add", { name = "Cake", price = "3", stock = "2" }).status, 303)
  has(boss.get("/").body, '<form method="post" action="/remove/1">')
  local r = buyer.get("/")
  has(r.body, "Cake")
  buyer.token = r.body:match('name="_token" value="(%x+)"')
  r = buyer.post("/buy/1", { who = "ann" })
  eq(r.status, 303, r.body)
  has(r.headers.Location, "https://bank.craft/pay?")
  has(r.headers.Location, "amount=3")
end)

test("a member of the domain signs in over https only, and suspension ends the session", function()
  local known = true
  local asked = 0
  local members = {
    check = function(_, name, password)
      asked = asked + 1
      if name == "mo" and password == "mopassword" then return { name = "mo@a.craft", roles = { "staff" } } end
      return nil, "denied", "Wrong name or password."
    end,
    active = function(_, name)
      if known and name == "mo@a.craft" then return { name = "mo@a.craft", roles = { "staff" } } end
    end,
  }
  local app = App.new({ name = "mem", members = members, cookie = "mem" })
  app:get("/", function(c) return c.user and ("in " .. c.user.name) or "out" end)
  app:get("/staff", "staff", function() return "staff room" end)
  local server2 = http.server({ default = { root = "/www/none", secure = true, host = "a.craft", handlers = {
    ["/"] = app:handler(), ["/signin"] = app:handler(), ["/staff"] = app:handler() } }, rate = false })
  local mo = visitor(server2)
  has(request(server2, "/signin").body, "Password")
  local r = request(server2, "/signin")
  local plain = r.cookies[1]:match("^[^;]+")
  r = request(server2, "/signin", { cookie = plain, body = http.buildQuery({ name = "mo", password = "mopassword",
    _token = r.body:match('name="_token" value="(%x+)"') }) })
  has(r.body, "https only")
  eq(asked, 0)
  eq(mo.signIn("mo", "mopassword").status, 303)
  eq(mo.get("/").body, "in mo@a.craft")
  eq(mo.get("/staff").body, "staff room")
  known = false
  eq(mo.get("/").body, "out")
end)

test("sign in with another domain takes its signed token once", function()
  local app = App.new({ name = "sso", signInWith = "id.craft", cookie = "sso" })
  local issued
  app.verify = function(token, purpose)
    if token == "good" and purpose == "login" then return issued, "id.craft" end
    return nil
  end
  app:get("/", function(c) return c.user and c.user.name or "out" end)
  local routes = {}
  for _, path in ipairs({ "/", "/signin", "/signin/go", "/signin/return" }) do routes[path] = app:handler() end
  local server3 = http.server({ default = { root = "/www/none", secure = true, host = "a.craft", handlers = routes }, rate = false })
  local someone = visitor(server3)
  local r = someone.get("/signin/go")
  local nonce = r.headers.Location:match("nonce=(%x+)")
  issued = { sub = "kim@id.craft", aud = "a.craft", nonce = nonce }
  eq(someone.get("/signin/return?signin=good").status, 303)
  eq(someone.get("/").body, "kim@id.craft")
  eq(someone.get("/signin/return?signin=good").status, 403)
end)

test("form, event and payment do their one thing", function()
  local site = make("form")
  owner("form")
  local someone, boss = visitor(site), visitor(site)
  someone.token = someone.get("/").body:match('name="_token" value="(%x+)"')
  eq(someone.post("/", { from = "ann", text = "<hi>" }).status, 303)
  boss.signIn("boss", "secret99")
  has(boss.get("/messages").body, "&lt;hi&gt;")

  site = make("event")
  someone = visitor(site)
  someone.token = someone.get("/").body:match('name="_token" value="(%x+)"')
  eq(someone.post("/", { name = "ann" }).status, 303)
  eq(someone.post("/", { name = "ann" }).status, 303)
  has(someone.get("/").body, "1 coming")
  eq(someone.get("/list").status, 303)
  owner("event")
  boss = visitor(site)
  boss.signIn("boss", "secret99")
  has(boss.get("/list").body, '<input type="submit" value="Remove ann"></form>')

  site = make("payment")
  owner("payment")
  boss = visitor(site)
  has(boss.get("/").body, "Nothing to pay for yet")
  boss.signIn("boss", "secret99")
  boss.token = nil
  boss.token = boss.get("/set").body:match('name="_token" value="(%x+)"')
  eq(boss.post("/set", { what = "Ticket", price = "3" }).status, 303)
  has(boss.get("/").body, "Ticket: 3 coins")
end)
