-- The bank: the staff desk.
local B = ...
local holdings = require("biz.holdings")
local staff = require("biz.staff")
local e, hidden, form, input, link, note_ = staff.e, staff.hidden, staff.form, staff.input, staff.link, staff.note
local whole, page = staff.whole, staff.page
local users, books, settings, cash, things, known = B.users, B.books, B.settings, B.cash, B.things, B.known
local isOwner, isStaff, secret, url, historyLines, page_for = B.isOwner, B.isStaff, B.secret, B.url, B.historyLines, B.page_for
local refuse, handlers, sorted, admin = B.refuse, B.handlers, B.sorted, B.admin

---------------------------------------------------------------------------- staff
local function staff_for(work, ownerOnly)
  local inside = page_for(function(request, response, session)
    local name = session.data.name
    if not (ownerOnly and isOwner(name) or not ownerOnly and isStaff(name)) then
      return refuse(response, "Not allowed", ownerOnly and "Only the owner." or "Only staff.")
    end
    return work(request, response, session, name)
  end)
  return function(request, response)
    if staff.elsewhere(response) then return end
    return inside(request, response)
  end
end

handlers["/staff"] = staff_for(function(request, response, session, me)
  local note
  local f, q = request.form, request.query
  local who = (f.customer or q.customer or ""):lower()
  local step = request.method ~= "POST" and q["do"] or nil
  if request.method == "POST" and f.new then
    local new, why = admin.open(me, f.new, f.password)
    who = new or ""
    step = not new and "open" or nil
    note = new and "Opened. They should pick up the card at the counter." or why
  elseif request.method == "POST" and known(who) then
    local done, why
    if f.act == "freeze" then
      done, why = admin.freeze(me, who, f.reason, isOwner(me))
    elseif f.act == "unfreeze" then
      done, why = admin.unfreeze(me, who, isOwner(me))
    elseif f.act == "deposit" then
      done, why = admin.deposit(me, who, f.code)
    elseif f.act == "withdraw" then
      local p
      p, why = admin.payOut(me, who, whole(f.amount), f.code, f.item, whole(f.count, 1, holdings.MAX_COUNT))
      if p then return response:redirect("/wait?id=" .. p.id) end
    end
    note = done or why
  end
  local function act(kind, button, ...)
    return form("/staff", session.token, button, hidden("customer", who), hidden("act", kind), ...)
  end
  local function at(what) return url("/staff", { customer = who, ["do"] = what }) end
  local function back() return link(url("/staff", { customer = who }), "Back") end
  if step == "open" then
    return page(response, "Open an account", note_(note), form("/staff", session.token, "Open", input("Name", "new"),
      secret("Password", "password")), link("/staff", "Back"))
  end
  if who ~= "" and known(who) then
    local frozen = settings.frozen[who]
    if step == "history" then
      page(response, "Statement of " .. who)
      historyLines(response, who, 0, 10)
      return response:write(back())
    elseif step == "items" then
      page(response, "Items of " .. who)
      local keys = sorted(who, "")
      for i = 1, math.min(#keys, 64) do
        response:write("<p>", e(things(books.items:count(who, keys[i]), keys[i])), "</p>")
      end
      if #keys == 0 then response:write("<p>None.</p>") end
      return response:write(back())
    elseif step == "freeze" then
      return page(response, (frozen and "Unfreeze " or "Freeze ") .. who,
        frozen and act("unfreeze", "Unfreeze") or act("freeze", "Freeze", input("Why", "reason")), back())
    elseif step == "deposit" then
      return page(response, "Deposit for " .. who,
        act("deposit", "Deposit for them", input("Number on the screen", "code")), back())
    elseif step == "payout" then
      return page(response, "Pay out to " .. who, "<p>They approve it on their phone.</p>",
        act("withdraw", "Pay out to them", input("Number on the screen", "code"), input("Money", "amount"),
          input("Or item", "item"), input("How many", "count")), back())
    end
    page(response, who, note_(note), "<p>", e(cash(books:balance(who))), ", ", tostring(#sorted(who, "")),
      " kinds of item</p>")
    if frozen then response:write("<p>Frozen by ", e(frozen.by), ": ", e(frozen.reason), "</p>") end
    response:write(link(at("history"), "Statement"), link(at("items"), "Items"),
      link(at("freeze"), frozen and "Unfreeze" or "Freeze"), link(at("deposit"), "Deposit for them"))
    if users:exists(who) or settings.seen[who] then response:write(link(at("payout"), "Pay out to them")) end
    return response:write(link("/staff", "Back"))
  end
  page(response, "Staff desk", note_(note), who ~= "" and "<p>No such customer.</p>" or "",
    '<form method="get" action="/staff">', input("Find customer", "customer", "text", who),
    '<input type="submit" value="Find"></form>', link(url("/staff", { ["do"] = "open" }), "Open an account"),
    link("/", "Back"))
end)

B.staff_for = staff_for
