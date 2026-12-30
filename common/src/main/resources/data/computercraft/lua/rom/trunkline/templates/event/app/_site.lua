-- A sign-up list. The owner ('site owner <name>') sees the names.
local app = require("trunkline.app").new({ name = "__NAME__" })
local guests = app.db:table("guests", { max = 100 })
local often = require("trunkline.limit").new(3, 60)

local form = { submit = "I am coming", fields = {
  { name = "name", label = "Your name", required = true, max = 40 } } }

local function front(c) c:render("_event.lhtml", { form = form, count = guests:count() }) end

app:get("/", front)

app:post("/", function(c)
  local values = c:check(form)
  if not values then return front(c) end
  if not often:take(tostring(c.request.remoteAddress)) then
    c:flash("Please wait a minute.")
  elseif #guests:find({ name = values.name }) > 0 then
    c:flash("That name is on the list.")
  elseif guests:count() >= 100 then
    c:flash("The list is full.")
  else
    guests:insert({ name = values.name })
    c:flash("You are on the list.")
  end
  c:redirect("/")
end)

app:get("/list", "owner", function(c)
  local list, pages = c:paginate(guests:find(), 8)
  c:render("_list.lhtml", { list = list, pages = pages })
end)

app:post("/remove/:id", "owner", function(c)
  guests:delete(c.params.id)
  c:redirect("/list")
end)

return app:handler()
