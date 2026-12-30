-- A visitor of the locker site: what a person presses on the phone.
local net = require("trunkline.net")
local http = require("trunkline.http")

waitUntil("an address", function() return net.localAddress() ~= nil end, 60)
local udp = assert(net.udp(9001))
local address

local function hear()
  local _, _, data = udp:receive(2)
  if type(data) ~= "string" then return nil end
  local step, served, at = tostring(data):match("^(%S+) (%d+) (%S+)$")
  return step, tonumber(served), at
end

local seen = 0
local function start(step)
  local deadline = os.clock() + 90
  udp:send(address, 9000, step)
  while true do
    local got, served, at = hear()
    if got == step and served > seen then
      seen, address = served, at
      break
    end
    assert(os.clock() < deadline, "the server never came back with " .. step)
  end
end

local jar
local function ask(method, url, form)
  local response, code, message = http.request({ url = url, method = method, jar = jar, timeout = 20,
    body = form and http.buildQuery(form) or nil,
    headers = form and { ["Content-Type"] = "application/x-www-form-urlencoded" } or nil })
  if not response then error(method .. " " .. url .. ": " .. tostring(code) .. " " .. tostring(message), 2) end
  return response
end

local function token(body) return (assert(body:match('name="_token" value="(%x+)"'), "no token in " .. body)) end

local function lacks(text, needle)
  if text:find(needle, 1, true) then error("should not have '" .. needle .. "' in:\n" .. text, 2) end
end

do -- the first word from the server
  local got, served, at = hear()
  while not got do got, served, at = hear() end
  address, seen = at, served
end

local KEY = "ABCDEFGH23456789JKMNPQRS"
local lockerSite = "https://locker.craft"
local book = assert(require("trunkline.locker").connect("192.168.1.200", KEY))

local function signInToLocker()
  jar = http.cookieJar()
  local page = ask("GET", lockerSite .. "/signin")
  return ask("POST", lockerSite .. "/signin",
    { _token = token(page.body), name = "alex", password = "locker-pass-1" })
end

test("the locker site shows a stranger nothing and does nothing for them", function()
  start("locker")
  jar = http.cookieJar()
  local page = ask("GET", lockerSite .. "/")
  eq(page.url, lockerSite .. "/signin")
  lacks(page.body, "Slot 1")
  lacks(page.body, "Apple")
  lacks(page.body, KEY)
  local after = ask("POST", lockerSite .. "/slot", { _token = token(page.body), slot = "2" })
  eq(after.url, lockerSite .. "/signin")
  eq(assert(book.slots())[2].used, false, "no code was made")
  eq(ask("GET", lockerSite .. "/join").status, 404)
end)

test("the owner sees the slots and what they hold", function()
  local page = signInToLocker()
  contains(page.body, "Slot 1 (free): 3 Apple")
  contains(page.body, "Slot 6 (free): Empty")
  lacks(page.body, KEY)
  lacks(page.body, "Make free")
end)

test("a new code is shown once and works at the locker's book", function()
  local page = ask("GET", lockerSite .. "/")
  local after = ask("POST", lockerSite .. "/slot", { _token = token(page.body), slot = "2" })
  local code = assert(after.body:match("New code for slot 2: (%d%d%d%d)"), after.body)
  eq(book.find(code), 2)
  lacks(ask("GET", lockerSite .. "/").body, code)
end)

test("an empty slot is made free and a full one is not", function()
  local page = ask("GET", lockerSite .. "/")
  contains(page.body, "Make free")
  local freed = ask("POST", lockerSite .. "/slot", { _token = token(page.body), slot = "2", free = "1" })
  contains(freed.body, "Slot 2 is free.")
  eq(assert(book.slots())[2].used, false)
  local full = ask("POST", lockerSite .. "/slot", { _token = token(freed.body), slot = "1" })
  local refused = ask("POST", lockerSite .. "/slot",
    { _token = token(full.body), slot = "1", free = "1" })
  contains(refused.body, "Not done: take the things out first.")
  eq(assert(book.slots())[1].used, true)
end)

test("a locker which does not answer gives a readable page", function()
  start("gone")
  local page = signInToLocker()
  eq(page.status, 200)
  contains(page.body, "Not now: the locker does not answer.")
  contains(page.body, "Try again")
  lacks(page.body, KEY)
end)
