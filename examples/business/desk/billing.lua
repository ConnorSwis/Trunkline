-- The desk section for invoices of biz.billing kept in /srv/billing: what is open or paid, what a person
-- has to check, and payments taken by hand. A computer without that folder has no such section.
package.path = "/pkg/business/?.lua;/pkg/desk/?.lua;" .. package.path
local billing = require("biz.billing")

local DIR, SHOWN = "/srv/billing", 100

return function(env)
  if not fs.isDir(DIR) then return nil end
  -- What is done here is told to subscribers like what a program does.
  local events = require("trunkline.events").open()
  local books = billing.open(DIR, { events = events })
  if not books then return nil end
  local function by(ctx) return ctx.who or "console" end
  local function state(one)
    if one.cancelled then return "cancelled" end
    if one.fulfillment == "review" then return "to check" end
    if one.settlement ~= "open" then return tostring(one.settlement) end
    return one.approval == "approved" and "approved, not paid" or "not paid"
  end
  local function done(ok, _, message, text)
    if events then pcall(events.deliver, events) end
    if not ok then return nil, message or "That did not work." end
    return text
  end
  return env.desk.section({ id = "billing", title = "Invoices",
    view = function()
      local all = books:list() or {}
      -- What needs a person first, then what is open.
      local rank = { ["to check"] = 1, ["not paid"] = 2, ["approved, not paid"] = 2 }
      table.sort(all, function(a, b)
        local x, y = rank[state(a)] or 3, rank[state(b)] or 3
        if x ~= y then return x < y end
        return tostring(a.id) < tostring(b.id)
      end)
      local rows = {}
      for i = 1, math.min(#all, SHOWN) do
        local one, actions = all[i], {}
        if state(one) == "to check" then actions = { "handed", "again" }
        elseif not one.cancelled then
          actions = one.settlement == "open" and { "paid", "cancel" } or { "cancel" }
        end
        rows[#rows + 1] = { id = tostring(one.id), text = tostring(one.what or one.id) .. ", " .. tostring(one.amount),
          note = state(one) .. ", " .. tostring(one.subject), actions = actions }
      end
      return { figures = { { label = "Invoices", value = #all } },
        lists = { { title = "Invoices", empty = "No invoices.", rows = rows } } }
    end,
    actions = {
      paid = { label = "Paid by hand", confirm = "Mark this as paid?", run = function(_, ctx)
        local ok, code, message = books:settleManual(ctx.row, by(ctx), "taken at the desk")
        return done(ok, code, message, "Marked as paid.")
      end },
      cancel = { label = "Cancel", confirm = "Cancel this invoice?", run = function(_, ctx)
        local ok, code, message = books:cancel(ctx.row, by(ctx))
        return done(ok, code, message, "Cancelled.")
      end },
      handed = { label = "It was delivered", run = function(_, ctx)
        local ok, code, message = books:resolve(ctx.row, "done", by(ctx))
        return done(ok, code, message, "Marked as delivered.")
      end },
      again = { label = "Not delivered", run = function(_, ctx)
        local ok, code, message = books:resolve(ctx.row, "retry", by(ctx))
        return done(ok, code, message, "It will be tried again.")
      end },
    },
  })
end
