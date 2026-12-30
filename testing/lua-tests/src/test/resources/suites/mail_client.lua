online(CLIENT, GW_WEST)
local mail = require("trunkline.mail")
local dns = require("trunkline.dns")
local crypto = trunkline.crypto

local function step(name)
  harness.put("step", name)
  repeat local _, got = os.pullEvent("harness_go") until got == name
end

local function bytes(n)
  local out = {}
  for i = 1, n do out[i] = string.char((i * 7) % 256) end
  return table.concat(out)
end

test("both domains publish their mail servers independently", function()
  eq(truthy(mail.servers("a.craft"))[1], "mail.a.craft")
  eq(truthy(mail.servers("a2.craft"))[1], "mail.a.craft")
  eq(truthy(mail.servers("b.craft"))[1], "mail.b.craft")
  eq(truthy(dns.resolveHost("mail.a.craft")), MAIL_A)
  eq(truthy(dns.resolveHost("mail.b.craft")), MAIL_B)
end)

test("challenge login accepts the right password only", function()
  as("alice@a.craft", function(session) truthy(session:folders()) end)
  local session = truthy(mail.open("alice@a.craft"))
  local login, code = session:login("wrong-password")
  eq(login, nil); eq(code, "denied")
  local reply
  reply, code = session:folders()
  eq(reply, nil); eq(code, "denied")
  session:close()
  session = truthy(mail.open("nobody@a.craft"))
  login, code = session:login("alice-secret")
  eq(login, nil); eq(code, "denied")
  session:close()
end)

test("a saved login works without the password and dies with a changed one", function()
  local session = truthy(mail.open("alice@a.craft"))
  local saved = truthy(session:login("alice-secret"))
  session:close()
  session = truthy(mail.open("alice@a.craft"))
  truthy(session:login(saved))
  session:close()
  session = truthy(mail.open("alice@a.craft"))
  local stale = { salt = "00ff", iterations = saved.iterations, verifier = saved.verifier }
  local login, code = session:login(stale)
  eq(login, nil); eq(code, "denied")
  session:close()
end)

test("a proof is bound to one nonce", function()
  local auth = require("trunkline.auth")
  local conn, request = raw(MAIL_A)
  local start = truthy(request({ op = "auth-start", account = "alice@a.craft" }))
  local proof = auth.respond("alice-secret", start.salt, start.iterations, "mail", "a.craft", "alice@a.craft", start.nonce)
  eq(request({ op = "auth-proof", proof = proof }).ok, true)
  eq(request({ op = "auth-start", account = "alice@a.craft" }).ok, true)
  eq(request({ op = "auth-proof", proof = proof }).code, "denied")
  eq(request({ op = "auth-proof", proof = proof }).ok, false)
  conn:close()
end)

test("local delivery crosses the server's two domains", function()
  send("alice@a.craft", { to = "carol@a2.craft", subject = "Hello neighbour", body = "Hi Carol\ncaf\195\169 \"quoted\" \\ done" })
  local message = await("carol@a2.craft", "inbox", "Hello neighbour")
  eq(message.from, "alice@a.craft"); eq(message.to[1], "carol@a2.craft")
  eq(message.body, "Hi Carol\ncaf\195\169 \"quoted\" \\ done")
  eq(message.read, false)
  eq(#find("alice@a.craft", "sent", "Hello neighbour"), 1)
end)

local function discard(address, folder, subject)
  as(address, function(session)
    for _, item in ipairs(truthy(session:list(folder)).messages) do
      if item.subject == subject then
        truthy(session:delete(folder, item.uid))
      end
    end
    for _, item in ipairs(truthy(session:list("trash")).messages) do
      if item.subject == subject then truthy(session:delete("trash", item.uid)) end
    end
  end)
end

test("bcc arrives and is in nobody's copy", function()
  send("alice@a.craft", { to = "alice@a.craft", bcc = "carol@a2.craft, bob@b.craft", subject = "Newsletter",
    body = "x", headers = { Bcc = "carol@a2.craft" } })
  for box, other in pairs({ ["carol@a2.craft"] = "bob@", ["bob@b.craft"] = "carol@" }) do
    local message = await(box, "inbox", "Newsletter", 30)
    eq(#message.to, 1); eq(message.to[1], "alice@a.craft")
    eq(textutils.serialise(message):find(other, 1, true), nil, "the other reader")
  end
  eq(select(2, mail.parseRecipients("")), "invalid")
  as("alice@a.craft", function(session)
    eq(select(2, session:submit({ to = "", bcc = "bob@b.craft", subject = "No to" })), "invalid")
  end)
  for _, box in ipairs({ "carol@a2.craft", "bob@b.craft", "alice@a.craft" }) do discard(box, "inbox", "Newsletter") end
  discard("alice@a.craft", "sent", "Newsletter")
end)

test("receive hands a new message over until the handler succeeds, then marks it read", function()
  send("alice@a.craft", { to = "carol@a2.craft", subject = "Ping", body = "?" })
  local deadline = os.clock() + 30
  while #find("carol@a2.craft", "inbox", "Ping") == 0 and os.clock() < deadline do sleep(0.5) end
  local poll, calls, unreadAfterFailure = mail.POLL_SECONDS, 0, nil
  mail.POLL_SECONDS = 1
  local ok = mail.receive({ address = "carol@a2.craft", password = "carol-secret" }, function(message)
    if message.subject ~= "Ping" then return false end
    calls = calls + 1
    if calls == 1 then return false end
    unreadAfterFailure = not find("carol@a2.craft", "inbox", "Ping")[1].read
    return true
  end, function() return calls >= 2 or os.clock() > deadline end)
  mail.POLL_SECONDS = poll
  eq(ok, true); eq(calls, 2); eq(unreadAfterFailure, true)
  eq(find("carol@a2.craft", "inbox", "Ping")[1].read, true)
  discard("carol@a2.craft", "inbox", "Ping")
  discard("alice@a.craft", "sent", "Ping")
end)

test("aliases deliver to every target", function()
  send("alice@a.craft", { to = "team@a.craft", subject = "Team news", body = "x" })
  eq(await("carol@a2.craft", "inbox", "Team news").to[1], "team@a.craft")
  await("alice@a.craft", "inbox", "Team news")
  send("carol@a2.craft", { to = "postmaster@a.craft", subject = "To the postmaster", body = "x" })
  await("alice@a.craft", "inbox", "To the postmaster")
end)

test("mail is routed to the other domain's server with its attachment intact", function()
  local data = bytes(16000)
  send("alice@a.craft", { to = "bob@b.craft", subject = "Plans", body = "See attached",
    attachments = { mail.attachment("plans.bin", data) } })
  local message = await("bob@b.craft", "inbox", "Plans", 30)
  eq(message.from, "alice@a.craft")
  eq(message.attachments[1].name, "plans.bin")
  eq(crypto.toHex(crypto.sha256(mail.base64Decode(message.attachments[1].data))), crypto.toHex(crypto.sha256(data)))
end)

test("a reply travels back and is threaded", function()
  local original = await("bob@b.craft", "inbox", "Plans")
  local draft = mail.reply(original, "bob@b.craft")
  eq(draft.to, "alice@a.craft"); eq(draft.subject, "Re: Plans")
  truthy(draft.body:find("> See attached", 1, true))
  draft.attachments = { mail.attachment("reply.txt", "the answer is yes\n") }
  send("bob@b.craft", draft)
  local reply = await("alice@a.craft", "inbox", "Re: Plans", 30)
  eq(reply.from, "bob@b.craft"); eq(reply.headers["In-Reply-To"], original.id)
  local forward = mail.forward(reply)
  eq(forward.subject, "Fwd: Re: Plans"); eq(#forward.attachments, 1)
end)

test("the sender cannot choose who a message is from", function()
  as("alice@a.craft", function(session)
    truthy(session:request({ op = "submit", to = { "bob@b.craft" }, from = "carol@a2.craft",
      message = { subject = "Who am I", body = "x", from = "carol@a2.craft" } }))
  end)
  eq(await("bob@b.craft", "inbox", "Who am I", 30).from, "alice@a.craft")
end)

test("folders: read state, trash, restore and permanent deletion", function()
  as("carol@a2.craft", function(session)
    local item = truthy(session:list("inbox")).messages[1]
    truthy(session:fetch("inbox", item.uid))
    eq(truthy(session:list("inbox")).messages[1].read, true)
    truthy(session:mark("inbox", item.uid, false))
    eq(truthy(session:list("inbox")).messages[1].read, false)
    local before = truthy(session:list("inbox")).total
    truthy(session:delete("inbox", item.uid))
    eq(truthy(session:list("inbox")).total, before - 1)
    eq(truthy(session:list("trash")).total, 1)
    truthy(session:move("trash", item.uid, "inbox"))
    eq(truthy(session:list("inbox")).total, before)
    truthy(session:delete("inbox", item.uid))
    truthy(session:delete("trash", item.uid))
    eq(truthy(session:list("trash")).total, 0)
    local reply, code = session:fetch("trash", item.uid)
    eq(reply, nil); eq(code, "not_found")
    local folders = truthy(session:folders())
    eq(folders.folders[1].name, "inbox"); truthy(folders.used > 0); eq(folders.quota, 131072)
  end)
end)

test("another mailbox cannot be reached", function()
  local conn, request = raw(MAIL_A)
  for _, op in ipairs({ "folders", "list", "fetch", "move", "delete", "mark", "submit" }) do
    eq(request({ op = op, folder = "inbox", uid = 1, account = "alice@a.craft" }).code, "denied", op)
  end
  conn:close()
  local carolUid = as("carol@a2.craft", function(s) return truthy(s:list("sent")).messages[1] end)
  as("alice@a.craft", function(session)
    for _, folder in ipairs({ "../../a2.craft/carol/inbox", "inbox/..", "../queue", "account", "" }) do
      local reply, code = session:list(folder)
      eq(reply, nil, folder); eq(code, "invalid", folder)
      reply, code = session:fetch(folder, 1)
      eq(reply, nil, folder); eq(code, "invalid", folder)
    end
    -- Naming someone else changes nothing: the request is answered from alice's own mailbox.
    local mine = truthy(session:request({ op = "list", folder = "inbox", account = "carol@a2.craft" }))
    for _, item in ipairs(mine.messages) do truthy(item.subject ~= "Hello neighbour", "leak") end
    local reply, code = session:fetch("inbox", 999999)
    eq(reply, nil); eq(code, "not_found")
    reply, code = session:move("inbox", 1, "../../x")
    eq(reply, nil); truthy(code == "invalid" or code == "not_found")
  end)
  -- alice's password opens nothing on the other server.
  local session = truthy(mail.open("bob@b.craft"))
  local login, code = session:login("alice-secret")
  eq(login, nil); eq(code, "denied")
  session:close()
end)

test("size limits and hostile attachment names are refused", function()
  as("alice@a.craft", function(session)
    local function refused(draft, expected, what)
      local reply, code = session:submit(draft)
      eq(reply, nil, what); eq(code, expected, what)
    end
    refused({ to = "bob@b.craft", body = ("x"):rep(40000) }, "too_large", "body")
    refused({ to = "bob@b.craft", attachments = { mail.attachment("big", bytes(16385)) } }, "too_large", "attachment")
    refused({ to = "bob@b.craft", attachments = { mail.attachment("a", bytes(9000)), mail.attachment("b", bytes(9000)) } },
      "too_large", "attachments together")
    local many = {}
    for i = 1, 17 do many[i] = "u" .. i .. "@b.craft" end
    refused({ to = table.concat(many, ",") }, "too_large", "recipients")
    refused({ to = "not-an-address" }, "invalid", "address")
    refused({ to = "nobody@a.craft" }, "not_found", "unknown local user")
    -- The server checks too, without the client's help.
    for _, name in ipairs({ "../startup.lua", "/etc/x", "a/b", "..", ".", "a\\b", "", "x\0y", ("n"):rep(65) }) do
      local reply, code = session:request({ op = "submit", to = { "bob@b.craft" },
        message = { subject = "s", body = "b", attachments = { { name = name, data = "eA==" } } } })
      eq(reply, nil, name); eq(code, "invalid", name)
    end
    local reply, code = session:request({ op = "submit", to = { "bob@b.craft" },
      message = { subject = "s", body = "b", attachments = { { name = "ok", data = "!!!!" } } } })
    eq(reply, nil); eq(code, "invalid")
    reply, code = session:request({ op = "submit", to = { "bob@b.craft" }, message = { subject = "a\nb" } })
    eq(reply, nil); eq(code, "invalid")
  end)
end)

test("a full-size message with quotes and accents survives both servers", function()
  local body = ("caf\195\169 \"x\"\n"):rep(2500)
  send("alice@a.craft", { to = "bob@b.craft", subject = "Big one", body = body })
  eq(await("bob@b.craft", "inbox", "Big one", 30).body, body)
end)

test("unknown recipients and unknown domains bounce to the sender", function()
  send("alice@a.craft", { to = "ghost@b.craft", subject = "To a ghost", body = "boo" })
  local bounce = await("alice@a.craft", "inbox", "Undelivered: To a ghost", 30)
  eq(bounce.from, "mailer-daemon@a.craft")
  truthy(bounce.body:find("ghost@b.craft: no such user", 1, true), bounce.body)
  send("alice@a.craft", { to = "x@nowhere.craft", subject = "To nowhere", body = "x" })
  truthy(await("alice@a.craft", "inbox", "Undelivered: To nowhere", 30).body:find("no MX record", 1, true))
end)

test("a server which never answers bounces after expiry", function()
  send("alice@a.craft", { to = "x@down.craft", subject = "Into the dark", body = "x" })
  sleep(5)
  eq(#find("alice@a.craft", "inbox", "Undelivered: Into the dark"), 0, "bounced too early")
  local bounce = await("alice@a.craft", "inbox", "Undelivered: Into the dark", 90)
  truthy(bounce.body:find("gave up after retrying", 1, true), bounce.body)
  local _, count = await("alice@a.craft", "inbox", "Undelivered: Into the dark")
  eq(count, 1)
end)

test("a full mailbox defers delivery until there is room", function()
  send("alice@a.craft", { to = "small@b.craft", subject = "First", body = ("a"):rep(1500) })
  await("small@b.craft", "inbox", "First", 30)
  send("alice@a.craft", { to = "small@b.craft", subject = "Second", body = ("b"):rep(1500) })
  sleep(4)
  eq(#find("small@b.craft", "inbox", "Second"), 0, "delivered over quota")
  as("small@b.craft", function(session)
    local uid = truthy(session:list("inbox")).messages[1].uid
    local reply, code = session:submit({ to = "bob@b.craft", subject = "Full", body = ("c"):rep(2500) })
    eq(reply, nil); eq(code, "limit", "sending from a full mailbox")
    truthy(session:delete("inbox", uid))
    truthy(session:delete("trash", uid))
  end)
  await("small@b.craft", "inbox", "Second", 30)
end)

test("submission is rate limited per account", function()
  as("noisy@b.craft", function(session)
    for i = 1, 4 do truthy(session:submit({ to = "noisy@b.craft", subject = "n" .. i })) end
    local reply, code = session:submit({ to = "noisy@b.craft", subject = "n5" })
    eq(reply, nil); eq(code, "rate_limited")
  end)
end)

test("mail waits while the destination server is down, across a restart of the sender", function()
  step("stop-b")
  send("alice@a.craft", { to = "bob@b.craft", subject = "While you were down", body = "patience" })
  sleep(6)
  step("restart-a")
  eq(#find("alice@a.craft", "sent", "While you were down"), 1, "sent copy lost")
  step("start-b")
  local message, count = await("bob@b.craft", "inbox", "While you were down", 40)
  eq(message.body, "patience"); eq(count, 1)
  eq(#find("alice@a.craft", "inbox", "Undelivered: While you were down"), 0)
end)

test("mailboxes survive a restart, including an interrupted write", function()
  local function snapshot()
    return as("bob@b.craft", function(session)
      local out = {}
      for _, folder in ipairs({ "inbox", "sent" }) do
        for _, item in ipairs(truthy(session:list(folder)).messages) do
          out[#out + 1] = folder .. " " .. item.uid .. " " .. item.subject .. " " .. tostring(item.read)
        end
      end
      return table.concat(out, "\n")
    end)
  end
  local before = snapshot()
  truthy(before:find("Plans", 1, true))
  step("restart-b")
  eq(snapshot(), before)
end)

---------------------------------------------------------------------------- the program
local function screen(window)
  local lines = {}
  local _, h = window.getSize()
  for y = 1, h do lines[y] = window.getLine(y) end
  return table.concat(lines, "\n")
end

local function drive(width, height, args, script)
  local parent = term.current()
  local view = window.create(parent, 1, 1, width, height, true)
  term.redirect(view)
  local ui = {}
  local exited = false
  function ui.see(text, timeout)
    local deadline = os.clock() + (timeout or 20)
    while not screen(view):find(text, 1, true) do
      if os.clock() > deadline then error("never saw '" .. text .. "' on screen:\n" .. screen(view), 0) end
      sleep(0.1)
    end
    sleep(0.1)
  end
  function ui.screen() return screen(view) end
  function ui.key(name) os.queueEvent("key", keys[name], false) end
  function ui.char(c) os.queueEvent("char", c) end
  function ui.paste(text) os.queueEvent("paste", text) end
  function ui.exited()
    local deadline = os.clock() + 15
    while not exited do
      if os.clock() > deadline then error("the program did not quit:\n" .. screen(view), 0) end
      sleep(0.1)
    end
  end
  local ok, err = pcall(parallel.waitForAll,
    function()
      shell.run("mailbox", table.unpack(args))
      exited = true
    end,
    function() script(ui) end)
  term.redirect(parent)
  if not ok then error(err, 0) end
end

local function write(path, data)
  local handle = fs.open(path, "wb")
  handle.write(data)
  handle.close()
end

local function contents(path)
  local handle = fs.open(path, "rb")
  local data = handle.readAll()
  handle.close()
  return data
end

test("pocket screen: log in, write with attachment, send", function()
  write("/notes.txt", "from my pocket\n")
  drive(26, 20, {}, function(ui)
    ui.see("Mail: log in")
    ui.paste("alice@a.craft"); ui.key("enter")
    ui.paste("oops"); ui.key("enter")
    ui.see("[denied]")
    ui.paste("alice-secret"); ui.key("enter")
    ui.see("Inbox")
    ui.see("c:write")
    ui.see("q:quit")
    ui.char("c")
    ui.see("New message")
    ui.paste("bob@b.craft"); ui.key("enter")
    ui.paste("From the pocket"); ui.key("enter")
    ui.paste("first linX")
    ui.key("backspace"); ui.char("e")
    ui.key("enter")
    ui.paste("a second line which is long enough to wrap on a pocket screen")
    ui.key("up"); ui.key("up"); ui.key("up"); ui.key("home"); ui.paste("> ")
    ui.see("> first line")
    ui.key("leftCtrl"); ui.char("a")
    ui.see("File to attach")
    ui.paste("/notes.txt"); ui.key("enter")
    ui.see("Att: notes.txt")
    ui.key("leftCtrl"); ui.char("s")
    ui.see("Sent.")
    ui.char("q")
    ui.exited()
  end)
  local message = await("bob@b.craft", "inbox", "From the pocket", 30)
  eq(message.body, "> first line\na second line which is long enough to wrap on a pocket screen")
  eq(mail.base64Decode(message.attachments[1].data), "from my pocket\n")
  local saved = truthy(mail.loadAccount())
  eq(saved.address, "alice@a.craft"); truthy(saved.login.verifier)
  truthy(not contents("/.trunkline/mail.cfg"):find("alice-secret", 1, true), "password stored in the clear")
end)

test("pocket screen: read, save an attachment to a chosen path, reply, delete", function()
  drive(26, 20, {}, function(ui)
    ui.see("Inbox")
    ui.key("enter")
    ui.see("inbox 1/")
    -- Find the reply with the attachment in the list.
    local target
    as("alice@a.craft", function(session)
      for i, item in ipairs(truthy(session:list("inbox")).messages) do
        if item.subject == "Re: Plans" then target = i end
      end
    end)
    for _ = 2, truthy(target) do ui.key("down") end
    ui.key("enter")
    ui.see("From: bob@b.craft")
    for _, label in ipairs({ "r:reply", "a:all", "f:forward", "d:delete", "m:move", "u:unread", "s:save", "b:back" }) do
      ui.see(label, 2)
    end
    ui.char("s")
    ui.see("downloads/reply.txt")
    truthy(not fs.exists("/downloads/reply.txt"), "saved before asking")
    ui.key("enter")
    ui.see("Saved /downloads/reply")
    ui.char("s")
    ui.see("downloads/reply.txt")
    for _ = 1, 40 do ui.key("backspace") end
    ui.paste("mine/copy.txt"); ui.key("enter")
    ui.see("Saved /mine/copy.txt")
    ui.char("r")
    ui.see("New message")
    ui.see("Su: Re: Plans")
    ui.paste("thanks bob")
    ui.key("leftCtrl"); ui.char("s")
    ui.see("Sent.")
    ui.char("d")
    ui.see("Moved to trash.")
    ui.char("b")
    ui.see("Inbox")
    ui.char("q")
    ui.exited()
  end)
  eq(contents("/downloads/reply.txt"), "the answer is yes\n")
  eq(contents("/mine/copy.txt"), "the answer is yes\n")
  local reply = await("bob@b.craft", "inbox", "Re: Plans", 30)
  truthy(reply.body:find("thanks bob", 1, true))
  eq(#find("alice@a.craft", "trash", "Re: Plans"), 1)
end)

test("computer screen: saved login, forward, sent folder, log out", function()
  drive(51, 19, {}, function(ui)
    ui.see("Inbox")
    ui.key("down"); ui.key("enter")
    ui.see("sent 1/")
    for _, label in ipairs({ "c:write", "d:delete", "n:next", "p:prev", "r:refresh", "b:back" }) do ui.see(label, 2) end
    ui.see("Re: Plans")
    ui.key("enter")
    ui.see("To: bob@b.craft")
    ui.char("f")
    ui.see("Su: Fwd: Re: Plans")
    ui.paste("carol@a2.craft"); ui.key("tab"); ui.key("tab")
    ui.key("leftCtrl"); ui.key("enter")
    ui.see("Sent.")
    ui.char("b")
    ui.see("sent 1/")
    ui.char("c")
    ui.see("New message")
    ui.paste("x@b.craft")
    ui.key("leftCtrl"); ui.char("c")
    ui.see("Discard this message?")
    ui.char("y")
    ui.see("sent 1/")
    ui.char("b")
    ui.see("Log out")
    ui.key("down"); ui.key("down"); ui.key("down"); ui.key("down")
    ui.see(">Log out")
    ui.key("enter")
    ui.see("Logged out.")
    ui.key("down"); ui.key("down"); ui.key("down"); ui.key("down")
    ui.see("< Quit >")
    ui.key("enter")
    ui.exited()
  end)
  eq(mail.loadAccount().login, nil)
  await("carol@a2.craft", "inbox", "Fwd: Re: Plans")
end)

---------------------------------------------------------------------------- codes by mail
test("'mail login' saves the account which sends sign-in codes", function()
  local verify = require("trunkline.verify")
  local function output(...)
    local old = term.current()
    local window_ = window.create(old, 1, 1, 51, 19, false)
    term.redirect(window_)
    shell.run("mail", ...)
    term.redirect(old)
    return screen(window_)
  end
  output("forget")
  eq(mail.loadAccount(), nil)
  local ok, code, message = verify.start("carol@a2.craft", { name = "the test door" })
  eq(ok, nil); eq(code, "not_found")
  truthy(message:find("mail login", 1, true), message)

  local said
  parallel.waitForAll(function() said = output("login", "alice@a.craft") end, function()
    sleep(0.5)
    os.queueEvent("paste", "alice-secret")
    os.queueEvent("key", keys.enter, false)
  end)
  truthy(said:find("Logged in.", 1, true), said)
  truthy(not contents("/.trunkline/mail.cfg"):find("alice-secret", 1, true), "password stored in the clear")
  truthy(output("status"):find("alice@a.craft", 1, true))

  local id = truthy(verify.start("bob@b.craft", { name = "the test door" }))
  local got
  local deadline = os.clock() + 30
  while not got do
    as("bob@b.craft", function(session)
      for _, item in ipairs(truthy(session:list("inbox")).messages) do
        if item.subject:find("the test door", 1, true) then got = truthy(session:fetch("inbox", item.uid)) end
      end
    end)
    if not got then
      truthy(os.clock() < deadline, "the code never arrived")
      sleep(0.5)
    end
  end
  local digits = truthy(got.subject:match("^(%d%d%d%d%d%d) is your code"), got.subject)
  eq(verify.check(id, digits), true)
  output("forget")
  eq(mail.loadAccount(), nil)
end)
