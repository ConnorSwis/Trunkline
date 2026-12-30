-- The forum: anyone reads, members of the forum write, the owner tidies up.
local app = require("trunkline.app").new({ name = "__NAME__", signup = true })
local topics = app.db:table("topics", { max = 200, maxBytes = 196608 })
local replies = app.db:table("replies", { max = 1000, maxBytes = 196608, index = { "topic" } })
local often = require("trunkline.limit").new(5, 60)

local topicForm = { submit = "Start", fields = {
  { name = "title", label = "Title", required = true, max = 60 },
  { name = "text", label = "Text", type = "textarea", required = true, max = 1000 } } }
local replyForm = { submit = "Reply", fields = {
  { name = "text", label = "Reply", type = "textarea", required = true, max = 500 } } }

local function show(c, topic)
  local list, pages = c:paginate(replies:find({ topic = topic.id }), 8)
  c:render("_topic.lhtml", { topic = topic, replies = list, pages = pages, form = replyForm, title = topic.title })
end

local function write(c, into, row)
  if not often:take(c.user.name) then return nil, "Slow down a little." end
  row.by = c.user.display
  local id, _, why = into:insert(row)
  return id, why
end

app:get("/", function(c)
  local list, pages = c:paginate(assert(topics:find(nil, { desc = true })), 8)
  c:render("_topics.lhtml", { topics = list, pages = pages })
end)

app:get("/new", "user", function(c) c:render("_new.lhtml", { form = topicForm }) end)

app:post("/new", "user", function(c)
  local values = c:check(topicForm)
  if not values then return c:render("_new.lhtml", { form = topicForm }) end
  local id, why = write(c, topics, values)
  if not id then
    c:flash(why)
    return c:render("_new.lhtml", { form = topicForm })
  end
  c:redirect("/t/" .. id)
end)

app:get("/t/:id", function(c)
  local topic = topics:get(c.params.id)
  if not topic then return c:notFound() end
  show(c, topic)
end)

app:post("/t/:id", "user", function(c)
  local topic = topics:get(c.params.id)
  if not topic then return c:notFound() end
  local values = c:check(replyForm)
  if not values then return show(c, topic) end
  local id, why = write(c, replies, { topic = topic.id, text = values.text })
  if not id then c:flash(why) end
  c:redirect("/t/" .. topic.id)
end)

app:post("/t/:id/delete", "owner", function(c)
  local id = tonumber(c.params.id)
  if not id then return c:notFound() end -- find({ topic = nil }) is every reply
  for _, reply in ipairs(assert(replies:find({ topic = id }))) do replies:delete(reply.id) end
  topics:delete(id)
  c:redirect("/")
end)

return app:handler()
