-- The bank: shop delivery, the checkout protocol and waiting for the phone.
local B = ...
local store = require("trunkline.store")
local http = require("trunkline.http")
local secure = require("trunkline.secure")
local checkout = require("biz.checkout")
local staff = require("biz.staff")
local e, hidden, form, input, link, note_ = staff.e, staff.hidden, staff.form, staff.input, staff.link, staff.note
local page = staff.page
local config, domain, peers, DATA, books, settings = B.config, B.domain, B.peers, B.DATA, B.books, B.settings
local newId, unit, itemName, actsFor, mayMoveItems, shopFor = B.newId, B.unit, B.itemName, B.actsFor, B.mayMoveItems, B.shopFor
local problem, certificate, sessions, phone, site, asking = B.problem, B.certificate, B.sessions, B.phone, B.site, B.asking
local ask, pick, home, page_for, refuse, handlers = B.ask, B.pick, B.home, B.page_for, B.refuse, B.handlers
local waiting = B.waiting

---------------------------------------------------------------------------- shops which deliver from an account
-- A site named here may say which item of the account goes to whoever pays its order.
handlers["/shops"] = page_for(function(request, response, session)
  local name, note = session.data.name, nil
  local mine = { name }
  for _, one in ipairs(books:businessesOf(name)) do
    if mayMoveItems(name, one) then mine[#mine + 1] = one end
  end
  if request.method == "POST" then
    local account = (request.form.account or name):lower()
    if not actsFor(name, account) or not mayMoveItems(name, account) then
      return refuse(response, "Not yours", "You may not use that account.")
    end
    if request.form.stop then
      settings.shops[account] = false
      books:save()
      books:log(name, "stopped delivery from " .. account)
      note = "Stopped."
    else
      local site = (request.form.site or ""):lower()
      -- 60 is what a phone shows.
      if not site:match("^[%w%-]+%.[%w%.%-]+$") or #site > 60 or site == domain then note = "That is not a site."
      else
        local p, why = ask({ id = newId("shop"), kind = "shop", payer = name, from = account, to = site,
          domain = site, amount = 0, show = "your items", memo = "Shop delivery" }, "Let a shop deliver",
          { site, "may hand out items of " .. account, "to whoever pays it" })
        if p then return waiting(response, p) end
        note = why
      end
    end
  end
  page(response, "Shop delivery", note_(note),
    "<p>Purchases move stock from the shop's account to the buyer's account.</p>")
  for _, account in ipairs(mine) do
    if shopFor(account) then
      response:write("<p>", e(account), ": ", e(shopFor(account)), "</p>",
        form("/shops", session.token, "Stop " .. account, hidden("account", account), hidden("stop", "yes")))
    end
  end
  response:write("<h2>Allow a shop</h2>", form("/shops", session.token, "Ask my phone",
    #mine > 1 and pick("Account", "account", mine, name) or "", input("Shop's name", "site")), link("/", "Back"))
end)

---------------------------------------------------------------------------- paying, refunds and agreements
-- The checkout protocol (docs/PAYMENTS.md) is biz.checkout's: /pay, /refund, /receipt, /settle, payments
-- between banks and agreements to take money. The books, the phones and the sign-in are this bank's.
-- What happens to payments, kept for this computer's programs and the subscribers of the settings.
local journal = assert(require("trunkline.events").open({ dir = DATA .. "/events", src = domain }))
assert(store.writeTable(DATA .. "/events/subscribers", {})) -- the settings are the list
for _, one in ipairs(config.subscribers or {}) do
  local ok, _, why = journal:subscribe(one.url, one.key, one.types)
  if not ok then problem("Subscriber " .. tostring(one.url) .. ": " .. tostring(why)) end
end

local pages, desk = assert(checkout.handlers({
  events = journal,
  ledger = books, approve = phone, cert = certificate(), domain = domain, name = config.name or domain,
  unit = unit(), peers = peers, shop = shopFor, itemName = itemName, sign = secure.sign,
  verify = secure.verifySigned, get = http.get,
  accounts = site.checkout,
}))
-- One sign-in and one form token for the whole site.
desk.sessions = sessions
local function signedPage(route, button)
  local work = page_for(function(request, response)
    if button and request.method == "POST" then request.form[button] = request.form[button] or "yes" end
    return pages[route](request, response)
  end)
  handlers[route] = work
  return work
end
signedPage("/pay", "pay")
signedPage("/refund", "refund")
signedPage("/mandate", "agree")

-- Sellers ask these with signed statements; people cancel on the same address with the form of the page.
local cancelPage = page_for(pages["/mandate/cancel"])
handlers["/mandate/cancel"] = function(request, response)
  if request.method == "POST" and not request.form._token then return pages["/mandate/cancel"](request, response) end
  return cancelPage(request, response)
end
for _, route in ipairs({ "/mandate/status", "/charge", "/receipt", "/settle" }) do handlers[route] = pages[route] end

handlers["/wait"] = page_for(function(request, response, session)
  local p = asking:get(request.query.id or "")
  if not p then
    if desk.pending[request.query.id or ""] then return pages["/wait"](request, response) end
    return home(response, session, "That is over. Look at your statement.")
  end
  if p.payer ~= session.data.name and p.by ~= session.data.name then
    return home(response, session, "That is over. Look at your statement.")
  end
  asking:settle(p)
  page(response, "Payment", "<p>", e(asking:say(p)), "</p>")
  if p.state == "asked" or p.state == "paying" then
    response:write(link("/approvals", "Confirm on your phone"), link("/wait?id=" .. p.id, "Check again"))
  elseif p.back then
    response:write(link(p.back, "Continue"))
  else
    response:write(link("/", "Back"))
  end
end)

B.journal, B.pages, B.desk = journal, pages, desk
