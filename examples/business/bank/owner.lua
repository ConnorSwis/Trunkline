-- The bank: the owner's desk on this site.
local B = ...
local ledger = require("biz.ledger")
local holdings = require("biz.holdings")
local staff = require("biz.staff")
local e, hidden, form, input, link, note_ = staff.e, staff.hidden, staff.form, staff.input, staff.link, staff.note
local whole, page = staff.whole, staff.page
local owner, peers, DATA, users, books, settings = B.owner, B.peers, B.DATA, B.users, B.books, B.settings
local money, unit, sign, cash, itemName, mayOpen = B.money, B.unit, B.sign, B.cash, B.itemName, B.mayOpen
local mismatch, counter, vault, TILL, market, pick = B.mismatch, B.counter, B.vault, B.TILL, B.market, B.pick
local url, handlers, PER_PAGE, admin, candidates, vaultItems = B.url, B.handlers, B.PER_PAGE, B.admin, B.candidates, B.vaultItems
local staff_for = B.staff_for

---------------------------------------------------------------------------- the owner
local OWNER_PAGES = { money = "Money", items = "Items in the vault", rules = "Rules", fees = "Fees",
  staff = "Staff", correct = "Correct a mistake", log = "Done lately", problems = "Warnings", prices = "Prices",
  till = "Till" }

handlers["/owner"] = staff_for(function(request, response, session, me)
  local note
  local f, q = request.form, request.query
  local step = q["do"]
  if request.method == "POST" then
    local done, why
    if f.act == "rules" then
      step = "rules"
      done, why = admin.rules(me, whole(f.fee, 0, 100), f.open ~= nil)
    elseif f.act == "staff" then
      step = "staff"
      local who = (f.who or ""):lower()
      if f.remove then
        settings.staff[who] = nil
        books:save()
        books:log(me, "removed staff " .. who)
      elseif users:exists(who) or settings.seen[who] then
        settings.staff[who] = true
        books:save()
        books:log(me, "made " .. who .. " staff")
      else
        why = "Staff need an account here first."
      end
    elseif f.act == "fees" then
      step = "fees"
      done, why = admin.takeFees(me, me)
    elseif f.act == "correct" then
      step = "correct"
      done, why = admin.correct(me, f.from, f.to, whole(f.amount), f.reason)
    elseif f.act == "correctitem" then
      step = "items"
      done, why = admin.correctItem(me, f.from, f.to, f.item, whole(f.count, 1, holdings.MAX_COUNT), f.reason)
    elseif f.act == "money" then
      step = "money"
      done, why = admin.addMoney(me, f.item, whole(f.value, 1, holdings.MAX_VALUE))
    elseif f.act == "nomoney" then
      step = "money"
      done, why = admin.dropMoney(me, f.item)
    elseif f.act == "unit" then
      step = "money"
      done, why = admin.unit(me, f.unit, f.sign)
    elseif f.act == "price" then
      step = "prices"
      done, why = admin.setPrice(me, f.item, whole(f.pays, 1, ledger.MAX), whole(f.charges, 1, ledger.MAX),
        whole(f.limit, 1, holdings.MAX_COUNT))
    elseif f.act == "noprice" then
      step = "prices"
      done, why = admin.dropPrice(me, f.item)
    elseif f.act == "tillmoney" then
      step = "till"
      local account = owner
      if f.account == "fees" then account = ledger.FEES end
      done, why = admin.tillMoney(me, account, whole(f.amount), f.into == "in")
    elseif f.act == "tillitems" then
      step = "till"
      done, why = admin.tillItems(me, f.item, whole(f.count, 1, holdings.MAX_COUNT), f.into == "into the till")
    elseif f.act == "dismiss" then
      step = "problems"
      done, why = admin.dismiss(me)
    end
    note = done or why
  end
  local function act(kind, button, ...)
    return form("/owner", session.token, button, hidden("act", kind), ...)
  end
  local function at(what) return "/owner?do=" .. what end
  local s = books:summary()
  if not OWNER_PAGES[step or ""] then
    page(response, "Owner's desk", note_(note), "<p>Owed to customers: ", tostring(s.owed), "</p>",
      "<p>In the vault: ", tostring(holdings.cash(money(), vault:counts(), books.items:held())), "</p>",
      "<p>", e(mismatch() or "The books match the vault."), "</p>",
      "<p>Accounts with money: ", tostring(s.accounts), "</p>",
      "<h2>Today</h2><p>Deposits ", tostring(s.deposits), ", withdrawals ", tostring(s.withdrawals), "</p><p>",
      tostring(s.transfers), " transfers, ", tostring(s.moved), " moved, ", tostring(s.fees), " fees</p>")
    for peer in pairs(peers) do
      response:write("<p>Sent to ", e(peer), " and kept here: ", tostring(books:balance("#peer:" .. peer)), "</p>")
    end
    for _, what in ipairs({ "money", "prices", "till", "items", "rules", "fees", "staff", "correct", "log", "problems" }) do
      local count = what == "problems" and #(settings.problems or {}) or nil
      if count ~= 0 then response:write(link(at(what), OWNER_PAGES[what] .. (count and " (" .. count .. ")" or ""))) end
    end
    return response:write(link("/", "Back"))
  end
  page(response, OWNER_PAGES[step], note_(note))
  local function priceLink(where, key, text) return link(url("/owner", { ["do"] = where, k = key }), text) end
  if step == "prices" and q.add then
    response:write("<p>Lay the item in the counter chest.</p>")
    local _, items = counter:lying()
    for key in pairs(items) do response:write(priceLink("prices", key, itemName(key))) end
    if not next(items) then response:write("<p>No items to price in the counter chest.</p>") end
    return response:write(link(at("prices"), "Back"))
  elseif step == "prices" and q.k then
    local price = settings.prices[q.k] or {}
    response:write("<p>", e(itemName(q.k)), " (", e((holdings.split(q.k))), ")</p>",
      act("price", "Save", hidden("item", q.k), input("The bank pays", "pays", "text", price.pays or ""),
        input("It charges", "charges", "text", price.charges or ""),
        input("Holds at most", "limit", "text", price.limit or 64)))
    if price.limit then response:write(act("noprice", "Remove the price", hidden("item", q.k))) end
    return response:write(link(at("prices"), "Back"))
  elseif step == "prices" then
    for _, key in ipairs(market:list()) do
      response:write(priceLink("prices", key,
        itemName(key) .. ": " .. market:text(key) .. "; holds " .. books.items:count(TILL, key) .. " of "
          .. settings.prices[key].limit))
    end
    if not next(settings.prices) then response:write("<p>No prices yet.</p>") end
    response:write(link(at("prices") .. "&add=1", "Add from the counter"))
  elseif step == "till" and q.move then
    local into = q.move == "in"
    response:write(act("tillmoney", into and "Put in" or "Take out", hidden("into", q.move),
      input("Amount", "amount"),
      into and pick("From", "account", { "my account", "fees" }, "my account") or ""))
    return response:write(link(at("till"), "Back"))
  elseif step == "till" and q.k then
    response:write("<p>", e(itemName(q.k)), ": the till holds ", tostring(books.items:count(TILL, q.k)),
      ", your account ", tostring(books.items:count(me, q.k)), "</p>",
      act("tillitems", "Move", hidden("item", q.k), input("How many", "count"),
        pick("Move", "into", { "into the till", "to my account" }, "into the till")))
    return response:write(link(at("till"), "Back"))
  elseif step == "till" then
    response:write("<p>The bank pays from this money and sells these things.</p><p>", e(cash(books:balance(TILL))),
      "</p>", link(at("till") .. "&move=in", "Put money in"), link(at("till") .. "&move=out", "Take money out"))
    local keys = {}
    for key in pairs(books.items:of(TILL)) do keys[key] = true end
    for key in pairs(books.items:of(me)) do if settings.prices[key] then keys[key] = true end end
    for key in pairs(keys) do
      response:write(priceLink("till", key, itemName(key) .. ": " .. books.items:count(TILL, key) .. " in the till"))
    end
  elseif step == "money" and q.add then
    response:write("<p>Lay the item in the counter chest.</p>")
    local list = candidates()
    for _, item in ipairs(list) do
      response:write(act("money", "Add " .. itemName(item), hidden("item", item),
        input("Value of one " .. itemName(item), "value")))
    end
    if #list == 0 then response:write("<p>Nothing new lies in the counter.</p>") end
    return response:write(link(at("money"), "Back"))
  elseif step == "money" and q.unit then
    return response:write(act("unit", "Save", input("Unit", "unit", "text", unit()),
      input("Short sign", "sign", "text", sign())), link(at("money"), "Back"))
  elseif step == "money" then
    for _, one in ipairs(money().list) do
      response:write("<p>", e(itemName(one.item)), ": ", e(cash(one.value)), "</p>",
        act("nomoney", "Remove " .. itemName(one.item), hidden("item", one.item)))
    end
    if #money().list == 0 then response:write("<p>Nothing counts as money yet.</p>") end
    response:write(link(at("money") .. "&add=1", "Add from the counter"), link(at("money") .. "&unit=1", "Name the unit"))
  elseif step == "items" and q.fix then
    response:write("<p>A side is an account, or cash for the vault.</p>",
      act("correctitem", "Correct", input("From", "from"), input("To", "to"), input("Item id", "item", "text", q.fix),
        input("How many", "count"), input("Why", "reason")), link(at("items"), "Back"))
    return
  elseif step == "items" then
    local list, first = vaultItems(), ((whole(q.page, 1, 1000) or 1) - 1) * PER_PAGE
    for i = first + 1, math.min(#list, first + PER_PAGE) do
      local one = list[i]
      response:write(link(url("/owner", { ["do"] = "items", fix = one.key }),
        itemName(one.key) .. ": owned " .. one.held .. ", in vault " .. one.have
          .. (one.have < one.held and " (SHORT)" or one.have > one.held and " (unclaimed)" or "")))
    end
    if #list == 0 then response:write("<p>No items.</p>") end
    if first + PER_PAGE < #list then response:write(link(at("items") .. "&page=" .. (first / PER_PAGE + 2), "Next page")) end
  elseif step == "rules" then
    response:write(act("rules", "Save", input("Fee per transfer", "fee", "text", settings.fee),
      '<p><input type="checkbox" name="open"' .. (mayOpen() and " checked" or "") .. "> Anyone may open an account</p>"))
  elseif step == "fees" then
    response:write("<p>Earned and not taken: ", e(cash(s.earned)), "</p>", act("fees", "Take to my account"))
  elseif step == "staff" then
    for who in pairs(settings.staff) do
      response:write("<p>", e(who), "</p>", act("staff", "Remove " .. who, hidden("who", who), hidden("remove", "yes")))
    end
    response:write(act("staff", "Add", input("Customer", "who")))
  elseif step == "correct" then
    response:write("<p>It stays in both statements with your name. Sides: an account, cash or #fees.</p>",
      act("correct", "Correct", input("From", "from"), input("To", "to"), input("Amount", "amount"),
        input("Why", "reason")))
  elseif step == "log" then
    response:write(staff.actionList(DATA .. "/audit"))
  elseif step == "problems" then
    local list = settings.problems or {}
    for _, one in ipairs(list) do response:write("<p>", e(one.text), " (", staff.ago(one.at), ")</p>") end
    if #list > 0 then response:write(act("dismiss", "I have looked")) else response:write("<p>None.</p>") end
  end
  response:write(link("/owner", "Back"))
end, true)
