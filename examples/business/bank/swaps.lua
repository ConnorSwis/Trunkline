-- The bank: offers to swap, and gifts.
local B = ...
local holdings = require("biz.holdings")
local staff = require("biz.staff")
local e, hidden, form, input, link, note_ = staff.e, staff.hidden, staff.form, staff.input, staff.link, staff.note
local whole, page = staff.whole, staff.page
local users, books, settings, names, itemName, itemNote = B.users, B.books, B.settings, B.names, B.itemName, B.itemNote
local market, ask, page_for, handlers, waiting = B.market, B.ask, B.page_for, B.handlers, B.waiting

local function half(side) return market:half(side) end

handlers["/swap"] = page_for(function(request, response, session)
  local name, f, note = session.data.name, request.form, nil
  local key = f.k or request.query.k
  if key and books.items:count(name, key) == 0 then return response:redirect("/items") end
  if request.method == "POST" then
    local to = (f.to or ""):lower()
    local give, want
    if key then give = { key = key, count = whole(f.count, 1, holdings.MAX_COUNT) }
    else give = { amount = whole(f.give) } end
    local wanted = names:meant(f.witem)
    if wanted then want = { key = wanted, count = whole(f.wcount ~= "" and f.wcount or 1, 1, holdings.MAX_COUNT) }
    else want = { amount = whole(f.want) } end
    local offer, why
    if not (users:exists(to) or settings.seen[to]) or to == name then note = "User not found."
    else
      offer, why, note = market:offer(name, to, give, want)
    end
    if offer then
      local id = offer.id
      local lines = { "You give: " .. half(give), "You get: " .. half(want) }
      if give.key and itemNote(give.key) then lines[3] = itemNote(give.key):sub(1, 60) end
      local p, why = ask({ id = id, kind = "offer", payer = name, from = name, to = to, amount = give.amount or 0,
        show = half(give), memo = "Swap offer",
        offer = offer }, "Offer a swap to " .. to, lines)
      if p then return waiting(response, p) end
      note = why
    end
  end
  page(response, "Offer a swap", note_(note), key and "<p>You give: " .. e(itemName(key)) .. "</p>" or "",
    form("/swap", session.token, "Ask my phone", key and hidden("k", key) or "", input("To", "to"),
      key and input("How many you give", "count", "text", 1) or input("Money you give", "give"),
      key and input("Money you want", "want") or "", input(key and "Or item you want" or "Item you want", "witem"),
      input("How many of it", "wcount", "text", 1)), link("/", "Back"))
end)

handlers["/offers"] = page_for(function(_, response, session)
  local name = session.data.name
  page(response, "Offers")
  local list = books:offersOf(name)
  for _, offer in ipairs(list) do
    local mine = offer.from == name
    response:write(link("/offer?id=" .. offer.id,
      (mine and "You to " .. offer.to or "From " .. offer.from) .. ": " .. half(offer.give)
        .. (offer.want and " for " .. half(offer.want) or " (gift)")))
  end
  if #list == 0 then response:write("<p>No offers are waiting.</p>") end
  response:write(link("/swap", "Offer a swap"), link("/", "Back"))
end)

handlers["/offer"] = page_for(function(request, response, session)
  local name = session.data.name
  local id = request.form.id or request.query.id or ""
  local offer = settings.offers[id]
  if not offer or offer.from ~= name and offer.to ~= name then
    return page(response, "Gone", "<p>Offer no longer available.</p>", link("/offers", "Back"))
  end
  local mine = offer.from == name
  if request.method == "POST" then
    if request.form.act == "drop" then
      books:dropOffer(id)
      return response:redirect("/offers")
    end
    if not offer.want then
      if mine then return response:redirect("/offers") end
      local ok, why = books:acceptOffer(id, name)
      return page(response, "Gift", "<p>", e(ok and "It is in your items." or why), "</p>", link("/", "Done"))
    end
    if mine then return response:redirect("/offers") end
    local lines = { "You give: " .. half(offer.want), "You get: " .. half(offer.give) }
    if offer.give.key and itemNote(offer.give.key) then lines[3] = itemNote(offer.give.key):sub(1, 60) end
    local p, why = ask({ id = "swap-" .. id, kind = "swap", offer = id, payer = name, from = name, to = offer.from,
      amount = offer.want.amount or 0, show = half(offer.want), memo = "Swap" }, "Swap with " .. offer.from, lines)
    if not p then return page(response, "Not asked", "<p>", e(why), "</p>", link("/offers", "Back")) end
    return waiting(response, p)
  end
  if not offer.want then
    page(response, mine and "Your gift to " .. offer.to or "Gift from " .. offer.from,
      "<p>", e(half(offer.give)), "</p>",
      itemNote(offer.give.key) and "<p>" .. e(itemNote(offer.give.key)) .. "</p>" or "",
      mine and "<p>It stays yours until they take it.</p>" or "")
    if not mine then
      response:write(form("/offer", session.token, "Take it", hidden("id", id), hidden("act", "yes")))
    end
    return response:write(form("/offer", session.token, mine and "Take it back" or "No thanks", hidden("id", id),
      hidden("act", "drop")), link("/offers", "Back"))
  end
  page(response, mine and "Your offer to " .. offer.to or "Offer from " .. offer.from,
    "<p>You give: ", e(half(mine and offer.give or offer.want)), "</p>",
    "<p>You get: ", e(half(mine and offer.want or offer.give)), "</p>",
    offer.give.key and itemNote(offer.give.key) and "<p>" .. e(itemNote(offer.give.key)) .. "</p>" or "")
  if not mine then response:write(form("/offer", session.token, "Ask my phone", hidden("id", id), hidden("act", "yes"))) end
  response:write(form("/offer", session.token, mine and "Take it back" or "No thanks", hidden("id", id),
    hidden("act", "drop")), link("/offers", "Back"))
end)

B.half = half
