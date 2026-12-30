-- The bank: the pages for deposits and withdrawals.
local B = ...
local holdings = require("biz.holdings")
local staff = require("biz.staff")
local e, hidden, form, input, link, note_ = staff.e, staff.hidden, staff.form, staff.input, staff.link, staff.note
local whole, page = staff.whole, staff.page
local books, settings, newId, cash, itemName, itemNote = B.books, B.settings, B.newId, B.cash, B.itemName, B.itemNote
local things, actsFor, mayMoveItems, counter, payOut, handOut = B.things, B.actsFor, B.mayMoveItems, B.counter, B.payOut, B.handOut
local atCounter, leased, deposit, payFrom, url, page_for = B.atCounter, B.leased, B.deposit, B.payFrom, B.url, B.page_for
local refuse, handlers = B.refuse, B.handlers

---------------------------------------------------------------------------- deposit and withdraw
local function askNumber(response, session, note)
  return page(response, "Deposit and withdraw", note_(note),
    "<p>Put coins or items in the counter, then type the number on the bank's screen.</p>",
    form("/counter", session.token, "Continue", input("Number", "code")), link("/", "Back"))
end

local function showCounter(response, session, note)
  local name = session.data.name
  local value, items, _, signature = counter:lying()
  local keys = {}
  for key in pairs(items) do keys[#keys + 1] = key end
  table.sort(keys)
  page(response, "In the counter", note_(note))
  if value > 0 then response:write("<p>", e(cash(value)), "</p>") end
  for i = 1, math.min(#keys, 12) do
    response:write("<p>", e(things(items[keys[i]], keys[i])),
      itemNote(keys[i]) and " (" .. e(itemNote(keys[i])) .. ")" or "", "</p>")
  end
  if #keys > 12 then response:write("<p>and ", tostring(#keys - 12), " more kinds</p>") end
  if value > 0 or #keys > 0 then
    response:write(form("/counter", session.token, "Put it in my account",
      hidden("seen", signature), payFrom(name)))
  else
    response:write("<p>The counter is empty.</p>")
  end
  response:write(link("/counter", "Look again"), link("/take", "Take money out"), link("/items", "Take items out"),
    link("/", "Back"))
end

handlers["/counter"] = page_for(function(request, response, session)
  local name, f = session.data.name, request.form
  -- Opening this page is a new visit: forget where an earlier one was heading.
  if request.method ~= "POST" then session.data.after = nil end
  if request.method == "POST" and f.code then
    local wrong = atCounter(name, f.code, tostring(request.remoteAddress))
    if wrong then return askNumber(response, session, wrong) end
    session.data.lease = counter:claim(name)
    local after = session.data.after
    session.data.after = nil
    if after then return response:redirect(after) end
    return response:redirect("/counter")
  end
  if not leased(session) then
    return askNumber(response, session, request.method == "POST" and "Type the number again." or nil)
  end
  if request.method ~= "POST" then return showCounter(response, session) end
  local account = (f.from or name):lower()
  if not actsFor(name, account) then return refuse(response, "Not yours", "You may not use that account.") end
  local said, moved = deposit(account, f.seen or "")
  if not said then return showCounter(response, session, "The counter changed. Look again.") end
  if moved then
    counter:release() -- the counter was for one action
  end
  page(response, "Deposit", "<p>", e(said), "</p>", "<p>", e(account), ": ", e(cash(books:balance(account))), "</p>",
    link("/", "Done"))
end)

handlers["/take"] = page_for(function(request, response, session)
  local name = session.data.name
  local q = request.method == "POST" and request.form or request.query
  local account, key = (q.account or q.from or name):lower(), q.k
  if not actsFor(name, account) or key and not mayMoveItems(name, account) then
    return refuse(response, "Not yours", "You may not use that account.")
  end
  if not leased(session) then
    session.data.after = "/take" .. (request.queryString ~= "" and "?" .. (request.queryString or "") or "")
    if request.method == "POST" then session.data.after = url("/take", { account = account, k = key }) end
    return askNumber(response, session, "Stand at the bank to take things out.")
  end
  local said
  if request.method == "POST" then
    local done
    if key then
      local count = whole(q.count, 1, holdings.MAX_COUNT)
      local moved, why = handOut(newId("out"), account, key, count, "took out",
        settings.business[account] and name or nil)
      done = moved
      said = moved and "Handed out " .. things(moved, key) .. ". Take it from the counter." or why
    else
      local amount = whole(q.amount)
      local moved, why = nil, "How much?"
      if amount then
        moved, why = payOut(newId("out"), account, amount, "withdrawal", settings.business[account] and name or nil)
      end
      done = moved
      said = moved and "Paid out " .. cash(moved) .. ". Take it from the counter." or why
    end
    -- One action per number; a refusal which moved nothing leaves the counter yours to try again.
    if done then counter:release() end
    return page(response, "Take out", "<p>", e(said), "</p>", link("/", "Done"))
  end
  if key then
    local have = books.items:count(account, key)
    page(response, "Take out " .. itemName(key), "<p>You have ", tostring(have), "</p>",
      form("/take", session.token, "Take out", hidden("account", account), hidden("k", key),
        input("How many", "count", "text", math.min(have, 64))), link("/", "Back"))
  else
    page(response, "Take money out", "<p>You have ", e(cash(books:balance(account))), "</p>",
      form("/take", session.token, "Take out", input("How much", "amount"), payFrom(name)), link("/", "Back"))
  end
end)
