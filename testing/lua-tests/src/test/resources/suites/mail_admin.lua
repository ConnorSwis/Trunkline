assert(trunkline.configure("eth0", { mode = "static", address = "10.9.0.1/24" }))
local mail = require("trunkline.mail")
local mailserver = require("mailer.server")
local store = require("trunkline.store")

local function config() return truthy(mailserver.loadConfig("/etc/maild.cfg")) end
local function maild(...) truthy(shell.run("maild", ...)) end

local function message(n, size)
  return { id = "m" .. n .. "@one.craft", date = 1000 + n, from = "ben@two.craft", to = { "ann@one.craft" },
    subject = "s" .. n, body = ("x"):rep(size or 10), headers = {}, attachments = {} }
end

test("addresses, names, base64 and encoding", function()
  eq(mail.parseAddress(" Alice@Acme.CRAFT "), "alice@acme.craft")
  for _, bad in ipairs({ "a", "@b.craft", "a@", "a@b", "a..b@c.craft", ".a@c.craft", "a/b@c.craft", "a@c_d.craft",
      "a b@c.craft", ("x"):rep(33) .. "@c.craft" }) do
    eq(mail.parseAddress(bad), nil, bad)
  end
  eq(#mail.parseRecipients("a@x.craft, b@x.craft; a@x.craft"), 2)
  eq(mail.safeName("../../startup.lua"), "startup.lua")
  eq(mail.safeName("..\\..\\x"), "x")
  eq(mail.safeName(".."), "attachment")
  eq(mail.safeName("/"), "attachment")
  eq(mail.safeName("a b\0c"), "a_b_c")
  for n = 0, 7 do
    local data = ("\0\255\1abc?"):sub(1, n)
    eq(mail.base64Decode(mail.base64Encode(data)), data, "length " .. n)
  end
  eq(mail.base64Encode("Man"), "TWFu"); eq(mail.base64Encode("Ma"), "TWE=")
  eq(mail.base64Decode("abc"), nil); eq(mail.base64Decode("a==="), nil)
  eq(mail.truncate("a\195\169b", 2), "a"); eq(mail.truncate("abc", 9), "abc")
  local value = { s = "q\"\\\n\1 caf\195\169", n = 3, list = { true, false }, empty = require("trunkline.json").array({}) }
  local back = require("trunkline.json").decode(mail.encode(value))
  eq(back.s, value.s); eq(back.n, 3); eq(back.list[2], false); eq(next(back.empty), nil)
  truthy(not mail.encode(value):find("\n", 1, true))
end)

test("init, users and passwords", function()
  maild("init", "one.craft")
  maild("domain", "add", "two.craft")
  maild("adduser", "ann@one.craft", "pass-ann")
  maild("adduser", "ben@two.craft", "pass-ben")
  eq(table.concat(mailserver.users(config()), " "), "ann@one.craft ben@two.craft")
  local ok, code = mailserver.addUser(config(), "ann@one.craft", "other")
  eq(ok, nil); eq(code, "exists")
  ok, code = mailserver.addUser(config(), "x@elsewhere.craft", "other")
  eq(code, "not_found")
  ok, code = mailserver.addUser(config(), "mailer-daemon@one.craft", "other")
  eq(code, "invalid")
  ok, code = mailserver.addUser(config(), "cy@one.craft", "abc")
  eq(code, "invalid")
  local before = mailserver.account(config(), "ann@one.craft").verifier
  maild("passwd", "ann@one.craft", "new-password")
  truthy(mailserver.account(config(), "ann@one.craft").verifier ~= before)
  local stored = store.read("/srv/maild/users/one.craft/ann/account")
  truthy(not stored:find("new-password", 1, true), "password stored in the clear")
end)

test("a password can be typed at the prompt instead of the command line", function()
  parallel.waitForAll(
    function() shell.run("maild", "adduser", "dee@one.craft") end,
    function()
      for _ = 1, 2 do
        sleep(0.5)
        os.queueEvent("paste", "typed-secret")
        os.queueEvent("key", keys.enter, false)
      end
    end)
  local record = truthy(mailserver.account(config(), "dee@one.craft"), "no account")
  local auth = require("trunkline.auth")
  local verifier = truthy(auth.verifier("typed-secret", trunkline.crypto.fromHex(record.salt), record.iterations))
  eq(trunkline.crypto.toHex(verifier), record.verifier)
  maild("deluser", "dee@one.craft")
end)

test("a bounce which cannot be stored yet is kept, not lost", function()
  fs.makeDir("/srv/maild/queue")
  local c = config()
  c.maxMessages = -8
  local now = math.floor(os.epoch("utc") / 1000)
  local entry = { from = "ann@one.craft", to = { "nobody@one.craft" }, created = now, attempts = 0, next = 0 }
  store.writeAtomic("/srv/maild/queue/1-ghi", mail.encode(entry) .. "\n" .. mail.encode(message(11)))
  mailserver.process(c, "1-ghi", function() end)
  eq(#mailserver.queue(c), 1, "the message was dropped")
  mailserver.process(config(), "1-ghi", function() end)
  eq(#mailserver.queue(config()), 0)
  local list = mailserver.list(config(), "ann@one.craft", "inbox")
  eq(list[1].subject, "Undelivered: s11")
  eq(list[1].from, "mailer-daemon@one.craft")
  -- Leave the mailbox as it was found.
  truthy(mailserver.delete(config(), "ann@one.craft", "inbox", list[1].uid))
  truthy(mailserver.delete(config(), "ann@one.craft", "trash", list[1].uid))
end)

test("aliases follow each other without looping", function()
  maild("alias", "add", "boss@one.craft", "ann@one.craft")
  maild("alias", "add", "all@one.craft", "boss@one.craft", "ben@two.craft")
  eq(table.concat(mailserver.expand(config(), "all@one.craft"), " "), "ann@one.craft ben@two.craft")
  local raw = store.readTable("/etc/maild.cfg")
  raw.aliases["loop@one.craft"] = { "pool@one.craft" }
  raw.aliases["pool@one.craft"] = { "loop@one.craft" }
  store.writeTable("/etc/maild.cfg", raw)
  eq(#mailserver.expand(config(), "loop@one.craft"), 0)
  maild("alias", "remove", "loop@one.craft")
  maild("alias", "remove", "pool@one.craft")
  eq(config().aliases["loop@one.craft"], nil)
  maild("alias", "list")
end)

test("quota, message count and repeated delivery", function()
  maild("quota", "ann@one.craft", "4000")
  eq(mailserver.quota(config(), "ann@one.craft"), 4000)
  local c = config()
  local uid = truthy(mailserver.put(c, "ann@one.craft", message(1, 1500)))
  eq(mailserver.put(c, "ann@one.craft", message(1, 1500)), 0, "stored twice")
  truthy(mailserver.put(c, "ann@one.craft", message(2, 1500)))
  local ok, code, _, permanent = mailserver.put(c, "ann@one.craft", message(3, 1500))
  eq(ok, nil); eq(code, "limit"); eq(permanent, false)
  ok, code, _, permanent = mailserver.put(c, "ann@one.craft", message(4, 5000))
  eq(permanent, true)
  truthy(mailserver.put(c, "ann@one.craft", message(5, 500), { bounce = true }), "a bounce has reserved room")
  local list, total = mailserver.list(c, "ann@one.craft", "inbox")
  eq(total, 3); eq(list[1].subject, "s5"); eq(list[3].uid, uid)
  maild("quota", "ann@one.craft", "default")
  c.maxMessages = 3
  ok, code = mailserver.put(c, "ann@one.craft", message(6))
  eq(code, "limit")
end)

test("interrupted writes are repaired", function()
  local dir = "/srv/maild/users/one.craft/ann/inbox"
  local names = fs.list(dir)
  local total = #names
  fs.move(fs.combine(dir, names[1]), fs.combine(dir, "." .. names[1] .. ".bak"))
  local half = fs.open(fs.combine(dir, ".0000000099-abc.tmp"), "w")
  half.write("{half")
  half.close()
  local _, count = mailserver.list(config(), "ann@one.craft", "inbox")
  eq(count, total)
  truthy(not fs.exists(fs.combine(dir, ".0000000099-abc.tmp")))
  truthy(fs.exists(fs.combine(dir, names[1])))
end)

test("the header index follows the files and is rebuilt", function()
  local c = config()
  local index = "/srv/maild/users/one.craft/ann/inbox.index"
  local dir = "/srv/maild/users/one.craft/ann/inbox"
  local list, total = mailserver.list(c, "ann@one.craft", "inbox")
  truthy(fs.exists(index), "no index")
  -- Reading a message rewrites its file; the listing must not keep the old line.
  local uid
  for _, summary in ipairs(list) do
    if not summary.read then uid = summary.uid end
  end
  truthy(uid, "an unread message")
  local unread = mailserver.folders(c, "ann@one.craft")[1].unread
  truthy(mailserver.fetch(c, "ann@one.craft", "inbox", uid))
  eq(mailserver.folders(c, "ann@one.craft")[1].unread, unread - 1)
  truthy(mailserver.mark(c, "ann@one.craft", "inbox", uid, false))
  eq(mailserver.folders(c, "ann@one.craft")[1].unread, unread)
  -- A damaged or lost index costs nothing but reading the files again.
  local handle = fs.open(index, "w")
  handle.write("nonsense\n0000000001-x 5 {half")
  handle.close()
  local again, count = mailserver.list(c, "ann@one.craft", "inbox")
  eq(count, total)
  eq(#again, #list)
  eq(again[1].subject, list[1].subject)
  eq(#fs.list(dir), total, "the index is not in the folder")
end)

test("a full disk refuses new mail and keeps what is there", function()
  local c = config()
  local _, before = mailserver.list(c, "ann@one.craft", "inbox")
  c.reserve = fs.getFreeSpace(c.data) + 1
  local ok, code, _, permanent = mailserver.put(c, "ann@one.craft", message(30))
  eq(ok, nil); eq(code, "storage_full"); eq(permanent, false)
  local _, after = mailserver.list(c, "ann@one.craft", "inbox")
  eq(after, before)
end)

test("queue inspection, flush and drop", function()
  eq(#mailserver.queue(config()), 0)
  local entry = { from = "ann@one.craft", to = { "x@far.craft" }, created = math.floor(os.epoch("utc") / 1000),
    attempts = 2, next = 4000000000, error = "host is down" }
  fs.makeDir("/srv/maild/queue")
  store.writeAtomic("/srv/maild/queue/1-abc", mail.encode(entry) .. "\n" .. mail.encode(message(9)))
  maild("queue")
  eq(mailserver.queue(config())[1].next, 4000000000)
  maild("flush")
  eq(mailserver.queue(config())[1].next, 0)
  local ok, code = mailserver.dequeue(config(), "../secret")
  eq(ok, nil); eq(code, "invalid")
  maild("queue", "drop", "1-abc")
  eq(#mailserver.queue(config()), 0)
end)

test("an undeliverable bounce is dropped, never bounced again", function()
  fs.makeDir("/srv/maild/queue")
  local entry = { from = "", to = { "nobody@one.craft" }, created = 0, attempts = 0, next = 0 }
  store.writeAtomic("/srv/maild/queue/1-def", mail.encode(entry) .. "\n" .. mail.encode(message(10)))
  local logged = {}
  mailserver.process(config(), "1-def", function(line) logged[#logged + 1] = line end)
  eq(#mailserver.queue(config()), 0)
  truthy(table.concat(logged, "\n"):find("dropped undeliverable bounce", 1, true))
end)

test("deleting a user and a domain", function()
  maild("deluser", "ben@two.craft")
  eq(mailserver.account(config(), "ben@two.craft"), nil)
  truthy(not fs.exists("/srv/maild/users/two.craft/ben"))
  maild("domain", "remove", "two.craft")
  eq(table.concat(config().domains, " "), "one.craft")
  maild("users")
  maild("domain")
  maild("check")
end)

test("help and mistakes are readable on a pocket screen", function()
  local parent = term.current()
  local view = window.create(parent, 1, 1, 26, 20, true)
  term.redirect(view)
  local ok = pcall(function()
    shell.run("maild", "--help")
    shell.run("mailbox", "--help")
    shell.run("mail", "--help")
    shell.run("maild", "adduser", "nonsense@")
    shell.run("maild", "frobnicate")
    shell.run("mailbox", "not-an-address")
    shell.run("mail", "login", "not-an-address")
  end)
  term.redirect(parent)
  truthy(ok)
  local text = {}
  for y = 1, 20 do text[y] = view.getLine(y) end
  truthy(table.concat(text, "\n"):find("Next:", 1, true), table.concat(text, "\n"))
end)
