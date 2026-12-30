-- Codes by mail and text (trunkline.verify), and the members pages which use them. Sending is stood in for here:
-- the mail client's session and the phone's sendText record what they were given. The clock is turned by hand.
local net = require("trunkline.net")
local mail = require("trunkline.mail")
local phone = require("trunkline.phone")
local store = require("trunkline.store")
local verify = require("trunkline.verify")

local time = os.epoch("utc")
os.epoch = function() return time end
local function later(seconds) time = time + seconds * 1000 end

local sent, deleted, refuse = {}, {}, {}

mail.open = function()
  local session = {}
  function session:login() return true end
  function session:submit(draft)
    if refuse.mail == "Terminated" then error("Terminated", 0) end
    if refuse.mail then return nil, refuse.mail, "refused" end
    sent[#sent + 1] = { by = "mail", to = draft.to, text = draft.subject, body = draft.body }
    return { ok = true, uid = "u" .. #sent }
  end
  function session:delete(folder, uid) deleted[#deleted + 1] = folder .. " " .. uid end
  function session:close() end
  return session
end
phone.exchangeHost = function(spec) return spec, 5060 end
phone.sendText = function(_, to, text)
  if refuse.phone then return nil, refuse.phone, "refused" end
  sent[#sent + 1] = { by = "phone", to = to, text = text }
  return "delivered"
end
net.resolve = function() return "10.0.0.1" end

store.writeTable(mail.ACCOUNT_FILE, { address = "door@test.craft", login = { salt = "", verifier = "" } })
phone.save({ settings = { number = "200", domain = "test.craft", password = "secret" } })

local function fresh()
  fs.delete(verify.DIR)
  sent, deleted, refuse = {}, {}, {}
end

local function code()
  return truthy(sent[#sent].text:match("^(%d%d%d%d%d%d) is your code"), "a code at the start of the message")
end

local function wrong()
  return code() == "000000" and "111111" or "000000"
end

local function refused(expected, ok, got)
  eq(ok, nil, "accepted")
  eq(got, expected, "code")
end

test("verify: the right code, once, with the address it proves", function()
  fresh()
  local id = truthy(verify.start("Ada@Test.Craft", { name = "the front door" }))
  eq(sent[1].to, "ada@test.craft")
  truthy(sent[1].text:find("the front door", 1, true))
  eq(deleted[1], "sent u1", "not kept in the sent folder")
  eq(deleted[2], "trash u1")
  local digits = code()
  local ok, target, by = verify.check(id, " " .. digits:sub(1, 3) .. " " .. digits:sub(4) .. " ")
  eq(ok, true)
  eq(target, "ada@test.craft")
  eq(by, "mail")
  refused("used_up", verify.check(id, digits))
end)

test("verify: a text to a number, with the sender's domain filled in", function()
  fresh()
  local id = truthy(verify.start("601"))
  eq(sent[1].by, "phone")
  eq(sent[1].to, "601@test.craft")
  local ok, target, by = verify.check(id, code())
  eq(ok, true)
  eq(target, "601@test.craft")
  eq(by, "phone")
  refused("rate_limited", verify.start("601@test.craft"))
end)

test("verify: a wrong code is refused and five end the request", function()
  fresh()
  local id = truthy(verify.start("ada@test.craft"))
  local good, bad = code(), wrong()
  refused("invalid", verify.check(id, "12"))
  refused("invalid", verify.check(id, "abcdef"))
  for _ = 1, verify.TRIES - 1 do refused("denied", verify.check(id, bad)) end
  refused("used_up", verify.check(id, bad))
  refused("used_up", verify.check(id, good))
  refused("not_found", verify.check("nothing", good))
end)

test("verify: a code runs out after ten minutes", function()
  fresh()
  local id = truthy(verify.start("ada@test.craft"))
  later(verify.CODE_SECONDS - 1)
  local other = truthy(verify.start("bob@test.craft"))
  later(1)
  refused("expired", verify.check(id, sent[1].text:sub(1, 6)))
  eq(verify.check(other, code()), true)
end)

test("verify: a minute between sends, and a new code ends the old one", function()
  fresh()
  local first = truthy(verify.start("ada@test.craft"))
  local old = code()
  refused("rate_limited", verify.start("ADA@test.craft"))
  eq(#sent, 1)
  later(verify.RESEND_SECONDS)
  local second = truthy(verify.start("ada@test.craft"))
  refused("expired", verify.check(first, old))
  eq(verify.check(second, code()), true)
end)

test("verify: limits for one address and for all together", function()
  fresh()
  for _ = 1, verify.PER_TARGET do
    truthy(verify.start("ada@test.craft"))
    later(verify.RESEND_SECONDS)
  end
  refused("rate_limited", verify.start("ada@test.craft"))
  for i = verify.PER_TARGET + 1, verify.TOTAL do truthy(verify.start("m" .. i .. "@test.craft"), "send " .. i) end
  refused("rate_limited", verify.start("new@test.craft"))
  eq(#sent, verify.TOTAL)
  later(verify.PERIOD)
  truthy(verify.start("ada@test.craft"))
  local state = store.readTable(fs.combine(verify.DIR, "state"), {})
  eq(#state.sent, 1, "old sends are dropped")
  local requests = 0
  for _ in pairs(state.requests) do requests = requests + 1 end
  eq(requests, 1, "old requests are dropped")
end)

test("verify: codes and limits survive a restart, and the file does not hold the code", function()
  fresh()
  local id = truthy(verify.start("ada@test.craft"))
  local digits = code()
  refused("denied", verify.check(id, wrong()))
  local stored = store.read(fs.combine(verify.DIR, "state"))
  eq(stored:find('"' .. digits .. '"', 1, true), nil, "plain code")
  package.loaded["trunkline.verify"] = nil
  local again = require("trunkline.verify")
  eq(store.readTable(fs.combine(verify.DIR, "state"), {}).requests[id].tries, 1)
  refused("rate_limited", again.start("ada@test.craft"))
  eq(again.check(id, digits), true)
end)

test("verify: nothing tells whether an address or number exists", function()
  fresh()
  refuse.mail, refuse.phone = "not_found", "not_found"
  local mailId = truthy(verify.start("nobody@test.craft"))
  local phoneId = truthy(verify.start("999"))
  refused("denied", verify.check(mailId, "000000"))
  refused("denied", verify.check(phoneId, "000000"))
  refused("rate_limited", verify.start("nobody@test.craft"))
  later(verify.RESEND_SECONDS)
  refuse.phone = "full"
  truthy(verify.start("999"))
end)

test("verify: what is wrong with this computer is said", function()
  fresh()
  refuse.mail, refuse.phone = "unreachable", "timeout"
  refused("unreachable", verify.start("ada@test.craft"))
  refused("timeout", verify.start("601"))
  refused("invalid", verify.start("not an address"))
  refused("invalid", verify.start("ip:10.0.0.1"))
  refused("invalid", verify.start("ada@test.craft", { name = "two\nlines" }))
end)

test("verify: a sender over its limits is not told which addresses and numbers exist", function()
  fresh()
  refuse.mail, refuse.phone = "rate_limited", "rate_limited"
  truthy(verify.start("ada@test.craft"))
  truthy(verify.start("601"))
  later(verify.RESEND_SECONDS)
  refuse.mail = "limit"
  truthy(verify.start("ada@test.craft"))
end)

test("verify: Ctrl+T during a send stops the program", function()
  fresh()
  refuse.mail = "Terminated"
  local ran, why = pcall(verify.start, "ada@test.craft")
  eq(ran, false)
  eq(why, "Terminated")
end)

test("verify: another program neither ends a code nor uses up those of a sign-in", function()
  fresh()
  local door = truthy(verify.start("ada@test.craft", { name = "the door" }))
  local digits = code()
  later(verify.RESEND_SECONDS)
  truthy(verify.start("ada@test.craft", { name = "the shop" }))
  eq(verify.check(door, digits), true)
  for i = 3, verify.TOTAL do truthy(verify.start("m" .. i .. "@test.craft"), "send " .. i) end
  refused("rate_limited", verify.start("new@test.craft"))
  truthy(verify.start("ada@test.craft", { signIn = true }))
end)

---------------------------------------------------------------------------- the members pages
local members = require("accounts.members")
local memberpages = require("accounts.memberpages")
local html = require("trunkline.html")

store.writeTable("/etc/membersd.cfg", { domain = "test.craft", host = "members.test.craft", iterations = 1000 })

local db = members.open(assert(members.loadConfig()))
assert(db:add({ name = "ada", password = "ada-secret", number = "" }))

local function settings(change)
  local raw = store.readTable("/etc/membersd.cfg", {})
  for key, value in pairs(change) do raw[key] = value end
  store.writeTable("/etc/membersd.cfg", raw)
end

local visitors = 0
local function visitor()
  visitors = visitors + 1
  return { cookies = {}, address = "10.0.1." .. visitors }
end

-- One request of the visitor; fields make it a post with the token of the page before.
local function visit(who, path, fields)
  local request = { host = "members.test.craft", secure = true, path = path, query = {}, body = "",
    method = fields and "POST" or "GET", form = {}, cookies = who.cookies, remoteAddress = who.address }
  if fields then
    for key, value in pairs(fields) do request.form[key] = value end
    request.form._token = who.token
  end
  local response = { status = 200, secure = true, parts = {}, headers = {} }
  function response:write(...)
    for i = 1, select("#", ...) do self.parts[#self.parts + 1] = tostring((select(i, ...))) end
  end
  function response:setCookie() end
  function response:setHeader(name, value) self.headers[name] = value end
  function response:redirect(url) self.status = 303 self.headers.Location = url end
  memberpages[path:sub(2)](request, response)
  local body = table.concat(response.parts)
  who.token = body:match('name="_token" value="(%x+)"') or who.token
  return body, response
end

local function has(body, needle)
  truthy(body:find(needle, 1, true), "'" .. needle .. "' in " .. body)
end

local function signIn(who, password)
  visit(who, "/signin")
  return visit(who, "/signin", { ["do"] = "login", name = "ada", password = password or "ada-secret" })
end

test("members: an old configuration asks for no code", function()
  fresh()
  local config = assert(members.loadConfig())
  eq(config.secondStep, "off")
  eq(config.confirm, false)
  has(signIn(visitor()), "Signed in")
  eq(#sent, 0)
end)

test("members: with the second step on, the password alone does not sign in", function()
  fresh()
  settings({ secondStep = "mail" })
  local who = visitor()
  local body = signIn(who)
  has(body, "Enter your code")
  eq(sent[1].to, "ada@test.craft")
  for width, height in pairs({ [51] = 17, [26] = 18 }) do
    local page = html.layout(html.parse(body), width)
    truthy(#page.lines <= height, "no scrolling at " .. width .. " wide: " .. #page.lines .. " lines")
  end
  local account = select(2, visit(who, "/account"))
  eq(account.headers.Location, "/signin")
  has(visit(who, "/signin", { ["do"] = "code", code = wrong() }), "That code is wrong.")
  has(visit(who, "/signin", { ["do"] = "again" }), "Please wait")
  eq(#sent, 1)
  later(verify.RESEND_SECONDS)
  has(visit(who, "/signin", { ["do"] = "again" }), "A new code is on its way.")
  eq(#sent, 2)
  has(visit(who, "/signin", { ["do"] = "code", code = code() }), "Signed in")
  has(visit(who, "/account"), "ada@test.craft")
end)

test("members: a wrong password sends nothing, and cancel forgets the step", function()
  fresh()
  settings({ secondStep = "phone" })
  local who = visitor()
  has(signIn(who, "not-the-password"), "Wrong name or password.")
  eq(#sent, 0)
  has(signIn(who), "Enter your code")
  eq(sent[1].by, "phone")
  local digits = code()
  has(visit(who, "/signin", { ["do"] = "cancel" }), "Sign in to test.craft")
  has(visit(who, "/signin", { ["do"] = "code", code = digits }), "Sign in to test.craft")
  eq(select(2, visit(who, "/account")).headers.Location, "/signin")
end)

test("members: no code is sent again after a new password, nor ten minutes later", function()
  fresh()
  settings({ secondStep = "mail" })
  local who = visitor()
  has(signIn(who), "Enter your code")
  assert(db:setPassword("ada", "ada-changed", "ada"))
  later(verify.RESEND_SECONDS)
  has(visit(who, "/signin", { ["do"] = "again" }), "Sign in again.")
  eq(#sent, 1)
  assert(db:setPassword("ada", "ada-secret", "ada"))
  has(signIn(who), "Enter your code")
  later(601)
  has(visit(who, "/signin", { ["do"] = "again" }), "Sign in to test.craft")
  eq(#sent, 2)
end)

test("members: confirming a mail address and a number", function()
  fresh()
  settings({ secondStep = "off" })
  local who = visitor()
  signIn(who)
  eq(visit(who, "/account"):find("Confirm my mail", 1, true), nil, "off unless switched on")
  settings({ confirm = true })
  has(visit(who, "/account"), "Confirm my mail")
  has(visit(who, "/account", { ["do"] = "confirm", by = "mail" }), "Enter your code")
  has(visit(who, "/account", { ["do"] = "code", code = code() }), "Your mail is confirmed.")
  visit(who, "/account", { ["do"] = "confirm", by = "phone" })
  has(visit(who, "/account", { ["do"] = "code", code = code() }), "Your number is confirmed.")
  local person = db:get("ada")
  eq(members.confirmed(person, "test.craft", "mail"), true)
  eq(members.confirmed(person, "test.craft", "phone"), true)
  person.number = "999"
  eq(members.confirmed(person, "test.craft", "phone"), false, "another number is not confirmed")
end)

test("members: one account cannot keep asking to confirm", function()
  fresh()
  settings({ secondStep = "off", confirm = true })
  local who = visitor()
  signIn(who)
  visit(who, "/account")
  for _ = 1, 6 do
    visit(who, "/account", { ["do"] = "confirm", by = "mail" })
    later(verify.RESEND_SECONDS)
    visit(who, "/account", { ["do"] = "cancel" })
  end
  eq(#sent, 2, "four an hour, two of them used by the test before")
end)

test("members: send again on the account page sends a new code, or says why not", function()
  later(verify.PERIOD)
  fresh()
  settings({ secondStep = "off", confirm = true })
  assert(db:add({ name = "bea", password = "bea-secret", number = "" }))
  local who = visitor()
  visit(who, "/signin")
  visit(who, "/signin", { ["do"] = "login", name = "bea", password = "bea-secret" })
  visit(who, "/account")
  has(visit(who, "/account", { ["do"] = "confirm", by = "mail" }), "Enter your code")
  has(visit(who, "/account", { ["do"] = "again" }), "Please wait")
  eq(#sent, 1)
  later(verify.RESEND_SECONDS)
  has(visit(who, "/account", { ["do"] = "again" }), "A new code is on its way.")
  eq(#sent, 2)
  has(visit(who, "/account", { ["do"] = "code", code = code() }), "Your mail is confirmed.")
end)

test("members: a setting which is not one of the choices is refused", function()
  settings({ secondStep = "yes" })
  local config, why = members.loadConfig()
  eq(config, nil)
  eq(why, "invalid")
  settings({ secondStep = "off" })
end)

---------------------------------------------------------------------------- membersd init
test("members: init with a bad setting says what is wrong", function()
  local ui, registry, secure = require("trunkline.ui"), require("trunkline.registry"), require("trunkline.secure")
  local said
  ui.requireNetwork = function() return true end
  ui.fail = function(message) said = message end
  net.localAddress = function() return "10.0.0.1" end
  registry.loadKey = function() return {} end
  registry.info = function() return { records = {} } end
  registry.setRecords = function() return true end
  secure.loadCert = function() return {} end
  settings({ secondStep = "yes" })
  local env = setmetatable({ shell = false }, { __index = _ENV })
  assert(loadfile("/rom/examples/members/membersd.lua", "t", env))("init", "test.craft")
  has(tostring(said), "secondStep is off, mail or phone")
  settings({ secondStep = "off" })
end)

-- One run of a program with what it prints kept.
local function run(program, ...)
  local out = {}
  local function keep(...) out[#out + 1] = table.concat({ ... }, " ") end
  local env = setmetatable({ shell = false, print = keep }, { __index = _ENV })
  assert(loadfile(program, "t", env))(...)
  return table.concat(out, "\n")
end

local function sites(list)
  local web = { sites = {} }
  for host, root in pairs(list) do web.sites[host] = { root = root, secure = true } end
  store.writeTable("/etc/webd.cfg", web)
end

local APP = 'return require("trunkline.app").new({ name = "club" }):handler()\n'
local MEMBERSD = "/rom/examples/members/membersd.lua"

test("members: beside a trunkline.app site, init and invite say what works instead", function()
  local ui = require("trunkline.ui")
  local said
  ui.fail = function(message) said = message end
  package.loaded["trunkline.service"] = { status = function() return { services = {} } end,
    load = function() return nil end }
  store.writeAtomic("/srv/t-club/app/_site.lua", APP)
  sites({ ["test.craft"] = "/srv/t-club" })
  settings({ secondStep = "off", domain = "test.craft", host = "test.craft" })
  local shown = run(MEMBERSD, "init", "test.craft")
  eq(said, nil, "no error")
  has(shown, "signs members in at its own /signin")
  has(shown, "members.test.craft")
  eq(store.readTable("/etc/membersd.cfg").host, "members.test.craft")
  eq(fs.exists("/srv/t-club/app/join.lua"), false)

  shown = run(MEMBERSD, "invite", "cleo")
  has(shown, "Invitation code: ")
  has(shown, "membersd add")
  eq(shown:find("/join?code=", 1, true), nil, "no dead link")

  -- A site of its own for the pages: mounted there, and the link works.
  sites({ ["test.craft"] = "/srv/t-club", ["members.test.craft"] = "/srv/t-members" })
  shown = run(MEMBERSD, "init", "test.craft")
  eq(said, nil, "no error")
  eq(fs.exists("/srv/t-members/app/join.lua"), true)
  has(run(MEMBERSD, "invite", "dora"), "https://members.test.craft/join?code=")
end)

test("members: desk init leaves a trunkline.app site alone without an error", function()
  local ui = require("trunkline.ui")
  local said
  ui.fail = function(message) said = message end
  sites({ ["test.craft"] = "/srv/t-club" })
  local before = store.read("/etc/webd.cfg")
  local shown = run("/rom/examples/desk/desk.lua", "init", "test.craft")
  eq(said, nil, "no error")
  has(shown, "signs members")
  has(shown, "desk.test.craft")
  eq(store.read("/etc/webd.cfg"), before)
  eq(fs.exists("/srv/t-club/app/desk.lua"), false)
  fs.delete("/etc/webd.cfg")
end)

test("hosting: init with a subdomain names the domain to register", function()
  local ui, registry = require("trunkline.ui"), require("trunkline.registry")
  local said
  ui.fail = function(message) said = message end
  ui.ask = function() return "web.test.craft" end
  local loadKey, path = registry.loadKey, package.path
  registry.loadKey = function() return nil end
  package.path = "/rom/examples/members/?.lua;/rom/examples/hosting/?.lua;" .. path
  run("/rom/examples/hosting/hostd.lua", "init")
  registry.loadKey, package.path = loadKey, path
  has(tostring(said), "'domain register test.craft'")
end)
