-- The bank: sending money and items, and asking for money.
local B = ...
local holdings = require("biz.holdings")
local staff = require("biz.staff")
local e, hidden, form, input, link, note_ = staff.e, staff.hidden, staff.form, staff.input, staff.link, staff.note
local whole, page = staff.whole, staff.page
local domain, peers, users, books, settings, newId = B.domain, B.peers, B.users, B.books, B.settings, B.newId
local unit, itemName, itemNote, things, known, actsFor = B.unit, B.itemName, B.itemNote, B.things, B.known, B.actsFor
local mayMoveItems, ask, pick, payFrom, url, home = B.mayMoveItems, B.ask, B.pick, B.payFrom, B.url, B.home
local page_for, refuse, handlers, waiting, sorted, PER_PAGE = B.page_for, B.refuse, B.handlers, B.waiting, B.sorted, B.PER_PAGE

---------------------------------------------------------------------------- send
local function banks()
  local out = {}
  for peer in pairs(peers) do out[#out + 1] = peer end
  table.sort(out)
  table.insert(out, 1, domain)
  return out
end

local function sendPage(response, session, q, note)
  local name = session.data.name
  local from, to, key = (q.from or name):lower(), (q.to or ""):lower(), q.item
  local bank = q.bank or domain
  if not actsFor(name, from) or key and not mayMoveItems(name, from) then
    return refuse(response, "Not yours", "You may not use that account.")
  end
  if key and books.items:count(from, key) == 0 then return response:redirect("/items") end
  if to ~= "" and bank == domain and (not known(to) or to == from) then
    note, to = "Account not found.", ""
  end
  if to == "" then
    local fields = {}
    if key then
      fields = { hidden("item", key), hidden("from", from) }
    else
      fields = { q.from and hidden("from", from) or payFrom(name),
        #banks() > 1 and pick("Bank", "bank", banks(), domain) or "" }
    end
    return page(response, key and "Give " .. itemName(key) or "Send", note_(note), '<form action="/send">',
      table.concat(fields), input("To", "to"), '<input type="submit" value="Next"></form>', link("/", "Back"))
  end
  if key then
    local have = books.items:count(from, key)
    return page(response, "Give to " .. to, note_(note), "<p>", e(itemName(key)), " (you have ", tostring(have), ")</p>",
      form("/send", session.token, "Ask my phone", hidden("to", to), hidden("from", from), hidden("item", key),
        input("How many", "count", "text", 1)), link("/", "Back"))
  end
  if q.pick and bank == domain then
    page(response, "Give what?", "<p>To ", e(to), "</p>")
    local at = whole(q.page, 1, 1000) or 1
    local keys = sorted(from, "")
    for i = (at - 1) * PER_PAGE + 1, math.min(#keys, at * PER_PAGE) do
      response:write(link(url("/send", { to = to, from = from, item = keys[i] }),
        things(books.items:count(from, keys[i]), keys[i])))
    end
    if #keys == 0 then response:write("<p>You have no items here.</p>") end
    if at * PER_PAGE < #keys then
      response:write(link(url("/send", { to = to, from = from, pick = 1, page = at + 1 }), "Next page"))
    end
    return response:write(link("/", "Back"))
  end
  page(response, "Send to " .. to, note_(note), bank ~= domain and "<p>At " .. e(bank) .. "</p>" or "",
    form("/send", session.token, "Ask my phone", hidden("to", to), hidden("from", from), hidden("bank", bank),
      input("How much (" .. unit() .. ")", "amount")),
    bank == domain and mayMoveItems(name, from) and link(url("/send", { to = to, from = from, pick = 1 }),
      "Send an item instead") or "", link("/", "Back"))
end

handlers["/send"] = page_for(function(request, response, session)
  if request.method ~= "POST" then return sendPage(response, session, request.query) end
  local f, name, to = request.form, session.data.name, (request.form.to or ""):lower()
  local from = (f.from or name):lower()
  if not actsFor(name, from) then return refuse(response, "Not yours", "You may not use that account.") end
  if f.item then
    local count = whole(f.count, 1, holdings.MAX_COUNT)
    if not mayMoveItems(name, from) then return refuse(response, "Not yours", "You may not give those.") end
    if not known(to) or to == from or not count or books.items:count(from, f.item) < count then
      return sendPage(response, session, f, "Check how many.")
    end
    if settings.frozen[from] then return home(response, session, "That account is frozen.") end
    local what = things(count, f.item)
    local asked, why = ask({ id = newId("give"), kind = "gift", payer = name, from = from, to = to, amount = 0,
      show = what, memo = "Gift", items = { { from = from, to = to, key = f.item, count = count } } },
      "Give to " .. to, { what, itemNote(f.item) and itemNote(f.item):sub(1, 60) or nil })
    if not asked then return home(response, session, why) end
    return waiting(response, asked)
  end
  if f.amount == nil then return sendPage(response, session, f) end
  local amount = whole(f.amount)
  if not amount then return home(response, session, "How much?") end
  if settings.frozen[from] then return home(response, session, "That account is frozen.") end
  local p = { id = newId("send"), payer = name, from = from, to = to, amount = amount, memo = "Transfer",
    fee = settings.fee }
  local peer = f.bank
  if peer and peer ~= "" and peer ~= domain then
    if not peers[peer] or not to:match("^[%w_%-]+$") or #to > 32 then
      return home(response, session, "Account not found.")
    end
    p.id, p.kind, p.peer, p.peerTo, p.to = newId("peer"), "peer", peer, to, "#peer:" .. peer
    p.memo = "To " .. to .. " at " .. peer
  elseif not known(to) or to == from then
    return home(response, session, "Account not found.")
  end
  local asked, why = ask(p, "Send money to " .. to)
  if not asked then return home(response, session, why) end
  return waiting(response, asked)
end)

handlers["/request"] = page_for(function(request, response, session)
  local note
  if request.method == "POST" then
    local from, to = (request.form.from or ""):lower(), session.data.name
    local amount = whole(request.form.amount)
    if not users:exists(from) and not settings.seen[from] or from == to then
      note = "Account not found."
    elseif not amount then note = "How much?"
    else
      local p, why = ask({ id = newId("ask"), payer = from, from = from, to = to, amount = amount,
        memo = "Payment request", other = true }, to .. " asks you for money")
      note = p and "Asked. You see it in your statement when they pay." or why
    end
  end
  page(response, "Ask for money", note_(note), form("/request", session.token, "Ask", input("From", "from"),
    input("How much (" .. unit() .. ")", "amount")), link("/", "Back"))
end)
