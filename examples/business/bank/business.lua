-- The bank: standing orders and business accounts.
local B = ...
local staff = require("biz.staff")
local e, hidden, form, input, link, note_ = staff.e, staff.hidden, staff.form, staff.input, staff.link, staff.note
local whole, page = staff.whole, staff.page
local owner, users, books, settings, newId, unit = B.owner, B.users, B.books, B.settings, B.newId, B.unit
local cash, known, actsFor, mayMoveItems, site, ask = B.cash, B.known, B.actsFor, B.mayMoveItems, B.site, B.ask
local pick, big, url, page_for, refuse, handlers = B.pick, B.big, B.url, B.page_for, B.refuse, B.handlers
local waiting = B.waiting

---------------------------------------------------------------------------- standing orders
local EVERY = { ["game day"] = 1200000, hour = 3600000, day = 86400000, week = 604800000 }

handlers["/standing"] = page_for(function(request, response, session)
  local name, note = session.data.name, nil
  local account = (request.form.account or request.query.account or name):lower()
  if not actsFor(name, account) then return refuse(response, "Not yours", "You may not use that account.") end
  local new = request.query.new
  if request.method == "POST" and request.form.cancel then
    local order = settings.standing[request.form.cancel]
    if order and order.from == account and settings.business[account]
        and not (mayMoveItems(name, account) or books:canSpend(account, name, 1)) then
      note = "You have read-only access to this account."
    elseif order and order.from == account then
      books:cancelStanding(order.id, name)
      note = "Stopped."
    end
  elseif request.method == "POST" then
    new = true
    local to, amount = (request.form.to or ""):lower(), whole(request.form.amount)
    local every = EVERY[request.form.every or ""]
    if not known(to) or to == account then note = "Account not found."
    elseif not amount or not every then note = "How much, and how often?"
    else
      local id = newId("so")
      local allowed, why = true, nil
      if settings.business[account] then allowed, why = books:canSpend(account, name, amount) end
      local p
      if allowed then
        p, why = ask({ id = id, kind = "standing", payer = name, from = account, to = to, amount = amount,
          fee = settings.fee, order = { id = id, from = account, to = to, amount = amount, every = every,
            by = name } }, "Standing order to " .. to, { "Every " .. request.form.every, "Until you stop it" })
      end
      if p then return waiting(response, p) end
      note = why
    end
  end
  if new then
    return page(response, "New standing order", note_(note), form("/standing", session.token, "Ask my phone",
      hidden("account", account), input("To", "to"), input("How much (" .. unit() .. ")", "amount"),
      pick("Every", "every", { "game day", "hour", "day", "week" }, "day")),
      link(url("/standing", { account = account }), "Back"))
  end
  page(response, "Standing orders", note_(note), "<p>From ", e(account), "</p>")
  for _, order in ipairs(books:standingOf(account)) do
    local often = "?"
    for word, ms in pairs(EVERY) do if ms == order.every then often = word end end
    response:write("<p>", e(cash(order.amount)), " to ", e(order.to), " every ", often,
      order.failed and " - last time: " .. e(order.failed) or "", "</p>",
      form("/standing", session.token, "Stop", hidden("account", account), hidden("cancel", order.id)))
  end
  response:write(link(url("/standing", { account = account, new = 1 }), "New standing order"), link("/", "Back"))
end)

---------------------------------------------------------------------------- business accounts
handlers["/business"] = page_for(function(request, response, session)
  local name, note = session.data.name, nil
  local account = (request.form.account or request.query.account or ""):lower()
  if request.method == "POST" and request.form.open then
    local new = request.form.open:lower()
    if not new:match("^[%w_%-]+$") or #new > 32 or new == "cash" or new == owner or known(new)
        or site.members:taken(new) then
      note = "That name is not free. Use letters, digits and -."
    else
      local ok, why = books:createBusiness(new, name)
      note, account = why, ok and new or ""
    end
  end
  local business = settings.business[account]
  local me = business and business.people[name]
  if account ~= "" and not me then return refuse(response, "Not yours", "You are not on that account.") end
  if me and request.method == "POST" and request.form.person then
    local who = request.form.person:lower()
    local person = nil
    if not request.form.remove then
      local text = request.form.limit or ""
      person = { manager = request.form.manager ~= nil or nil, limit = text ~= "" and whole(text, 0) or nil }
      if text ~= "" and not person.limit then note = "The limit is a whole number." end
    end
    if not note and not (users:exists(who) or settings.seen[who]) then note = "Customer not found." end
    if not note then
      local ok, why = books:setPerson(account, who, person, name)
      note = ok and "Saved." or why
    end
    business = settings.business[account]
    me = business.people[name]
    if not me then return response:redirect("/business") end
  end
  local q = request.query
  if not me then
    if q.new or request.method == "POST" and request.form.open then
      return page(response, "Open a business account", note_(note),
        "<p>Shared by several people, each with a limit.</p>",
        form("/business", session.token, "Open", input("Name", "open")), link("/business", "Back"))
    end
    page(response, "Business accounts", note_(note))
    for _, one in ipairs(books:businessesOf(name)) do
      response:write(link("/business?account=" .. one, one .. ": " .. cash(books:balance(one))))
    end
    return response:write(link("/business?new=1", "Open one"), link("/", "Back"))
  end
  local here = "/business?account=" .. account
  local function change(button, ...)
    return form("/business", session.token, button, hidden("account", account), ...)
  end
  if q.edit and me.manager then
    return page(response, "Add or change", note_(note), change("Save", input("Customer", "person"),
      input("Daily limit (blank for none)", "limit"), '<p><input type="checkbox" name="manager"> May manage</p>'),
      link(here .. "&people=1", "Back"))
  end
  if q.people or request.method == "POST" and request.form.person then
    page(response, "People on " .. account, note_(note))
    for who, person in pairs(business.people) do
      response:write("<p>", e(who), person.manager and " (manager)" or "",
        person.limit and ": " .. person.limit .. " a day" or "", "</p>")
      if me.manager and who ~= name then
        response:write(change("Remove " .. who, hidden("person", who), hidden("remove", "yes")))
      end
    end
    if me.manager then response:write(link(here .. "&edit=1", "Add or change")) end
    return response:write(link(here, "Back"))
  end
  page(response, account, note_(note), "<p>", e(cash(books:balance(account))), "</p>",
    "<p>Your limit: ", me.limit and me.limit .. " a day, " .. books:spentToday(account, name) .. " used" or "none",
    "</p>", big("/send", "Send", { from = account }), link(url("/items", { account = account }), "Items"),
    link("/history?account=" .. account, "Statement"), link("/standing?account=" .. account, "Standing orders"),
    link(here .. "&people=1", "People"), link("/business", "Back"))
end)
