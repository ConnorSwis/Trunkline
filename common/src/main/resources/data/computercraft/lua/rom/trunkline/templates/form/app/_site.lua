-- A form: what visitors send is kept for the owner ('site owner <name>').
local app = require("trunkline.app").new({ name = "__NAME__" })
local kept = app.db:table("messages", { max = 100 })
local often = require("trunkline.limit").new(3, 60) -- at most 3 a minute from one computer

-- The fields of the form. Add one here and it appears on the page.
local form = { submit = "Send", fields = {
  { name = "from", label = "Your name", required = true, max = 40 },
  { name = "text", label = "Message", type = "textarea", required = true, max = 500 } } }

app:get("/", function(c) c:render("_form.lhtml", { form = form }) end)

app:post("/", function(c)
  local values = c:check(form)
  if not values then return c:render("_form.lhtml", { form = form }) end
  if not often:take(tostring(c.request.remoteAddress)) then
    c:flash("Please wait a minute.")
    return c:redirect("/")
  end
  -- A full box loses its oldest message.
  if kept:count() >= 100 then kept:delete(kept:find(nil, { limit = 1 })[1].id) end
  kept:insert(values)
  c:flash("Sent. Thank you.")
  c:redirect("/")
end)

app:get("/messages", "owner", function(c)
  local list, pages = c:paginate(kept:find(nil, { desc = true }), 5)
  c:render("_messages.lhtml", { list = list, pages = pages })
end)

return app:handler()
