-- The bank: my items.
local B = ...
local holdings = require("biz.holdings")
local staff = require("biz.staff")
local e, hidden, input, link, whole, page = staff.e, staff.hidden, staff.input, staff.link, staff.whole, staff.page
local books, settings, names, itemName, itemNote, things = B.books, B.settings, B.names, B.itemName, B.itemNote, B.things
local actsFor, mayMoveItems, big, url, page_for, refuse = B.actsFor, B.mayMoveItems, B.big, B.url, B.page_for, B.refuse
local handlers = B.handlers

local function sorted(account, search)
  local keys = {}
  for key in pairs(books.items:of(account)) do
    if search == "" or itemName(key):lower():find(search, 1, true) or key:find(search, 1, true) then
      keys[#keys + 1] = key
    end
  end
  return names:sort(keys)
end

-- A page which waits for the answer on the phone.

local PER_PAGE = 8

local function itemList(response, account, search, at, where, query)
  local keys = sorted(account, search)
  local first = (at - 1) * PER_PAGE
  for i = first + 1, math.min(#keys, first + PER_PAGE) do
    local key = keys[i]
    query.k = key
    response:write(link(url(where, query), things(books.items:count(account, key), key)
      .. (itemNote(key) and " (" .. itemNote(key) .. ")" or "")))
  end
  query.k = nil
  if #keys == 0 then
    response:write("<p>", search == "" and "No items yet. Put things in the counter at the bank." or "Nothing found.",
      "</p>")
  end
  return first + PER_PAGE < #keys
end

handlers["/items"] = page_for(function(request, response, session)
  local name = session.data.name
  local account = (request.query.account or name):lower()
  if not actsFor(name, account) then return refuse(response, "Not yours", "You may not see that.") end
  local search, at = (request.query.q or ""):lower():sub(1, 40), whole(request.query.page, 1, 1000) or 1
  page(response, "My items", account ~= name and "<p>" .. e(account) .. "</p>" or "")
  local more = itemList(response, account, search, at, "/item", { account = account })
  if at > 1 then response:write(link(url("/items", { account = account, q = search, page = at - 1 }), "Previous page")) end
  if more then response:write(link(url("/items", { account = account, q = search, page = at + 1 }), "Next page")) end
  response:write('<form action="/items">', hidden("account", account), input("Search", "q", "text", search),
    '<input type="submit" value="Search"></form>')
  if next(settings.prices) then response:write(link("/prices", "Prices")) end
  response:write(link("/", "Back"))
end)

handlers["/item"] = page_for(function(request, response, session)
  local name, key = session.data.name, request.query.k or ""
  local account = (request.query.account or name):lower()
  if not actsFor(name, account) then return refuse(response, "Not yours", "You may not see that.") end
  local have = books.items:count(account, key)
  if have == 0 then return response:redirect(url("/items", { account = account })) end
  page(response, itemName(key), "<p>You have ", tostring(have), "</p>",
    itemNote(key) and "<p>" .. e(itemNote(key)) .. "</p>" or "", "<p>" .. e((holdings.split(key))) .. "</p>")
  if mayMoveItems(name, account) then
    response:write(big("/take", "Take out", { k = key, account = account }),
      big("/send", "Send items", { item = key, from = account }))
    if account == name then response:write(big("/swap", "Offer a swap", { k = key })) end
    if settings.prices[key] and settings.prices[key].pays then
      response:write(big("/price", "Sell to the bank", { k = key, account = account, act = "sell" }))
    end
  end
  response:write(link(url("/items", { account = account }), "Back"))
end)

B.sorted, B.PER_PAGE, B.itemList = sorted, PER_PAGE, itemList
