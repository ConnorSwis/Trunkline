-- The status page: the owner sets what is up, or other computers report it with trunkline.hooks
-- (event "status" with {service = "mail", state = "up"}). /api.json is for programs.
local app = require("trunkline.app").new({ name = "__NAME__" })
local services = app.db:table("services", { max = 30, index = { "name" } })
local events = app.db:table("events", { max = 20 })

local form = { submit = "Set", fields = {
  { name = "name", label = "Service", required = true, max = 32 },
  { name = "state", label = "State", type = "select", options = { "up", "down" } } } }

local function set(name, state)
  if type(name) ~= "string" or name == "" or #name > 32 or (state ~= "up" and state ~= "down") then return end
  local found = services:find({ name = name })
  if found[1] then
    services:update(found[1].id, { state = state })
  else
    services:insert({ name = name, state = state })
  end
end

local function note(text)
  if events:count() >= 20 then events:delete(events:find(nil, { limit = 1 })[1].id) end
  events:insert({ text = tostring(text):sub(1, 80) })
end

app:get("/", function(c)
  c:render("_status.lhtml", { services = services:find(nil, { sort = "name" }),
    events = events:find(nil, { desc = true, limit = 5 }), form = form })
end)

app:post("/", "owner", function(c)
  local values = c:check(form)
  if values then
    set(values.name, values.state)
    note(values.name .. " is " .. values.state)
  end
  c:redirect("/")
end)

app:get("/api.json", function(c)
  local out = {}
  for _, s in ipairs(assert(services:find())) do out[s.name] = s.state end
  c:json({ services = out })
end)

if app.config.hookKey then
  app:hook("/event", app.config.hookKey, function(event)
    if event.event == "status" then set(event.data.service, event.data.state) end
    note(event.event .. (event.data.service and (": " .. tostring(event.data.service)) or ""))
  end)
end

return app:handler()
