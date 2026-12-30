-- The bank: the front page, the statement and the small parts of pages.
local B = ...
local http = require("trunkline.http")
local staff = require("biz.staff")
local layout = require("trunkline.layout")
local e, hidden, form, input, link, whole = staff.e, staff.hidden, staff.form, staff.input, staff.link, staff.whole
local page = staff.page
local config, domain, books, settings, sign, cash = B.config, B.domain, B.books, B.settings, B.sign, B.cash
local itemName, isOwner, isStaff, mayOpen, actsFor, label = B.itemName, B.isOwner, B.isStaff, B.mayOpen, B.actsFor, B.label
local mismatch, phone, site = B.mismatch, B.phone, B.site

local function secret(text, name) return input(text, name, "password") end

local function pick(text, name, options, chosen)
  local out = { "<p>", e(text), ' <select name="', name, '">' }
  for _, option in ipairs(options) do
    out[#out + 1] = "<option" .. (option == chosen and " selected" or "") .. ">" .. e(option) .. "</option>"
  end
  return table.concat(out) .. "</select></p>"
end

-- The accounts a person may pay from: their own first.
local function payFrom(who, chosen)
  local list = books:businessesOf(who)
  if #list == 0 then return "" end
  table.insert(list, 1, who)
  return pick("From", "from", list, chosen)
end

local function big(action, text, fields)
  local out = { '<form action="', action, '">' }
  for name, value in pairs(fields or {}) do out[#out + 1] = hidden(name, value) end
  out[#out + 1] = '<input type="submit" value="' .. e(text) .. '"></form>'
  return table.concat(out)
end

local function url(where, query)
  return where .. "?" .. http.buildQuery(query)
end

-- What an entry did to an account, and who was on the other side.
local function movement(entry, account)
  local out, parts = entry.from == account, {}
  if entry.amount > 0 then parts[1] = (out and "-" or "+") .. entry.amount .. sign() end
  for _, move in ipairs(entry.items or {}) do
    parts[#parts + 1] = (move.to == account and "+" or "-") .. move.count .. " " .. itemName(move.key)
  end
  return table.concat(parts, ", "), label(out and entry.to or entry.from)
end

local function historyLines(response, account, first, n)
  -- Members who took over a name do not read what the earlier one did.
  local all = books:history(account, first + n, type(settings.seen[account]) == "number" and settings.seen[account] or nil)
  for i = first + 1, #all do
    local entry = all[i]
    local what, other = movement(entry, account)
    response:write("<p>", e(what), " ", e(other), " - ",
      e(entry.memo or ""), entry.by and " (" .. e(entry.by) .. ")" or "",
      entry.reason and ": " .. e(entry.reason) or "", "</p>")
  end
  if #all == 0 then response:write("<p>Nothing yet.</p>") end
  return #all == first + n
end

local function offersFor(name)
  local n = 0
  for _, offer in ipairs(books:offersOf(name)) do
    if offer.to == name then n = n + 1 end
  end
  return n
end

local function home(response, session, note)
  local name = session.data.name
  page(response, config.name or domain)
  response:write(layout.note(note))
  if not name then
    return response:write("<h2>Sign in</h2>", form("/", session.token, "Sign in",
      input("Name", "name"), secret("Password", "password")), site.members:link(),
      mayOpen() and '<p><a href="/open">Open an account</a></p>' or "<p>Ask at the counter for an account.</p>")
  end
  local wrong = mismatch()
  if wrong then response:write(layout.note(wrong, true)) end
  response:write("<p>", e(name), ": ", e(cash(books:balance(name))), "</p>")
  local frozen = settings.frozen[name]
  if frozen then response:write("<p><b>Your account is frozen: ", e(frozen.reason), "</b></p>") end
  response:write(big("/send", "Send"), big("/counter", "Deposit and withdraw"), big("/items", "My items"),
    big("/more", "More"))
  local offers = offersFor(name)
  if offers > 0 then response:write(link("/offers", offers == 1 and "1 offer for you" or offers .. " offers for you")) end
  response:write("<h2>Lately</h2>")
  historyLines(response, name, 0, 3)
end

-- A handler which needs a signed-in person, and a matching form token for anything that changes something.
-- A handler which needs a signed-in person, and a matching form token for anything that changes something.
local function page_for(work, anonymous) return site:guard(work, anonymous) end

local function refuse(response, title, why) return site:refuse(response, title, why) end

local handlers = {}
-- "/" (the front page and signing in), "/out", "/open" and "Sign in with".
site:mount(handlers)

-- A page which waits for the answer on the phone.
local function waiting(response, p)
  return response:redirect("/wait?id=" .. p.id)
end

handlers["/link"] = page_for(function(request, response, session)
  local confirm, _, message = phone:link(session.data.name)
  if not confirm then return page(response, "Not now", "<p>", e(message), "</p>", link("/", "Back")) end
  page(response, "Link your phone", "<p>Install ", e(domain), " on your phone, open this page there.</p>",
    link("trunkline:install", "Install this app"), link(confirm, "Link this phone"),
    "<p>The link works for 5 minutes.</p>", link("/", "Back"))
end)

handlers["/approvals"] = page_for(function(_, response, session)
  page(response, "Waiting for your yes")
  local waiting = phone:waiting(session.data.name)
  for _, one in ipairs(waiting) do response:write(link(one.link, one.title)) end
  if #waiting == 0 then response:write("<p>Nothing is waiting.</p>") end
  response:write(link("/", "Back"))
end)

handlers["/more"] = page_for(function(_, response, session)
  local name, desk = session.data.name, staff.deskHost()
  page(response, "More", link("/history", "Statement"), link("/request", "Ask for money"),
    link("/offers", "Offers"), link("/swap", "Offer a swap"), link("/standing", "Standing orders"),
    link("/business", "Business accounts"), link("/link", "Link your phone"), link("/approvals", "Waiting for your yes"), link("/shops", "Shop delivery"),
    link("/mandate/cancel", "Who may take money"), link("/prices", "Prices"))
  if desk and isStaff(name) then
    response:write(link("https://" .. desk .. "/desk", "Owner's desk"))
  else
    if isStaff(name) then response:write(link("/staff", "Staff desk")) end
    if isOwner(name) then response:write(link("/owner", "Owner's desk")) end
  end
  response:write(form("/out", session.token, "Sign out"), link("/", "Back"))
end)

handlers["/history"] = page_for(function(request, response, session)
  local account = (request.query.account or session.data.name):lower()
  if not actsFor(session.data.name, account) then return refuse(response, "Not yours", "You may not see that.") end
  local at = whole(request.query.page, 1, 100000) or 1
  page(response, "Statement", "<p>", e(account), ": ", e(cash(books:balance(account))), "</p>")
  local more = historyLines(response, account, (at - 1) * 10, 10)
  local base = "/history?account=" .. http.urlencode(account) .. "&page="
  if at > 1 then response:write(link(base .. (at - 1), "Newer")) end
  if more then response:write(link(base .. (at + 1), "Older")) end
  response:write(link("/", "Back"))
end)

B.secret, B.pick, B.payFrom, B.big, B.url, B.movement = secret, pick, payFrom, big, url, movement
B.historyLines, B.offersFor, B.home, B.page_for, B.refuse, B.handlers = historyLines, offersFor, home, page_for, refuse, handlers
B.waiting = waiting
