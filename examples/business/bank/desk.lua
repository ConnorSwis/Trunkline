-- The bank: the bank's section of the desk.
local B = ...
local ledger = require("biz.ledger")
local holdings = require("biz.holdings")
local staff = require("biz.staff")
local whole = staff.whole
local owner, DATA, users, books, settings, money = B.owner, B.DATA, B.users, B.books, B.settings, B.money
local cash, itemName, things, known, mayOpen, label = B.cash, B.itemName, B.things, B.known, B.mayOpen, B.label
local mismatch, counter, vault, TILL, market, movement = B.mismatch, B.counter, B.vault, B.TILL, B.market, B.movement
local sorted, admin, candidates = B.sorted, B.admin, B.candidates

---------------------------------------------------------------------------- the bank's section of the desk
local function customers()
  local seen, list = {}, {}
  local function add(name)
    if not seen[name] then seen[name], list[#list + 1] = true, name end
  end
  for _, name in ipairs(users.data:list()) do add(name) end
  for name in pairs(settings.seen) do add(name) end
  table.sort(list, function(a, b)
    if (settings.frozen[a] ~= nil) ~= (settings.frozen[b] ~= nil) then return settings.frozen[a] ~= nil end
    return a < b
  end)
  return list
end

local function by(ctx) return ctx.who or "console" end

local function statement(name)
  local out = {}
  for _, entry in ipairs(books:history(name, 4, type(settings.seen[name]) == "number" and settings.seen[name] or nil)) do
    local what, other = movement(entry, name)
    out[#out + 1] = what .. " " .. other
  end
  return name .. " has " .. cash(books:balance(name)) .. ". " .. (#out > 0 and table.concat(out, ", ") or "No movements.")
end

local function code() return { name = "code", label = "Number on the bank's screen", required = true, max = 6 } end

local moneyPick = { name = "item", label = "Item (lay it in the counter)", type = "select", options = {} }

local pricedPick = { name = "item", label = "Item (lay it in the counter)", type = "select", options = {} }
local function number(name, label, required) return { name = name, label = label, required = required, max = 7 } end

local section = require("ownerdesk.desk").section({
  id = "bank", title = "Bank",
  view = function()
    local s, rows, done, coins, warnings = books:summary(), {}, {}, {}, {}
    for _, name in ipairs(customers()) do
      local frozen, kinds = settings.frozen[name], #sorted(name, "")
      rows[#rows + 1] = { id = name, text = name,
        note = cash(books:balance(name)) .. (kinds > 0 and ", " .. kinds .. " kinds of item" or "")
          .. (frozen and ", frozen: " .. frozen.reason or ""),
        actions = { "statement", "items", "deposit", "payout", frozen and "unfreeze" or "freeze" } }
    end
    for i, entry in ipairs(staff.actions(DATA .. "/audit", 6)) do
      done[#done + 1] = { id = "done" .. i, text = entry.by .. ": " .. entry.what, note = staff.ago(entry.at) }
    end
    for _, one in ipairs(money().list) do
      coins[#coins + 1] = { id = one.item, text = itemName(one.item), note = cash(one.value), actions = { "dropmoney" } }
    end
    for i, one in ipairs(settings.problems or {}) do
      warnings[#warnings + 1] = { id = "warn" .. i, text = one.text, note = staff.ago(one.at) }
    end
    moneyPick.options = candidates()
    local prices, keys = {}, {}
    for key in pairs(select(2, counter:lying())) do keys[#keys + 1] = key end
    table.sort(keys)
    pricedPick.options = keys
    for _, key in ipairs(market:list()) do
      prices[#prices + 1] = { id = key, text = itemName(key), note = market:text(key) .. "; holds "
        .. books.items:count(TILL, key) .. " of " .. settings.prices[key].limit,
        actions = { "price", "dropprice", "stockin", "stockout" } }
    end
    return {
      figures = { { label = "Owed to customers", value = s.owed },
        { label = "In the vault", value = holdings.cash(money(), vault:counts(), books.items:held()) },
        { label = "Fees to take", value = s.earned }, { label = "Deposits today", value = s.deposits },
        { label = "Withdrawals today", value = s.withdrawals },
        { label = "Transfer fee", value = settings.fee },
        { label = "Anyone may open", value = mayOpen() and "yes" or "no" } },
      notes = { mismatch() or "The books match the vault." },
      lists = {
        { title = "Customers", empty = "None yet.", rows = rows, actions = { "find", "open" } },
        { title = "What counts as money", empty = "Nothing counts as money.", rows = coins,
          actions = { "addmoney", "unit" } },
        { title = "Prices", empty = "Nothing is bought or sold.", rows = prices,
          actions = { "addprice" } },
        { title = "Till", rows = { { id = "till", text = "Money", note = cash(books:balance(TILL)),
          actions = { "tillin", "tillout" } } } },
        { title = "Rules and corrections", rows = {}, actions = { "rules", "fees", "correct", "correctitem" } },
        { title = "Warnings", empty = "None.", rows = warnings,
          actions = #warnings > 0 and { "dismiss" } or {} },
        { title = "Done lately", empty = "Nothing yet.", rows = done },
      },
    }
  end,
  actions = {
    find = { label = "Look up", fields = { { name = "name", label = "Customer", required = true, max = 64 } },
      run = function(values)
        local name = values.name:lower()
        if not known(name) then return nil, "No such customer." end
        return statement(name)
      end },
    open = { label = "Open account", fields = { { name = "name", label = "Name", required = true, max = 32 },
      { name = "password", label = "Password", type = "password", required = true, max = 128 } },
      run = function(values, ctx)
        local new, why = admin.open(by(ctx), values.name, values.password)
        if not new then return nil, why end
        return "Opened " .. new .. "."
      end },
    statement = { label = "Statement", run = function(_, ctx) return statement(ctx.row) end },
    items = { label = "Items", run = function(_, ctx)
      local out = {}
      for _, key in ipairs(sorted(ctx.row, "")) do out[#out + 1] = things(books.items:count(ctx.row, key), key) end
      return #out > 0 and table.concat(out, ", "):sub(1, 190) or "No items."
    end },
    freeze = { label = "Freeze", confirm = "Freeze this account? Nothing can leave it.",
      fields = { { name = "reason", label = "Why", required = true, max = 80 } },
      run = function(values, ctx) return admin.freeze(by(ctx), ctx.row, values.reason, ctx.role == "owner") end },
    unfreeze = { label = "Unfreeze", run = function(_, ctx)
      return admin.unfreeze(by(ctx), ctx.row, ctx.role == "owner")
    end },
    deposit = { label = "Deposit for them", fields = { code() },
      run = function(values, ctx) return admin.deposit(by(ctx), ctx.row, values.code) end },
    payout = { label = "Pay out", confirm = "Ask their phone for this?",
      fields = { code(), { name = "amount", label = "Money", max = 7 },
        { name = "item", label = "Or item (name or id)", max = 160 }, { name = "count", label = "How many", max = 6 } },
      run = function(values, ctx)
        local p, why = admin.payOut(by(ctx), ctx.row, whole(values.amount), values.code, values.item,
          whole(values.count, 1, holdings.MAX_COUNT))
        if not p then return nil, why end
        return "Asked on their phone. Handed out at the counter when they approve."
      end },
    addmoney = { label = "Add money item", role = "owner", confirm = "Take this as money from now on?",
      fields = { moneyPick, { name = "value", label = "Value of one", required = true, max = 6 } },
      run = function(values, ctx)
        return admin.addMoney(by(ctx), values.item, whole(values.value, 1, holdings.MAX_VALUE))
      end },
    dropmoney = { label = "Remove", role = "owner", confirm = "Stop taking this as money?",
      run = function(_, ctx) return admin.dropMoney(by(ctx), ctx.row) end },
    unit = { label = "Name the unit", role = "owner", fields = { { name = "unit", label = "Unit", required = true,
      max = 16 }, { name = "sign", label = "Short sign", max = 3 } },
      run = function(values, ctx) return admin.unit(by(ctx), values.unit, values.sign) end },
    rules = { label = "Change the rules", role = "owner", confirm = "Change the rules of the bank?", fields = {
      { name = "fee", label = "Fee per transfer (0-100)", required = true, max = 3 },
      { name = "open", label = "Anyone may open an account", type = "select", options = { "yes", "no" } } },
      run = function(values, ctx)
        return admin.rules(by(ctx), whole(values.fee, 0, 100), values.open ~= "no")
      end },
    fees = { label = "Take the fees", role = "owner", confirm = "Move the earned fees to the owner's account?",
      run = function(_, ctx) return admin.takeFees(by(ctx), owner) end },
    correct = { label = "Correct money", role = "owner",
      confirm = "Move this money? It stays in both statements with your name.", fields = {
        { name = "from", label = "From (account, cash or #fees)", required = true, max = 64 },
        { name = "to", label = "To", required = true, max = 64 },
        { name = "amount", label = "Amount", required = true, max = 7 },
        { name = "reason", label = "Why", required = true, max = 80 } },
      run = function(values, ctx)
        return admin.correct(by(ctx), values.from, values.to, whole(values.amount), values.reason)
      end },
    correctitem = { label = "Correct items", role = "owner",
      confirm = "Move these items? It stays in both statements with your name.", fields = {
        { name = "from", label = "From (account or cash)", required = true, max = 64 },
        { name = "to", label = "To", required = true, max = 64 },
        { name = "item", label = "Item id", required = true, max = 160 },
        { name = "count", label = "How many", required = true, max = 6 },
        { name = "reason", label = "Why", required = true, max = 80 } },
      run = function(values, ctx)
        return admin.correctItem(by(ctx), values.from, values.to, values.item,
          whole(values.count, 1, holdings.MAX_COUNT), values.reason)
      end },
    addprice = { label = "Add a price", role = "owner", fields = { pricedPick, number("pays", "The bank pays"),
        number("charges", "It charges"), number("limit", "Holds at most", true) },
      run = function(values, ctx)
        return admin.setPrice(by(ctx), values.item, whole(values.pays, 1, ledger.MAX),
          whole(values.charges, 1, ledger.MAX), whole(values.limit, 1, holdings.MAX_COUNT))
      end },
    price = { label = "Change", role = "owner", fields = { number("pays", "The bank pays"),
        number("charges", "It charges"), number("limit", "Holds at most", true) },
      run = function(values, ctx)
        return admin.setPrice(by(ctx), ctx.row, whole(values.pays, 1, ledger.MAX),
          whole(values.charges, 1, ledger.MAX), whole(values.limit, 1, holdings.MAX_COUNT))
      end },
    dropprice = { label = "Remove", role = "owner", confirm = "Stop buying and selling this?",
      run = function(_, ctx) return admin.dropPrice(by(ctx), ctx.row) end },
    stockin = { label = "Stock it", role = "owner", confirm = "Move from the owner's account into the till?",
      fields = { number("count", "How many", true) },
      run = function(values, ctx)
        return admin.tillItems(by(ctx), ctx.row, whole(values.count, 1, holdings.MAX_COUNT), true)
      end },
    stockout = { label = "Take back", role = "owner", confirm = "Move from the till to the owner's account?",
      fields = { number("count", "How many", true) },
      run = function(values, ctx)
        return admin.tillItems(by(ctx), ctx.row, whole(values.count, 1, holdings.MAX_COUNT), false)
      end },
    tillin = { label = "Put money in", role = "owner", confirm = "Move money into the till?",
      fields = { number("amount", "Amount", true), { name = "from", label = "From", type = "select",
        options = { "my account", "fees" } } },
      run = function(values, ctx)
        local account = owner
        if values.from == "fees" then account = ledger.FEES end
        return admin.tillMoney(by(ctx), account, whole(values.amount), true)
      end },
    tillout = { label = "Take money out", role = "owner", confirm = "Move money from the till to the owner?",
      fields = { number("amount", "Amount", true) },
      run = function(values, ctx) return admin.tillMoney(by(ctx), owner, whole(values.amount), false) end },
    dismiss = { label = "I have looked", role = "owner", run = function(_, ctx) return admin.dismiss(by(ctx)) end },
  },
})

B.section = section
