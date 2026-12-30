-- One thing to pay for, through a bank (examples/README.md). The owner ('site owner <name>') sets what and how much,
-- and sees who paid. What they get for it is up to you.
local app = require("trunkline.app").new({ name = "__NAME__" })
local settings = app.db:table("item", { max = 1 })
local payments = app.db:table("payments", { max = 400, index = { "ref" } })
-- The bank's client is a module of examples/business (examples/README.md), copied to /pkg/business.
if app.config.bank then package.path = "/pkg/business/?.lua;/pkg/members/?.lua;/pkg/desk/?.lua;" .. package.path end
local pay = app.config.bank and require("biz.pay").new({
  bank = app.config.bank, account = app.config.account, db = app.db })
-- To tell another computer of each payment (a bell, your books), open a journal and give it to pay.new:
--   local journal = assert(require("trunkline.events").open({ dir = "/srv/__NAME__-events" }))
--   journal:subscribe("https://bell.craft/events", "a key of 16 characters or more", { "payment.*" })
--   pay.new({ ..., events = journal })
-- A program which serves then calls journal:deliver() every few seconds (docs/PAYMENTS.md, "Events").

local form = { submit = "Pay", fields = { { name = "who", label = "Your name", required = true, max = 32 } } }
local setForm = { submit = "Save", fields = {
  { name = "what", label = "What for", required = true, max = 40 },
  { name = "price", label = "Price", required = true, max = 7 } } }

local function item() return settings:find(nil, { limit = 1 })[1] end

local function front(c) c:render("_pay.lhtml", { item = item(), open = pay ~= nil, form = form }) end

app:get("/", front)

app:post("/", function(c)
  local values = c:check(form)
  local current = item()
  if not values then return front(c) end
  if not pay or not current then return c:notFound() end
  local order, _, why = pay:request(current.price, { back = c:url("/paid"),
    buyer = tostring(c.request.remoteAddress), info = { what = current.what, who = values.who } })
  if not order then
    c:flash(why)
    return c:redirect("/")
  end
  c:redirect(order.url)
end)

-- The bank sends the payer here. claim() is true once, so a payment is never counted twice.
app:get("/paid", function(c)
  local ref = c.query.order or ""
  local order = pay and pay:claim(ref)
  if order then
    -- A full list loses its oldest entry: a new payment is always written down.
    if payments:count() >= 400 then payments:delete(payments:find(nil, { limit = 1 })[1].id) end
    payments:insert({ ref = ref, what = order.info.what, who = order.info.who, price = order.amount })
  end
  c:render("_thanks.lhtml", { paid = payments:find({ ref = ref })[1] })
end)

app:get("/set", "owner", function(c) c:render("_set.lhtml", { spec = setForm }) end)

app:post("/set", "owner", function(c)
  local values = c:check(setForm)
  local price = values and tonumber(values.price)
  if not price or price % 1 ~= 0 or price < 1 then
    c:flash("The price is a whole number.")
    return c:render("_set.lhtml", { spec = setForm })
  end
  local current = item()
  if current then
    settings:update(current.id, { what = values.what, price = price })
  else
    settings:insert({ what = values.what, price = price })
  end
  c:redirect("/")
end)

app:get("/payments", "owner", function(c)
  local list, pages = c:paginate(assert(payments:find(nil, { desc = true })), 5)
  c:render("_payments.lhtml", { list = list, pages = pages })
end)

return app:handler()
