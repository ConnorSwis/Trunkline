-- The business site: pages, a contact form, and the messages for the owner.
local app = require("trunkline.app").new({ name = "__NAME__" })
local hooks = require("trunkline.hooks")
local messages = app.db:table("messages", { max = 100 })
local often = require("trunkline.limit").new(3, 60)

local form = { submit = "Send", fields = {
  { name = "from", label = "Your name", required = true, max = 40 },
  { name = "text", label = "Message", type = "textarea", required = true, max = 500 } } }

app:get("/contact", function(c) c:render("_contact.lhtml", { form = form }) end)

app:post("/contact", function(c)
  local values = c:check(form)
  if not values then return c:render("_contact.lhtml", { form = form }) end
  if not often:take(tostring(c.request.remoteAddress)) then
    c:flash("Please wait a minute.")
    return c:redirect("/contact")
  end
  -- The oldest goes when the box is full.
  if messages:count() >= 100 then messages:delete(messages:find(nil, { limit = 1 })[1].id) end
  messages:insert(values)
  hooks.emit("message", { from = values.from })
  c:flash("Thank you. We will answer soon.")
  c:redirect("/contact")
end)

app:get("/messages", "owner", function(c)
  local list, pages = c:paginate(assert(messages:find(nil, { desc = true })), 5)
  c:render("_messages.lhtml", { list = list, pages = pages })
end)

return app:handler()
