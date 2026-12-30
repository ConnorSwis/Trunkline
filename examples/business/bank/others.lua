-- The bank: what other sites, banks and phones ask.
local B = ...
local secure = require("trunkline.secure")
local limit = require("trunkline.limit")
local domain, books, itemName, shopFor, phone, handlers = B.domain, B.books, B.itemName, B.shopFor, B.phone, B.handlers
local sorted = B.sorted

---------------------------------------------------------------------------- what other sites and banks ask
-- A shop asks what it has in stock here. The question is signed by the site the seller named.
local questions = limit.new(120, 60)
handlers["/stock"] = function(request, response)
  response:setHeader("Content-Type", "text/plain")
  if request.method ~= "POST" or not questions:take(tostring(request.remoteAddress)) then
    response.status = 429
    return "later"
  end
  local asked, issuer = secure.verifySigned(request.body, "stock")
  local account = asked and type(asked.to) == "string" and asked.to
  if not account or asked.aud ~= domain or shopFor(account) ~= issuer then
    response.status = 403
    return "not your stock"
  end
  local list = {}
  for _, key in ipairs(sorted(account, "")) do
    list[#list + 1] = { key = key, name = itemName(key), count = books.items:count(account, key) }
  end
  return textutils.serialiseJSON({ items = list })
end

-- What the phone calls to confirm, and the manifest which makes the bank an app.
if phone.mount then phone:mount(handlers) end
