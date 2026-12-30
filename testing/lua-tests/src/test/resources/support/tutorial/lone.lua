-- The rough edges a follower of the tutorial met, on one computer behind a home router with no line.
local net = require("trunkline.net")
local http = require("trunkline.http")
local registry = require("trunkline.registry")

waitUntil("an address", function() return net.localAddress() ~= nil end, 60)
local me = net.localAddress()

local function points(domain)
  local reply = assert(registry.info(domain))
  for _, rr in ipairs(reply.records or {}) do
    if rr.n == domain and rr.t == "A" then return rr.a end
  end
end

test("netsetup offers to point a name here on a home router with no line", function()
  drive({ "netsetup" }, function(screen)
    screen.answer("Set a fixed address?", "n")
    screen.answer("Name (blank", "base.craft")
    screen.answer("Point it here?", "")
    screen.waitFor("base.craft -> " .. me)
  end)
  eq(points("base.craft"), me)
end)

test("netsetup says what to type when the name is left", function()
  drive({ "netsetup" }, function(screen)
    screen.answer("Set a fixed address?", "n")
    screen.answer("Name (blank", "other.craft")
    screen.answer("Point it here?", "n")
    screen.waitFor("domain set other.craft @ A")
    screen.waitFor("  " .. me)
  end)
  eq(points("other.craft"), nil)
end)

local function put(path, text)
  local h = assert(fs.open(path, "w"))
  h.write(text)
  h.close()
end

local function log()
  return table.concat(require("trunkline.service").tail("webd", 500) or {}, "\n")
end

local function times(text, needle)
  local count, at = 0, 1
  while true do
    local from, to = text:find(needle, at, true)
    if not from then return count end
    count, at = count + 1, to + 1
  end
end

local function get(path)
  return assert(http.request({ url = "http://" .. me .. path, timeout = 20 }))
end

test("webd says what hides the site program, and shows errors in the service log", function()
  fs.makeDir("/www/app")
  put("/www/index.html", "<h1>It works</h1>")
  put("/www/app/_site.lua", [[return function(request)
  error(request.path == "/a" and "boom" or "boom " .. request.path)
end]])
  contains(output("service", "enable", "webd"), "Enabled webd.")
  waitUntil("webd", function() return log():find("hides", 1, true) end, 30)
  eq(times(log(), "/www/index.html hides /www/app/_site.lua at /"), 1)
  eq(get("/a").status, 500)
  eq(get("/a").status, 500)
  waitUntil("the error", function() return log():find("boom", 1, true) end, 10)
  sleep(1)
  eq(times(log(), "error in /a: /www/app/_site.lua:2: boom"), 1)
  for i = 1, 12 do get("/b" .. i) end
  waitUntil("the limit", function() return log():find("More errors", 1, true) end, 10)
  sleep(1)
  eq(times(log(), "error in "), 5)
  eq(times(log(), "More errors: see the log."), 1)
end)
