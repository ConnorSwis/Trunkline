local net = require("trunkline.net")
local dns = require("trunkline.dns")
local json = require("trunkline.json")
local http = require("trunkline.http")
local auth = require("trunkline.auth")
local mail = require("trunkline.mail")
local members = require("accounts.members")

local keeper, services, solo
local function reachable(name, port)
  dns.flush()
  local address = net.resolve(name, { timeout = 3 })
  local conn = address and net.connect(address, port, 3)
  if conn then conn:close() return address end
end
waitUntil("an address", function() return net.localAddress() ~= nil end)
waitUntil("the computers", function()
  keeper = keeper or reachable("acme.craft", 4433)
  services = services or reachable("shop.craft", 443)
  solo = solo or reachable("members.solo.craft", 9001)
  return keeper and services and solo and reachable("shop.craft", 25) and reachable("shop.craft", 6667)
    and reachable("acme.craft", 443)
end, 150)

local function ctl(cmd, fields)
  local message = fields or {}
  message.cmd = cmd
  local conn = assert(net.connect(keeper, 9000, 5))
  conn:send(json.encode(message) .. "\n")
  local reply = json.decode(conn:readLine(10, 65536), 65536)
  conn:close()
  return reply
end

---------------------------------------------------------------------------- web helpers
local function get(url, jar)
  local response, code, message = http.request({ url = url, jar = jar, timeout = 20 })
  assert(response, url .. ": " .. tostring(code) .. " " .. tostring(message))
  return response
end

local function post(url, jar, fields)
  local response, code, message = http.request({ url = url, jar = jar, method = "POST", timeout = 20,
    body = http.buildQuery(fields), headers = { ["Content-Type"] = "application/x-www-form-urlencoded" } })
  assert(response, url .. ": " .. tostring(code) .. " " .. tostring(message))
  return response
end

local function token(body)
  return truthy(body:match('name="_token" value="(%x+)"'), "a form token in " .. body)
end

---------------------------------------------------------------------------- sign-ins
local function mailLogin(address, password)
  local session = assert(mail.open(address, { server = services }))
  local ok, code = session:login(password)
  if ok then return session end
  session:close()
  return nil, code
end

local function line(conn, pattern, other)
  for _ = 1, 40 do
    local text = conn:readLine(20, 1024)
    if not text then return nil end
    if text:find("^PING") then conn:send("PONG :x\r\n") end
    if text:find(pattern) or (other and text:find(other)) then return text end
  end
end

local function chatLogin(name, password)
  local conn = assert(net.connect(services, 6667, 5))
  conn:send("AUTH " .. name .. "\r\n")
  local text = line(conn, " %d%d%d ") or ""
  conn:close()
  conn = assert(net.connect(services, 6667, 5))
  conn:send("AUTH " .. name .. "\r\n")
  local challenge = line(conn, "AUTHCHALLENGE", " 904 ")
  local salt, iterations, nonce = tostring(challenge):match("AUTHCHALLENGE (%x+) (%d+) (%x+)")
  if not salt then
    conn:close()
    return nil, challenge
  end
  local proof = assert(auth.respond(password, salt, tonumber(iterations), "irc", "irc.acme.craft", name, nonce))
  -- Lines sent behind the proof wait for the members server.
  conn:send("AUTHPROOF " .. proof .. "\r\nNICK " .. name .. "\r\nUSER a 0 * :a\r\n")
  local answer = line(conn, " 90[04] ")
  if answer and answer:find(" 900 ") then
    local welcome = line(conn, " %d%d%d ")
    return conn, welcome
  end
  conn:close()
  return nil, answer
end

local function phoneRegister(number, account, password)
  local socket = assert(net.udp())
  local call = require("trunkline.phone").newId()
  local first = { v = 1, m = "REGISTER", call = call, seq = 1, from = number .. "@acme.craft", to = "acme.craft",
    account = account }
  local function ask(message)
    socket:send(services, 5060, json.encode(message))
    local from, _, data = socket:receive(20)
    return from and json.decode(data, 8192) or { m = "nothing" }
  end
  local reply = ask(first)
  if reply.m == "CHALLENGE" then
    local proof = auth.respond(password, reply.salt, reply.iterations, "phone", reply.server, account, reply.nonce)
    first.seq, first.nonce, first.proof = 2, reply.nonce, proof
    reply = ask(first)
  end
  socket:close()
  return reply.m, reply.code
end

local function printLogin(name, password)
  local conn = assert(net.connect(services, 631, 5))
  local function ask(message)
    conn:send(json.encode(message) .. "\n")
    return json.decode(conn:readLine(20, 4096), 4096)
  end
  local challenge = ask({ op = "challenge", account = name })
  if not challenge.ok then
    conn:close()
    return challenge.code
  end
  local proof = auth.respond(password, challenge.salt, challenge.iterations, "print", challenge.server, name,
    challenge.nonce)
  local reply = ask({ op = "job", account = name, proof = proof, id = "none" })
  conn:close()
  -- not_found: signed in, but no such job.
  return reply.code
end

local function webLogin(name, password)
  return get("http://shop.craft/login?name=" .. name .. "&password=" .. password).body
end

---------------------------------------------------------------------------- the cases
local shopJar, membersJar = http.cookieJar(), http.cookieJar()
local number, mailSession, chat

test("an invitation makes one account", function()
  local code = ctl("invite").code
  eq(#code, 10, "code length")
  local page = get("https://acme.craft/join?code=" .. code, membersJar).body
  contains(page, "Join acme.craft")
  local reply = post("https://acme.craft/join", membersJar, { code = code, name = "cleo", display = "Cleo",
    password = "cleo-secret", again = "cleo-secret", _token = token(page) })
  contains(reply.body, "cleo@acme.craft")
  local person = ctl("person", { name = "cleo" })
  eq(person.state, "active")
  eq(person.roles, "member")
  number = truthy(person.number, "a phone number")
  -- The code is used up.
  contains(get("https://acme.craft/join?code=" .. code, http.cookieJar()).body, "not valid")
end)

test("mail: the member signs in on another computer", function()
  mailSession = truthy(mailLogin("cleo@acme.craft", "cleo-secret"), "mail login")
  truthy(mailSession:folders(), "folders")
  eq(mailLogin("cleo@acme.craft", "wrong-pass"), nil)
end)

test("chat: plain 'irc lobby' of a saved server asks a member's password once", function()
  require("trunkline.store").writeTable("/.trunkline/irc.cfg", { servers = {
    lobby = { server = "shop.craft", nick = "cleo", askLogin = true, channels = {} } } })
  drive({ "irc", "lobby" }, function(screen)
    screen.answer("Password of cleo", "cleo-secret")
    screen.waitFor("Connected as cleo.")
    screen.answer("", "/quit")
  end)
  -- The sign-in is remembered: nothing is asked the second time.
  drive({ "irc", "lobby" }, function(screen)
    screen.waitFor("Connected as cleo.")
    screen.answer("", "/quit")
  end)
end)

test("chat: the same name and password", function()
  local welcome
  chat, welcome = chatLogin("cleo", "cleo-secret")
  truthy(chat, "chat login: " .. tostring(welcome))
  contains(tostring(welcome), " 001 ")
  eq(chatLogin("cleo", "wrong-pass"), nil)
end)

test("phone: the member's number registers", function()
  waitUntil("the number at the exchange", function()
    sleep(2)
    return phoneRegister(number, "cleo", "cleo-secret") == "OK"
  end, 45)
  local kind, code = phoneRegister(number, "cleo", "wrong-pass")
  eq(kind, "ERROR")
  eq(code, "denied")
end)

test("print: the same account", function()
  eq(printLogin("cleo", "cleo-secret"), "not_found")
  eq(printLogin("cleo", "wrong-pass"), "denied")
end)

test("web: a site on another computer takes the password", function()
  eq(webLogin("cleo", "cleo-secret"), "welcome")
  contains(webLogin("cleo", "wrong-pass"), "no ")
end)

test("Sign in with acme.craft: the person agrees, the token works once", function()
  local page = get("https://shop.craft/enter", shopJar)
  contains(page.url, "https://acme.craft/signin?site=shop.craft")
  -- Already signed in at acme.craft from joining: only the question.
  local asked = get(page.url, membersJar).body
  contains(asked, "Sign in to <b>shop.craft</b> as cleo@acme.craft?")
  local response = http.request({ url = "https://acme.craft/signin", jar = membersJar, method = "POST",
    redirects = 0, timeout = 20, body = http.buildQuery({ ["do"] = "agree", yes = "Yes", _token = token(asked) }),
    headers = { ["Content-Type"] = "application/x-www-form-urlencoded" } })
  local back = truthy(response and response.headers["location"], "a redirect back")
  contains(back, "https://shop.craft/enter?signin=")
  -- Someone else's visit cannot use it.
  local other = http.cookieJar()
  get("https://shop.craft/enter", other)
  contains(get(back, other).body, "no ")
  eq(get(back, shopJar).body, "hello cleo@acme.craft")
  contains(get(back, shopJar).body, "no ")
end)

test("a stolen service key only does what that service may", function()
  local thief = assert(members.join("mail", "acme.craft", ctl("code", { service = "mail" }).code))
  local nonce = auth.nonce()
  local challenge = assert(thief:challenge("cleo"))
  -- A chat or phone proof does not verify with a mail key, and it cannot claim to be another service.
  local proof = auth.respond("cleo-secret", challenge.salt, challenge.iterations, "phone", "acme.craft", "cleo", nonce)
  local _, why = thief:verify("cleo", "acme.craft", nonce, proof)
  eq(why, "denied")
  thief.service = "phone"
  eq(select(2, thief:_call("list", { since = 0 })), "denied", "a mail key asking as the phone exchange")
  thief.service = "mail"
  for _, op in ipairs({ "add", "suspend", "remove", "invite", "setRoles", "password" }) do
    eq(select(2, thief:_call(op, { account = "ada" })), "invalid", op)
  end
  assert(thief:sync())
  local ada = thief:person("ada")
  eq(ada.number, nil)
  eq(ada.roles, nil)
  eq(ada.verifier, nil)
  eq(ada.salt, nil)
  eq(members.join("mail", "acme.craft", "ABCDEFGH"), nil, "a made-up code")
end)

test("the last owner stays, and the journal holds no secrets", function()
  eq(ctl("owner").refused, true)
  local text = ctl("journal").text
  contains(text, "added cleo")
  eq(text:find("secret", 1, true), nil)
end)

test("suspending closes the sessions within a minute", function()
  eq(get("https://shop.craft/me", shopJar).body, "hello cleo@acme.craft")
  ctl("suspend", { name = "cleo" })
  local started = os.clock()
  waitUntil("mail closed", function()
    sleep(2)
    local ok, code = mailSession:folders()
    return not ok and code ~= nil
  end, 60)
  truthy(line(chat, "ERROR.*suspended"), "chat closed")
  waitUntil("phone closed", function()
    sleep(2)
    return phoneRegister(number, "cleo", "cleo-secret") == "ERROR"
  end, 60)
  truthy(os.clock() - started < 70, "within a minute")
  eq(mailLogin("cleo@acme.craft", "cleo-secret"), nil)
  eq(chatLogin("cleo", "cleo-secret"), nil)
  eq(printLogin("cleo", "cleo-secret"), "denied")
  contains(webLogin("cleo", "cleo-secret"), "no ")
  local page = get("https://acme.craft/account", membersJar)
  contains(page.url, "/signin")
  chat:close()
  mailSession:close()
end)

test("local accounts of an older setup win over a member of the same name", function()
  ctl("add", { name = "bob", password = "bob-member-secret" })
  sleep(16)
  truthy(mailLogin("bob@acme.craft", "bob-secret"), "the local mail account")
  eq(mailLogin("bob@acme.craft", "bob-member-secret"), nil)
  eq(webLogin("bob", "bob-web-secret"), "welcome")
  contains(webLogin("bob", "bob-member-secret"), "no ")
end)

test("removing a member ends every sign-in; kept mail keeps the name", function()
  ctl("add", { name = "dora", password = "dora-secret" })
  local session = truthy(mailLogin("dora@acme.craft", "dora-secret"), "mail before")
  eq(webLogin("dora", "dora-secret"), "welcome")
  eq(printLogin("dora", "dora-secret"), "not_found")
  ctl("remove", { name = "dora", mail = "keep" })
  waitUntil("mail closed", function()
    sleep(2)
    local ok, code = session:folders()
    return not ok and code ~= nil
  end, 60)
  eq(mailLogin("dora@acme.craft", "dora-secret"), nil)
  eq(chatLogin("dora", "dora-secret"), nil)
  eq(printLogin("dora", "dora-secret"), "denied")
  contains(webLogin("dora", "dora-secret"), "no ")
  eq(ctl("free", { name = "dora" }).free, false)
end)

local function phoneApi(message)
  local response, code, why = http.request({ url = "https://acme.craft/account", method = "POST", timeout = 20,
    body = json.encode(message), headers = { ["Content-Type"] = "application/json" } })
  assert(response, tostring(code) .. " " .. tostring(why))
  return json.decode(response.body, 4096)
end

test("Set up this phone: a code gives the phone a number password of its own, once", function()
  ctl("add", { name = "eve", password = "eve-secret" })
  local person = ctl("person", { name = "eve" })
  local code = ctl("setupcode", { name = "eve" }).code
  local look = phoneApi({ op = "look", code = code })
  eq(look.mail, nil, "mail is not set up on a phone")
  eq(look.number, person.number)
  local got = phoneApi({ op = "take", code = code, mail = true, number = true })
  truthy(got.ok, textutils.serialise(got))
  eq(phoneApi({ op = "take", code = code, number = true }).code, "code", "a used code")
  local late = ctl("setupcode", { name = "eve" }).code
  ctl("expire")
  eq(phoneApi({ op = "look", code = late }).code, "code", "an expired code")
  eq(got.mail, nil)
  -- The exchange takes the password the phone was given; mail and the web do not.
  eq(mailLogin("eve@acme.craft", got.number.password), nil, "the number's password at the mail server")
  waitUntil("the number", function()
    sleep(2)
    return phoneRegister(got.number.number, got.number.account, got.number.password) == "OK"
  end, 45)
  contains(webLogin("eve", got.number.password), "no ")
  -- A new password of the member leaves the phone signed in.
  ctl("passwd", { name = "eve", password = "eve-other-secret" })
  sleep(16)
  waitUntil("the number again", function()
    sleep(2)
    return phoneRegister(got.number.number, "eve", got.number.password) == "OK"
  end, 45)
  for _ = 2, 5 do eq(ctl("take", { name = "eve" }).why, nil) end
  eq(ctl("take", { name = "eve" }).why, "limit", "a sixth phone")
  eq(ctl("devices", { name = "eve" }).count, 5)
  -- Taking the phones back ends them within a minute.
  ctl("revoke", { name = "eve" })
  waitUntil("the number closed", function()
    sleep(2)
    return phoneRegister(got.number.number, "eve", got.number.password) == "ERROR"
  end, 60)
  truthy(mailLogin("eve@acme.craft", "eve-other-secret"), "her own password still works")
end)

test("membersd alone serves its own invitation pages", function()
  local conn = assert(net.connect(solo, 9001, 5))
  local code = conn:readLine(10, 64)
  conn:close()
  local jar = http.cookieJar()
  local page = get("https://members.solo.craft/join?code=" .. code, jar).body
  contains(page, "for sol")
  local reply = post("https://members.solo.craft/join", jar, { code = code, password = "sol-secret",
    again = "sol-secret", _token = token(page) })
  contains(reply.body, "sol@solo.craft")
  contains(get("https://members.solo.craft/account", jar).body, "sol@solo.craft")
  contains(get("https://members.solo.craft/join", http.cookieJar()).body, "code of your invitation")
end)

test("membersd away lets no member in; local accounts still work", function()
  eq(webLogin("ada", "ada-secret"), "welcome")
  ctl("stop")
  sleep(2)
  local _, code = mailLogin("ada@acme.craft", "ada-secret")
  eq(code, "unreachable")
  local session, why = chatLogin("ada", "ada-secret")
  eq(session, nil)
  contains(tostring(why), "not answering")
  eq(printLogin("ada", "ada-secret"), "unreachable")
  eq(webLogin("ada", "ada-secret"), "no unreachable")
  truthy(mailLogin("bob@acme.craft", "bob-secret"), "the local mail account")
end)
