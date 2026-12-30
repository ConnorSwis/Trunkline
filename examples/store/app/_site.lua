-- The shop: goods, payment through a bank (docs/PAYMENTS.md), and orders for the owner to deliver.
local app = require("trunkline.app").new({ name = "__NAME__" })
local hooks = require("trunkline.hooks")
local goods = app.db:table("goods", { max = 50 })
local sales = app.db:table("sales", { max = 400, index = { "ref" } })
-- The bank's client is a module of examples/business (examples/README.md), copied to /pkg/business.
if app.config.bank then package.path = "/pkg/business/?.lua;/pkg/members/?.lua;/pkg/desk/?.lua;" .. package.path end
local pay = app.config.bank and require("biz.pay").new({
  bank = app.config.bank, account = app.config.account, db = app.db })

local form = { submit = "Add", fields = {
  { name = "name", label = "Name", required = true, max = 40 },
  { name = "price", label = "Price", required = true, max = 7 },
  { name = "stock", label = "How many", required = true, max = 7 } } }

app:get("/", function(c)
  c:render("_list.lhtml", { goods = goods:find(), open = pay ~= nil })
end)

app:post("/buy/:id", function(c)
  local item = goods:get(c.params.id)
  local who = (c.form.who or ""):sub(1, 32)
  if not pay or not item or item.stock < 1 then return c:notFound() end
  if who == "" then
    c:flash("Say who it is for.")
    return c:redirect("/")
  end
  local order, _, why = pay:request(item.price, { back = c:url("/paid"),
    buyer = tostring(c.request.remoteAddress), info = { good = item.id, item = item.name, who = who } })
  if not order then
    c:flash(why)
    return c:redirect("/")
  end
  c:redirect(order.url)
end)

-- The bank sends the buyer here. claim() is true once, so an order is never counted twice.
app:get("/paid", function(c)
  local ref = c.query.order or ""
  local order = pay and pay:claim(ref)
  if order then
    -- A full list makes room: a paid order must always reach the owner.
    if sales:count() >= 400 then
      local oldest = sales:find({ sent = true }, { limit = 1 })[1] or sales:find(nil, { limit = 1 })[1]
      sales:delete(oldest.id)
    end
    sales:insert({ ref = ref, item = order.info.item, who = order.info.who, price = order.amount, sent = false })
    local item = goods:get(order.info.good)
    if item then goods:update(item.id, { stock = math.max(0, item.stock - 1) }) end
    hooks.emit("order", { item = order.info.item, who = order.info.who, amount = order.amount })
  end
  local found = sales:find({ ref = ref })
  c:render("_thanks.lhtml", { sale = found[1], ref = ref })
end)

app:get("/add", "owner", function(c) c:render("_add.lhtml", { form = form }) end)

app:post("/add", "owner", function(c)
  local values = c:check(form)
  local price, stock = values and tonumber(values.price), values and tonumber(values.stock)
  if not price or price % 1 ~= 0 or price < 1 or not stock or stock % 1 ~= 0 or stock < 0 then
    c:flash("Price and number are whole numbers.")
    return c:render("_add.lhtml", { form = form })
  end
  goods:insert({ name = values.name, price = price, stock = stock })
  c:redirect("/")
end)

app:post("/remove/:id", "owner", function(c)
  goods:delete(c.params.id)
  c:redirect("/")
end)

app:get("/orders", "owner", function(c)
  local list, pages = c:paginate(assert(sales:find(nil, { desc = true })), 5)
  c:render("_orders.lhtml", { sales = list, pages = pages })
end)

app:post("/sent/:id", "owner", function(c)
  sales:update(c.params.id, { sent = true })
  c:redirect("/orders")
end)

return app:handler()
