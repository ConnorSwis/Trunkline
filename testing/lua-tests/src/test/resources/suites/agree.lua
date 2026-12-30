-- biz.agree with a pretend phone.
local agree = require("biz.agree")

local asked, answers
local phone = {
  ask = function(_, account, request)
    if account == "nophone" then return nil, "not_found", "no phone is linked" end
    asked[#asked + 1] = { account = account, request = request }
    return "a" .. #asked
  end,
  result = function(_, id) return answers[id] or "pending" end,
}

local ran
local function new(more)
  asked, answers, ran = {}, {}, {}
  local options = { approve = phone, run = function(p) ran[#ran + 1] = p.id return true end }
  for key, value in pairs(more or {}) do options[key] = value end
  return assert(agree.new(options))
end

local SHOWN = { title = "Pay", amount = "3 coins", to = "shop", lines = { ("x"):rep(80) } }

test("nothing happens before the yes, and then once", function()
  local a = new()
  local p = assert(a:ask({ id = "o1", payer = "alex" }, SHOWN))
  eq(p.state, "asked") eq(#asked[1].request.lines[1], 60) eq(asked[1].request.expires, agree.EXPIRES)
  eq(a:say(p), "Now approve it on the phone.")
  eq(a:ask({ id = "o1", payer = "alex" }, SHOWN), p) eq(#asked, 1)
  eq(select(2, a:ask({ id = "o1", payer = "bob" }, SHOWN)), "busy")
  a:settle(p)
  eq(#ran, 0)
  answers.a1 = "approved"
  a:approved("a1") a:approved("a1") a:settle(p)
  eq(#ran, 1) eq(p.state, "paid") eq(a:say(p), "Done.")
end)

test("declined, lapsed and refused at the moment of carrying out", function()
  local may = true
  local a = new({ check = function() if may then return true end return nil, "Not yours any more." end })
  local one, two, three = a:ask({ id = "1", payer = "alex" }, SHOWN), a:ask({ id = "2", payer = "alex" }, SHOWN),
    a:ask({ id = "3", payer = "alex" }, SHOWN)
  answers.a1, answers.a2, answers.a3, may = "declined", "expired", "approved", false
  a:settle(one) a:settle(two) a:settle(three)
  eq(one.state, "declined") eq(a:say(two), "Not done. It was not answered in time.")
  eq(a:say(three), "Not done. Not yours any more.") eq(#ran, 0)
end)

test("an error of run is a failure, and is raised", function()
  local a = new({ run = function() error("boom", 0) end, broke = "The shop could not." })
  local p = a:ask({ id = "1", payer = "alex" }, SHOWN)
  answers.a1 = "approved"
  eq((pcall(a.settle, a, p)), false) eq(p.state, "failed") eq(p.why, "The shop could not.")
end)

test("bounds: requests from others, the total, and done ids", function()
  local a = new({ fromOthers = 2, max = 3, done = function(id) return id == "old" end })
  eq(a:ask({ id = "old", payer = "alex" }, SHOWN).state, "paid") eq(#asked, 0)
  truthy(a:ask({ id = "1", payer = "alex", other = true }, SHOWN))
  truthy(a:ask({ id = "2", payer = "alex", other = true }, SHOWN))
  eq(select(2, a:ask({ id = "3", payer = "alex", other = true }, SHOWN)), "limit")
  truthy(a:ask({ id = "4", payer = "alex" }, SHOWN))
  eq(select(2, a:ask({ id = "5", payer = "bob" }, SHOWN)), "limit")
  eq(select(3, new({ unlinked = "Link it." }):ask({ id = "1", payer = "nophone" }, SHOWN)), "Link it.")
end)

test("results survive a restart", function()
  local path = "/srv/t-agree"
  fs.delete(path)
  local a = new({ path = path })
  local p = a:ask({ id = "1", payer = "alex" }, SHOWN)
  answers.a1 = "approved"
  a:settle(p)
  a:ask({ id = "2", payer = "alex" }, SHOWN)
  local again = assert(agree.new({ approve = phone, path = path, run = function() return true end }))
  eq(again:get("1").state, "paid") eq(again:get("2").state, "asked")
  again:forget("1")
  eq(assert(agree.new({ approve = phone, path = path, run = function() return true end })):get("1"), nil)
end)
