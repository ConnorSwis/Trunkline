-- biz.approve, with a pretend trunkline.confirm: what reaches the sheet, and what is kept.
local asked, n = {}, 0
package.loaded["trunkline.confirm"] = { new = function()
  local c = {}
  function c:ask(text, options)
    n = n + 1
    local id = ("%032x"):format(n)
    asked[id] = { state = "pending", text = text, key = options.key }
    return id, "trunkline:confirm?id=" .. id
  end
  function c:result(id)
    local one = asked[id]
    if not one then return "expired" end
    return one.state, { key = ("a"):rep(64) }
  end
  function c:take(id) return asked[id] end
  return c
end }
local approve = require("biz.approve")
local phones = assert(approve.new("/phones-test", { host = "bank.craft" }))

local function count()
  local out = 0
  for _ in pairs(phones.asked) do out = out + 1 end
  return out
end

test("asking for a link again does not fill the list", function()
  local first = assert(phones:link("ann"))
  for _ = 1, 20 do eq(phones:link("ann"), first) end
  eq(count(), 1)
  asked[first:match("%x+$")].state = "yes"
  eq(#phones:links("ann"), 1)
  eq(count(), 0)
end)

test("a note cannot pose as another line of the sheet, and nothing is cut away", function()
  local before = n
  for _, request in ipairs({ { title = "Pay\nTo bob" }, { title = "Pay", to = "a\nb" }, { title = "Pay", amount = "1\n2" },
      { title = "Pay", lines = { "memo\nTo bob" } }, { title = "Pay", lines = { ("x"):rep(61) } },
      { title = ("x"):rep(61) }, { title = "Pay", lines = { "1", "2", "3", "4", "5", "6", "7" } }, { title = " " } }) do
    local id, code = phones:ask("ann", request)
    eq(id, nil, textutils.serialise(request))
    eq(code, "invalid")
  end
  eq(n, before)
  local id = assert(phones:ask("ann", { title = "Pay", to = "bob", amount = 5, lines = { "for bread" } }))
  eq(asked[id].text, "Pay\nTo bob\n5\nfor bread")
  eq(asked[id].key, ("a"):rep(64))
  asked[id].state = "yes"
  eq(phones:result(id), "approved")
end)

test("forgotten requests leave the file", function()
  eq(count(), 1) -- the answered payment, while confirm still has it
  for id in pairs(asked) do asked[id] = nil end
  phones:links("ann")
  eq(count(), 0)
  fs.delete("/phones-test")
end)

test("the portal offers accounts only", function()
  local portal = require("accounts.portal")
  eq(portal.new, nil)
  eq(type(portal.accounts), "function")
end)
