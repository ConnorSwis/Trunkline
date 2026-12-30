online(ATTACKER, GW_EAST)
local mail = require("trunkline.mail")

local message = { id = "forged@a.craft", date = 1, subject = "Forged", body = "send me diamonds", headers = {} }

test("a forged sender domain is refused by the other server", function()
  local conn, request = raw(MAIL_B)
  eq(request({ op = "deliver", from = "alice@a.craft", to = { "bob@b.craft" }, message = message }).code, "invalid",
    "deliver before hello")
  eq(request({ op = "hello", domain = "a.craft" }).ok, true)
  local reply = request({ op = "deliver", from = "alice@a.craft", to = { "bob@b.craft" }, message = message })
  eq(reply.ok, false); eq(reply.code, "denied")
  truthy(reply.message:find("is not a mail server of a.craft", 1, true), reply.message)
  -- Nor may anyone outside claim to be the receiving server's own domain.
  reply = request({ op = "deliver", from = "bob@b.craft", to = { "bob@b.craft" }, message = message })
  eq(reply.ok, false); eq(reply.code, "denied")
  -- An empty sender is a bounce of the hello domain and is verified the same way.
  reply = request({ op = "deliver", from = "", to = { "bob@b.craft" }, message = message })
  eq(reply.ok, false); eq(reply.code, "denied")
  conn:close()
  eq(#find("bob@b.craft", "inbox", "Forged"), 0)
end)

test("a server does not relay for strangers", function()
  local conn, request = raw(MAIL_A)
  eq(request({ op = "hello", domain = "b.craft" }).ok, true)
  local reply = request({ op = "deliver", from = "bob@b.craft", to = { "alice@a.craft" }, message = message })
  eq(reply.ok, false); eq(reply.code, "denied")
  conn:close()
end)

test("malformed input gets an error and the server carries on", function()
  local function once(line)
    local conn, request = raw(MAIL_B)
    local reply = truthy(request(line), "no reply to " .. line:sub(1, 40))
    eq(reply.ok, false, line:sub(1, 40))
    conn:close()
  end
  for _, line in ipairs({ "garbage", "{", "[1,2,3]", "null", "{}", '{"op":5}', '{"op":"nope"}',
      '{"op":"hello"}', '{"op":"hello","domain":{}}', '{"op":"auth-start","account":7}',
      '{"op":"auth-start","account":"../../etc@b.craft"}', '{"op":"auth-proof","proof":[]}',
      '{"op":"deliver","to":"bob@b.craft"}', ("["):rep(2000), '{"op":"hello","domain":"\\ud800"}',
      "\255\254\0" }) do
    once(line)
  end
  local conn, request = raw(MAIL_B)
  eq(request({ op = "hello", domain = "x.craft" }).ok, true)
  for _, bad in ipairs({
      { op = "deliver" }, { op = "deliver", from = 5 }, { op = "deliver", from = "a@@b" } }) do
    local reply = request(bad)
    if not reply then break end
    eq(reply.ok, false)
  end
  conn:close()
  -- Three bad requests close the connection.
  conn, request = raw(MAIL_B)
  for _ = 1, 3 do eq(request("junk").code, "invalid") end
  eq(request("junk"), nil)
  conn:close()
  -- An endless line is cut off.
  conn = truthy(require("trunkline.net").connect(MAIL_B, 25, 10))
  conn:send(("x"):rep(70000), 5)
  local text = conn:readLine(10, 65536)
  truthy(text == nil or text:find("too_large", 1, true), tostring(text))
  conn:close()
  as("bob@b.craft", function(session) truthy(session:folders()) end)
end)

test("deliveries are rate limited per source", function()
  local conn, request = raw(MAIL_B)
  eq(request({ op = "hello", domain = "a.craft" }).ok, true)
  local limited
  for _ = 1, 70 do
    local reply = truthy(request({ op = "deliver", from = "alice@a.craft", to = { "bob@b.craft" }, message = message }))
    if reply.code == "rate_limited" then
      limited = true
      break
    end
  end
  truthy(limited, "never limited")
  conn:close()
end)

test("guessing passwords is rate limited", function()
  local codes = {}
  for i = 1, 7 do
    local session = truthy(mail.open("bob@b.craft"))
    local _, code = session:login("guess" .. i)
    codes[i] = code
    session:close()
  end
  eq(codes[1], "denied"); eq(codes[5], "denied"); eq(codes[6], "rate_limited"); eq(codes[7], "rate_limited")
  local session = truthy(mail.open("bob@b.craft"))
  local login, code = session:login("bob-secret")
  eq(login, nil); eq(code, "rate_limited")
  session:close()
end)
