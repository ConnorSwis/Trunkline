-- The members' club: anyone may ask to join, the owner lets people in.
local app = require("trunkline.app").new({ name = "__NAME__", signup = true })
local notes = app.db:table("notes", { max = 200 })

local form = { submit = "Post", fields = { { name = "text", label = "Notice", required = true, max = 200 } } }

local function board(c)
  local list, pages = c:paginate(notes:find(nil, { desc = true }), 8)
  c:render("_board.lhtml", { form = form, notes = list, pages = pages })
end

app:get("/board", "user", board)

app:post("/board", "member", function(c)
  local values = c:check(form)
  if not values then return board(c) end
  if notes:count() >= 200 then notes:delete(notes:find(nil, { limit = 1 })[1].id) end
  notes:insert({ by = c.user.display, text = values.text })
  c:redirect("/board")
end)

app:get("/people", "owner", function(c)
  local names = app.users.data:list()
  table.sort(names)
  local list, pages = c:paginate(names, 6)
  local people = {}
  for i, name in ipairs(list) do
    people[i] = { name = name, member = app:rolesOf(name).member == true }
  end
  c:render("_people.lhtml", { people = people, pages = pages })
end)

app:post("/people/:name", "owner", function(c)
  local name = c.params.name
  if app.users:exists(name) then app:setRole(name, "member", not app:rolesOf(name).member) end
  c:redirect("/people")
end)

return app:handler()
