-- The other computer of a wiki guide: does what the page says a reader does, and checks what it says they see.
local net = require("trunkline.net")
local http = require("trunkline.http")
local json = require("trunkline.json")

waitUntil("an address", function() return net.localAddress() ~= nil end, 60)
local server
if CASE ~= "doors" and CASE ~= "load" and CASE ~= "sale" then
  local udp = assert(net.udp(9001))
  local deadline = os.clock() + 90
  repeat
    local _, _, data = udp:receive(2)
    server = data
    assert(os.clock() < deadline, "the server never spoke")
  until server
  udp:close()
  -- The members server and the web server come up one after the other, with two certificates to load.
  sleep(CASE == "members" and 25 or 3)
end

local jar = http.cookieJar()
local function ask(method, url, form)
  local response, code, message = http.request({ url = url, method = method, jar = jar, timeout = 20,
    body = form and http.buildQuery(form) or nil,
    headers = form and { ["Content-Type"] = "application/x-www-form-urlencoded" } or nil })
  if not response then error(method .. " " .. url .. ": " .. tostring(code) .. " " .. tostring(message), 2) end
  return response
end
local function token(body) return (assert(body:match('name="_token" value="(%x+)"'), "no token in " .. body)) end

if CASE == "web" then
  local root = "http://" .. server
  test("the guestbook asks a visitor to sign in", function()
    local page = ask("GET", root .. "/")
    contains(page.body, "<h1>Guestbook</h1>")
    contains(page.body, "to leave a note.")
    contains(ask("GET", root .. "/about").body, "Today is day")
    local lost = ask("GET", root .. "/nothing")
    eq(lost.status, 404)
    contains(lost.body, "Nothing here")
    eq(ask("GET", root .. "/app/_site.lua").status, 404)
  end)
  test("an account, a note, and the note shown escaped", function()
    local join = ask("GET", root .. "/join")
    local page = ask("POST", root .. "/join", { _token = token(join.body), name = "alex", password = "long-secret-1" })
    contains(page.body, "Sign out")
    local after = ask("POST", root .. "/", { _token = token(page.body), text = "<b>ore</b>" })
    contains(after.body, "Thank you.")
    contains(after.body, "alex: &lt;b&gt;ore&lt;/b&gt;")
    eq(ask("POST", root .. "/", { text = "x" }).status, 403)
  end)
elseif CASE == "app" then
  test("the manifest and the page are served over https", function()
    local manifest = ask("GET", "https://acme.craft/.well-known/trunkline-app.json")
    local value = assert(json.decode(manifest.body))
    eq(value.name, "Phone list")
    eq(value.manifest, 1)
    contains(ask("GET", "https://acme.craft/").body, "<phone-list of=\"contacts\">")
    contains(ask("GET", "https://acme.craft/icon.nfp").body, "eeee")
  end)
elseif CASE == "notices" then
  local c = trunkline.crypto
  local site = "https://acme.craft"

  local function phone()
    local seed, public = c.ed25519KeyPair()
    return { seed = seed, key = c.toHex(public) }
  end

  local function sign(p, op, counter, body)
    local notify = require("trunkline.notify")
    return c.toHex(c.ed25519Sign(p.seed, notify.message("acme.craft", op, counter, body)))
  end

  local function send(op, message)
    local response = http.request({ url = site .. "/.trunkline/notify/" .. op, method = "POST",
      body = json.encode(message), headers = { ["Content-Type"] = "application/json" } })
    return json.decode(response.body)
  end

  local function join(name, password)
    local form = ask("GET", site .. "/join")
    return ask("POST", site .. "/join", { _token = token(form.body), name = name, password = password })
  end

  test("the site is secure and installable", function()
    contains(join("alex", "long-secret-1").body, '<a href="trunkline:install">Install this app</a>')
    local manifest = json.decode(ask("GET", site .. "/.well-known/trunkline-app.json").body)
    eq(manifest.name, "Bell")
    eq(manifest.version, "1")
    eq(manifest.permissions[1], "notify")
  end)

  test("a ring sends a notice to the other account", function()
    local link = ask("GET", site .. "/phone").body
    local code = assert(link:match("trunkline:notify%?code=(%w+)"), link)
    local p = phone()
    local reply = send("subscribe", { code = code, key = p.key,
      sig = sign(p, "subscribe", 0, code .. "\n" .. p.key) })
    eq(reply.ok, true, tostring(reply.code))

    jar = http.cookieJar()
    local joined = join("sam", "long-secret-2")
    contains(ask("POST", site .. "/ring", { _token = token(joined.body) }).body, "Sent.")

    local body = "{}"
    local pending = send("pending", { link = reply.link, counter = 1, body = body,
      sig = sign(p, "pending", 1, body) })
    eq(pending.ok, true, tostring(pending.code))
    eq(#pending.notices, 1)
    eq(pending.notices[1].title, "Ring")
    eq(pending.notices[1].body, "sam rang")
  end)
elseif CASE == "stock" then
  test("the counter adds and keeps", function()
    contains(output("/ask.lua", server, '"add 5"'), "Stock: 5")
    contains(output("/ask.lua", server), "Stock: 5")
  end)
elseif CASE == "greeter" then
  test("the client is greeted", function()
    contains(output("/ask.lua", server, "alex"), "Hello alex!")
  end)
elseif CASE == "members" then
  test("a member signs in to the site over https", function()
    local root = "https://acme.craft"
    contains(ask("GET", root .. "/").body, "Sign in")
    local form = ask("GET", root .. "/signin")
    local page = ask("POST", root .. "/signin", { _token = token(form.body), ["do"] = "login", name = "alex",
      password = "long-secret-1" })
    contains(page.body, "Hello Alex")
    contains(ask("GET", root .. "/members-only").body, "Only members see this.")
  end)
elseif CASE == "sale" then
  test("a sale is handed over once", function()
    contains(output("/sell.lua", "7"), "Handed over sale 7")
    contains(output("/sell.lua", "7"), "Sale 7 was handed over before")
  end)
elseif CASE == "doors" then
  test("tickets are printed and open the door once", function()
    local printed, signals = {}, {}
    local real = peripheral.find
    peripheral.find = function(kind, ...)
      if kind ~= "printer" then return real(kind, ...) end
      return { newPage = function() return true end, write = function(text) printed[#printed + 1] = text end,
        endPage = function() return true end }
    end
    local set = redstone.setOutput
    redstone.setOutput = function(side, on) signals[#signals + 1] = side .. " " .. tostring(on) end
    output("/sell.lua")
    eq(#printed, 3)
    local number = assert(printed[1]:match("^Ticket (%x%x%x%x%x%x%x%x)$"))
    drive({ "/door.lua" }, function(screen)
      screen.answer("Ticket:", number)
      waitUntil("the door", function() return #signals == 2 end)
      screen.answer("Ticket:", number)
      screen.waitFor("No.")
      screen.expectExit = true
    end)
    peripheral.find, redstone.setOutput = real, set
    eq(table.concat(signals, ","), "back true,back false")
  end)
elseif CASE == "load" then
  test("a slot is loaded and coded", function()
    local calls = {}
    local present, has, wrap = peripheral.isPresent, peripheral.hasType, peripheral.wrap
    peripheral.isPresent = function(side) return side == "left" or present(side) end
    peripheral.hasType = function(side, kind) return side == "left" or has(side, kind) end
    peripheral.wrap = function()
      return { slots = function() return { { slot = 1, used = false, items = {} } } end,
        load = function(...) calls[#calls + 1] = table.concat({ ... }, " ") return 8 end,
        setCode = function() return "4821" end }
    end
    contains(output("/load.lua"), "Slot 1 code 4821")
    peripheral.isPresent, peripheral.hasType, peripheral.wrap = present, has, wrap
    eq(calls[1], "1 right 1 8")
  end)
end
