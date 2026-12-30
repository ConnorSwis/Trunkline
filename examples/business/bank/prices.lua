-- The bank: the published prices.
local B = ...
local holdings = require("biz.holdings")
local staff = require("biz.staff")
local e, hidden, form, input, link, note_ = staff.e, staff.hidden, staff.form, staff.input, staff.link, staff.note
local whole, page = staff.whole, staff.page
local books, settings, cash, itemName, itemNote, actsFor = B.books, B.settings, B.cash, B.itemName, B.itemNote, B.actsFor
local mayMoveItems, TILL, market, tradeRequest, payFrom, big = B.mayMoveItems, B.TILL, B.market, B.tradeRequest, B.payFrom, B.big
local url, page_for, refuse, handlers, waiting, PER_PAGE = B.url, B.page_for, B.refuse, B.handlers, B.waiting, B.PER_PAGE

---------------------------------------------------------------------------- prices
handlers["/prices"] = page_for(function(request, response)
  local keys, at = market:list(), whole(request.query.page, 1, 100) or 1
  local first = (at - 1) * PER_PAGE
  page(response, "Prices")
  for i = first + 1, math.min(#keys, first + PER_PAGE) do
    response:write(link(url("/price", { k = keys[i] }), itemName(keys[i]) .. ": " .. market:text(keys[i])))
  end
  if #keys == 0 then response:write("<p>This bank has not published any prices.</p>") end
  if first + PER_PAGE < #keys then response:write(link("/prices?page=" .. (at + 1), "Next page")) end
  response:write(link("/", "Back"))
end)

handlers["/price"] = page_for(function(request, response, session)
  local q, name = request.method == "POST" and request.form or request.query, session.data.name
  local key, act, account = q.k or "", q.act, (q.account or q.from or name):lower()
  if not actsFor(name, account) or act == "sell" and not mayMoveItems(name, account) then
    return refuse(response, "Not yours", "You may not use that account.")
  end
  local offer = settings.prices[key]
  if not offer then return response:redirect("/prices") end
  local note
  if request.method == "POST" then
    local p, why = tradeRequest(name, account, key, whole(q.count, 1, holdings.MAX_COUNT), act == "sell")
    if p then return waiting(response, p) end
    note = why
  end
  local have, stock = books.items:count(account, key), books.items:count(TILL, key)
  page(response, itemName(key), note_(note), "<p>", e((holdings.split(key))), "</p>",
    itemNote(key) and "<p>" .. e(itemNote(key)) .. "</p>" or "")
  if act == "sell" and offer.pays then
    response:write("<p>The bank pays ", e(cash(offer.pays)), " each. You have ", tostring(have), ".</p>",
      form("/price", session.token, "Ask my phone", hidden("k", key), hidden("act", act), hidden("account", account),
        input("How many", "count", "text", 1)))
  elseif act == "buy" and offer.charges then
    response:write("<p>The bank charges ", e(cash(offer.charges)), " each and has ", tostring(stock), ".</p>",
      form("/price", session.token, "Ask my phone", hidden("k", key), hidden("act", act), payFrom(name),
        input("How many", "count", "text", 1)))
  else
    if offer.pays then
      response:write("<p>The bank pays ", e(cash(offer.pays)), " each and takes ",
        tostring(math.max(0, offer.limit - stock)), " more.</p>")
    end
    if offer.charges then
      response:write("<p>It charges ", e(cash(offer.charges)), " each and has ", tostring(stock), ".</p>")
    end
    response:write("<p>You have ", tostring(have), ".</p>")
    if offer.charges and stock > 0 then response:write(big("/price", "Buy", { k = key, act = "buy" })) end
    if offer.pays and have > 0 then response:write(big("/price", "Sell", { k = key, act = "sell" })) end
  end
  response:write(link("/prices", "Back"))
end)
