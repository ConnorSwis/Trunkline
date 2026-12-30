-- The visitor of the second world: web space, a site with a shop, packages and search.
local addresses = {}
waitUntil("an address", function() return net.localAddress() ~= nil end, 60)
for name, domain in pairs({ bank = "bank.craft", host = "host.craft", pub = "pub.craft", find = "find.craft" }) do
  waitUntil(domain, function()
    dns.flush()
    local address = net.resolve(domain, { timeout = 3 })
    local conn = address and net.connect(address, 9000, 3)
    if not conn then return false end
    conn:close()
    addresses[name] = address
    return true
  end, 240)
end
connect(addresses)

local function start(name, url)
  on(name, "os.queueEvent('start_program') return true")
  if url then
    waitUntil(url, function()
      sleep(1)
      return http.request({ url = url, timeout = 5 }) ~= nil
    end, 90)
  end
end
start("bank", "https://bank.craft/")
start("host", "https://www.host.craft/")
start("pub", "https://pub.craft/")
start("find", "https://find.craft/")

local payer = person("bank.craft")
local payerPhone

local function bankAccount(name)
  local someone = person("bank.craft")
  someone.get("/open")
  someone.post("/open", { name = name, password = name .. "-secret" })
  return someone
end

-- Open the bank's payment page at url as the payer and approve on the phone.
local function payAt(url)
  has(url, "https://bank.craft/pay?")
  payer.get(url)
  local fields = {}
  for _, key in ipairs({ "to", "amount", "order", "back" }) do
    fields[key] = payer.body:match('name="' .. key .. '" value="([^"]*)"')
  end
  has(payer.post("/pay", fields), "Now approve it")
  payerPhone.answer()
  has(payer.get(payer.response.url), "Done.")
  return fields.back .. "?order=" .. fields.order
end

test("the payer and the sellers have accounts at the bank", function()
  payer = bankAccount("payer")
  bankAccount("web")
  bankAccount("shop")
  payerPhone = linkPhone(payer, "bank.craft")
  on("bank", "chests.back.add('minecraft:emerald', 40) return true")
  payer.get("/counter")
  local shown = payer.post("/counter", { code = counter("bank") })
  has(payer.post("/counter", { seen = shown:match('name="seen" value="([^"]*)"') }), "Deposited 40 emerald.")
  has(payer.get("/"), "40")
end)

---------------------------------------------------------------------------- web space
local bob = person("www.host.craft")

test("web space: sign up, edit, and put a file from afar", function()
  bob.get("/")
  has(bob.post("/signup", { name = "bob", password = "bob-secret" }), "Space:")
  local site = person("bob.host.craft")
  has(site.get("/"), "New here.")
  has(bob.post("/save", { path = "index.html", content = "<h1>Bob</h1>{{counter}}{{guestbook}}" }), "Saved index.html")
  has(site.get("/"), "Visits: 1")
  visit("https://bob.host.craft/_guestbook", site.jar, { who = "eve", text = "<b>hi</b>", back = "index.html" })
  has(site.get("/"), "&lt;b&gt;hi&lt;/b&gt;")
  local hostd = require("hosting.hostd")
  local fields = { name = "bob", password = "bob-secret", action = "put", path = "news.txt", content = "from afar" }
  truthy(hostd.call("host.craft", fields))
  has(site.get("/news.txt"), "from afar")
end)

test("web space: with a price a site is open only while it has time", function()
  local paid, unpaid, lapsed, signup = table.unpack(on("host", [[local hostd = require('hosting.hostd')
    local host = hostd.open({ domain = 'paid.craft', price = 2, days = 30, quota = 1000, maxCustomers = 5,
      members = false, open = true }, '/srv/paid-host')
    local ok, code, why = host:signup('newcomer', 'new-secret')
    return { host:live({ paidUntil = os.epoch('utc') + 60000 }), host:live({ paidUntil = 0 }),
      host:live({ paidUntil = os.epoch('utc') - 60000 }), ok or (tostring(code) .. ' ' .. tostring(why)) }]]))
  eq(paid, true)
  eq(unpaid, false)
  eq(lapsed, false)
  eq(signup, true)
end)

local function member(code)
  return on("host", "local members = require('accounts.members') local db = members.open(members.loadConfig()) "
    .. code)
end

test("web space: a removed member's site does not pass to a later member of that name", function()
  member("assert(db:add({ name = 'root', password = 'root-secret', number = false })) return true")
  member("assert(db:add({ name = 'ada', password = 'ada-secret-1', number = false })) return true")
  local ada = person("www.host.craft")
  ada.get("/")
  has(ada.post("/signin", { name = "ada", password = "ada-secret-1" }), "Name your site")
  has(ada.post("/claim", { name = "ada" }), "ada.host.craft")
  sleep(2)
  member("assert(db:remove('ada', 'delete')) return true")
  sleep(2)
  member("assert(db:add({ name = 'ada', password = 'ada-secret-2', number = false })) return true")
  has(ada.get("/"), "Sign in")
  local new = person("www.host.craft")
  new.get("/")
  has(new.post("/signin", { name = "ada", password = "ada-secret-2" }), "Name your site")
  has(new.post("/claim", { name = "ada" }), "That name is taken.")
  local reply, code, message = require("hosting.hostd").call("host.craft",
    { name = "ada", password = "ada-secret-2", action = "ls" })
  eq(reply, nil)
  has(message, "no site here")
end)

---------------------------------------------------------------------------- the site from a template
test("a template shop takes money by biz.pay and tells another computer", function()
  local key = require("trunkline.hooks").key()
  local events = {}
  local scheduler = net.scheduler(function(err) harness.fail(err) end)
  local server = http.server({ port = 8088, default = { root = "/www-none",
    handlers = { ["/event"] = require("trunkline.hooks").receiver(key, function(event) events[#events + 1] = event end) } } })
  assert(server:start(scheduler))
  parallel.waitForAny(function() scheduler:run() end, function()
    on("pub", "assert(require('trunkline.hooks').subscribe('http://%s:8088/event', %q, { 'order' })) return true",
      net.localAddress(), key)
    local boss = person("pub.craft")
    boss.get("/signin")
    boss.post("/signin", { name = "boss", password = "boss-secret" })
    boss.get("/add")
    has(boss.post("/add", { name = "Cake", price = "3", stock = "2" }), "Cake")
    local buyer = person("pub.craft")
    buyer.get("/")
    local _, response = visit("https://pub.craft/buy/1", buyer.jar, { _token = buyer.token, who = "ann" })
    local back = payAt(response.url)
    has(buyer.get(back), "Cake")
    buyer.get(back)
    has(boss.get("/orders"), "ann")
    eq(select(2, boss.body:gsub("Cake", "")), 1, "one sale")
    waitUntil("the event", function() return #events > 0 end, 30)
    eq(events[1].data.who, "ann")
    eq(events[1].data.amount, 3)
  end)
end)

test("development mode shows the mistake to its owner only, until the site is published", function()
  has((visit("https://pub.craft/about", http.cookieJar())), "marmalade")
  local body = visit("https://pub.craft/broken", http.cookieJar())
  hasNot(body, "secret detail")
  local key = on("pub", "return (require('trunkline.store').read('/www/.dev'))"):match("%x+")
  local page, answer = visit("https://pub.craft/broken?dev=" .. key, http.cookieJar())
  has(answer.status .. " " .. answer.url .. " key " .. key .. " " .. page, "broken.lhtml:2:")
  on("pub", "shell.run('site', 'publish') return true")
  hasNot((visit("https://pub.craft/broken?dev=" .. key, http.cookieJar())), "secret detail")
end)

---------------------------------------------------------------------------- packages
local function publish(version, text)
  on("pub", [[require('trunkline.store').writeAtomic('/mine/hello.lua', %q)
    drive({ 'pkg', 'publish', '/mine/hello.lua', '--version', '%s', '--site', '/www' }, function(screen)
      screen.answer('Short title', '')
      screen.answer('One line', '')
      screen.answer('Author', 'ann')
      screen.waitFor('Published hello')
    end) return true]], text, version)
end

local function installed() return require("trunkline.store").read("/pkg/hello/hello.lua") end

test("pkg installs a signed program, updates it, keeps your changes and refuses other bytes", function()
  publish("1.0", "print('one')")
  drive({ "pkg", "install", "pub.craft/hello" }, function(screen)
    screen.waitFor("Install", 30)
    screen.char("y")
    screen.key("enter")
    screen.waitFor("Installed hello 1.0", 30)
  end)
  eq(installed(), "print('one')")
  publish("1.1", "print('two')")
  require("trunkline.store").writeAtomic("/pkg/hello/hello.lua", "print('mine')")
  local said = output("pkg", "update", "--yes")
  contains(said, "Installed hello 1.1")
  contains(said, "Kept yours")
  eq(installed(), "print('mine')")
  eq(require("trunkline.store").read("/pkg/hello/hello.lua.new"), "print('two')")
  publish("1.2", "print('three')")
  on("pub", "require('trunkline.store').writeAtomic('/www/.pkg/hello/files/hello.lua', 'print(\\'evil\\')') return true")
  contains(output("pkg", "update", "--yes"), "not the file that was signed")
  eq(installed(), "print('mine')")
  contains(output("pkg", "remove", "hello"), "Removed hello.")
  eq(installed(), "print('mine')", "a changed file stays")
end)

test("installing says what a package adds to netsetup and the desk", function()
  on("pub", [[local pkg, store = require('trunkline.pkg'), require('trunkline.store')
    fs.makeDir('/till')
    assert(store.writeAtomic('/till/till.lua', 'print(1)'))
    assert(pkg.publish('/www', '/till', { name = 'till', version = '1.0', type = 'program', title = 'Till',
      about = '', author = 'ann', role = { order = 8, label = 'A till' },
      desk = { id = 'till', title = 'Till', settings = '/etc/till.cfg' } }))
    return true]])
  local said = output("pkg", "install", "pub.craft/till", "--yes")
  contains(said, "Adds to netsetup: A till")
  contains(said, "Adds to the desk: Till")
  contains(output("pkg", "remove", "till"), "Removed till.")
end)

---------------------------------------------------------------------------- search
test("searchd reads the listed site and finds its pages", function()
  waitUntil("the crawl", function()
    sleep(3)
    return visit("https://find.craft/search?q=marmalade", http.cookieJar()):find("https://pub.craft/about", 1, true) ~= nil
  end, 90)
  has((visit("https://find.craft/search?q=zebra", http.cookieJar())), "Nothing found")
  has((visit("https://find.craft/add", http.cookieJar(), { host = "other.craft" })), "The owner will look")
end)

harness.put("done", true)
