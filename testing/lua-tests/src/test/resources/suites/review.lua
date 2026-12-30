-- One case for each fault found in the review of 1.3.
local http = require("trunkline.http")
local web = require("trunkline.web")
local pay = require("biz.pay")
local hooks = require("trunkline.hooks")
local store = require("trunkline.store")
local members = require("accounts.members")

local function shop(data, receipts)
  return pay.new({ bank = "bank.craft", account = "shop", data = data,
    fetch = function(url)
      sleep(0.1)
      local ref, kind = url:match("order=(%x+)"), url:match("kind=(%a+)") or "receipt"
      local key = kind .. " " .. ref
      return receipts[key] and { status = 200, body = key } or { status = 404 }
    end,
    verify = function(body, purpose)
      sleep(0.1)
      return purpose == body:match("^%a+") and receipts[body] or nil, "bank.craft"
    end })
end

test("two requests at once are handed one paid order once", function()
  local receipts = {}
  local own = shop("/srv/rev1", receipts)
  local order = own:request(5, { back = "https://shop.craft/paid", buyer = "me" })
  receipts["receipt " .. order.ref] = { order = order.ref, to = "shop", amount = 5 }
  local handed = 0
  local function claim() if own:claim(order.ref) then handed = handed + 1 end end
  parallel.waitForAll(claim, claim)
  eq(handed, 1, "claims which gave the order")
end)

test("a refunded order is not handed over", function()
  local receipts = {}
  local own = shop("/srv/rev2", receipts)
  local order = own:request(5, { back = "https://shop.craft/paid", buyer = "me" })
  receipts["receipt " .. order.ref] = { order = order.ref, to = "shop", amount = 5 }
  eq(own:check(order.ref).state, "paid")
  receipts["refund " .. order.ref] = { order = order.ref, to = "shop", amount = 5 }
  local none, code = own:claim(order.ref)
  eq(none, nil)
  eq(code, "refunded")
end)

local config = members.defaults()
config.domain, config.host, config.data, config.iterations = "a.craft", "members.a.craft", "/srv/revm", 1

test("an invitation for a name ends with the account it was made for", function()
  local db = members.open(config)
  assert(db:add({ name = "boss", password = "secret99" }))
  local first, second = db:invite({ name = "ada" }), db:invite({ name = "ada" })
  truthy(db:accept(first, nil, "secret99", "c1"))
  eq(db:accept(second, nil, "stolen99", "c2"), nil, "a second code after joining")
  local old = db:invite({ name = "bea" })
  assert(db:remove("bea", "delete"))
  assert(db:add({ name = "bea", roles = { "owner" } }))
  eq(db:accept(old, nil, "stolen99", "c3"), nil, "a code of an earlier member")
  assert(db:add({ name = "sue", roles = { "staff" } }))
  assert(db:add({ name = "stan", password = "secret99", roles = { "staff" } }))
  local text, code = db:invite({ name = "sue" }, "stan")
  eq(text, nil, "staff may not take a code for staff")
  eq(code, "denied")
end)

test("a flood of visitors without cookies signs nobody out", function()
  local sessions = web.sessions({ name = "rev", max = 4 })
  local function response() return { setCookie = function() end } end
  local request = { cookies = {} }
  local signed = sessions:renew(sessions:get(request, response()), request, response())
  for _ = 1, 20 do sessions:get({ cookies = {} }, response()) end
  eq(sessions:peek(request), signed)
end)

test("a suspended member's name cannot be taken by a local account", function()
  local App = require("trunkline.app")
  local app = App.new({ name = "rev", signup = true,
    members = { active = function() return nil end, taken = function(_, name) return name == "sam" end } })
  app:get("/reg", function(c)
    local ok = c:register(c.request.query.name, "secret99")
    c.response:send(ok and "made" or "refused")
  end)
  local server = http.server({ default = { root = "/www/none", handlers = { ["/reg"] = app:handler() } },
    rate = false })
  local function register(name)
    return server:process({ method = "GET", host = "a.craft", path = "/reg", queryString = "name=" .. name,
      body = "", headers = {}, remoteAddress = "10.0.0.9" }).body
  end
  eq(register("sam"), "refused")
  eq(register("tom"), "made")
end)

test("a repeated event waits while the first is still being worked on", function()
  hooks.DIR = "/srv/rev-hooks"
  local key, ran, answers = hooks.key(), 0, {}
  local receiver = hooks.receiver(key, function() ran = ran + 1 sleep(0.2) end)
  local time = tostring(math.floor(os.epoch("utc") / 1000))
  local function deliver()
    local response = { setHeader = function() end }
    function response:send() answers[#answers + 1] = self.status end
    receiver({ method = "POST", body = "{}", headers = { ["x-trunkline-id"] = "ab", ["x-trunkline-time"] = time,
      ["x-trunkline-event"] = "order",
      ["x-trunkline-signature"] = hooks.signature(key, "ab", time, "order", "{}") } }, response)
  end
  parallel.waitForAll(deliver, deliver)
  eq(ran, 1, "times the work ran")
  table.sort(answers)
  eq(table.concat(answers, " "), "200 503")
end)
