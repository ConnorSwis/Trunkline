-- One computer which runs a website, then accounts, then codes by text.
local net = require("trunkline.net")
local http = require("trunkline.http")
local service = require("trunkline.service")

local store = require("trunkline.store")

-- What an owner does by hand: the name, a secure website of it, then membersd with its pages.
local function website()
  local registry = require("trunkline.registry")
  if not registry.loadKey("acme.craft") then assert(registry.register("acme.craft")) end
  assert(registry.setRecords("acme.craft", { { n = "acme.craft", t = "A", ttl = 60, a = net.localAddress() } }))
  shell.run("webd", "init")
  assert(require("trunkline.secure").newCert("acme.craft"))
  assert(store.writeTable("/etc/webd.cfg", { port = 80, default = { root = "/www" }, log = "/srv/webd/access.log",
    sites = { ["acme.craft"] = { root = "/www", secure = true, redirect = true } } }))
  shell.run("service", "enable", "webd")
end

local function accounts()
  drive({ "membersd", "init", "acme.craft" }, function(screen)
    screen.answer("Your name", "ada")
    screen.answer("Shown as", "")
    screen.answer("Give a phone number?", "y")
    screen.answer("Password:", "ada-secret")
    screen.answer("Again:", "ada-secret")
    screen.waitFor("Services join")
  end, { 51, 60 })
  local members = require("accounts.members")
  assert(members.mount("/www"))
  shell.run("service", "enable", "membersd", "/rom/programs/membersd.lua")
  shell.run("service", "restart", "webd")
end

local function phoneCompany()
  drive({ "pbxd", "init", "acme.craft" }, function(screen)
    screen.answer("Allow sign-up?", "y")
    screen.answer("First number [", "")
    screen.answer("Last number [", "")
    screen.answer("Numbers per computer", "")
    screen.answer("Show callers as verified?", "n")
  end, { 51, 60 })
  local registry = require("trunkline.registry")
  local records = assert(registry.info("acme.craft")).records
  records[#records + 1] = { n = "_phone._datagram.acme.craft", t = "SRV", ttl = 60, p = 0, w = 0, port = 5060,
    d = "acme.craft" }
  assert(registry.setRecords("acme.craft", records))
  shell.run("membersd", "local", "phone")
  shell.run("service", "enable", "pbxd", "/rom/programs/pbxd.lua")
end

local function running(name)
  local each = service.status().services[name]
  return each and each.state == "running"
end

local jar
local function get(path)
  return http.request({ url = "https://acme.craft" .. path, jar = jar, timeout = 30, redirects = 0 })
end

-- Sign in as the owner and return the page which follows.
local function signIn()
  jar = http.cookieJar()
  local page = truthy(get("/signin"), "the sign-in page")
  local token = truthy(page.body:match('name="_token" value="(%x+)"'), "a token in " .. page.body)
  local reply, code, message = http.request({ url = "https://acme.craft/signin", jar = jar, method = "POST",
    timeout = 90, body = http.buildQuery({ ["do"] = "login", name = "ada", password = "ada-secret", _token = token }),
    headers = { ["Content-Type"] = "application/x-www-form-urlencoded" } })
  assert(reply, tostring(code) .. " " .. tostring(message))
  return reply.body
end

-- What the send itself says, past the limit of one code a minute.
local function why()
  fs.delete("/.trunkline/verify")
  local id, code, message = require("trunkline.verify").start("600@acme.craft", { by = "phone", signIn = true })
  fs.delete("/.trunkline/verify")
  return id and "sent" or (tostring(code) .. ": " .. tostring(message))
end

test("accounts on a computer which already runs a website serve their pages at once", function()
  website()
  waitUntil("webd", function() return running("webd") end)
  accounts()
  local status
  waitUntil("/account", function()
    local page = http.request({ url = "https://acme.craft/account", timeout = 5, redirects = 0 })
    status = page and page.status
    return status == 302 or status == 303
  end, 20)
end)

test("codes by text without a phone here: the page says to set one up", function()
  contains(output("membersd", "secondstep", "phone"), "set up 'phone' here")
  local page = signIn()
  contains(page, "No code could be sent")
  contains(page, "phone signup")
end)

test("codes by text with no phone company for the domain: the page says what is missing", function()
  contains(output("phone", "signup", "phone.craft"), "Your number is")
  fs.delete("/.trunkline/verify")
  contains(signIn(), "check the phone company of acme.craft")
end)

test("a phone company added to a computer whose phone is on runs, and the codes arrive", function()
  phoneCompany()
  waitUntil("pbxd", function() return running("pbxd") end, 15)
  sleep(3)
  -- Through the other company first, which passes the text on to this one.
  fs.delete("/.trunkline/verify")
  contains(signIn(), "Enter your code")
  contains(output("pbxd", "messages"), "600")
  -- Then signed up with its own company.
  contains(output("phone", "signup", "acme.craft"), "Your number is")
  fs.delete("/.trunkline/verify")
  contains(signIn(), "Enter your code")
end)
