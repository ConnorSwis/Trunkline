-- The blog: anyone reads, the owner writes.
local app = require("trunkline.app").new({ name = "__NAME__" })
local posts = app.db:table("posts", { max = 200, maxBytes = 196608 })

local form = { submit = "Publish", fields = {
  { name = "title", label = "Title", required = true, max = 80 },
  { name = "text", label = "Text", type = "textarea", rows = 6, required = true, max = 4000 } } }

app:get("/", function(c)
  local list, pages = c:paginate(assert(posts:find(nil, { desc = true })), 5)
  c:render("_list.lhtml", { posts = list, pages = pages })
end)

app:get("/post/:id", function(c)
  local post = posts:get(c.params.id)
  if not post then return c:notFound() end
  c:render("_post.lhtml", { post = post, title = post.title })
end)

app:get("/write", "owner", function(c) c:render("_write.lhtml", { form = form }) end)

app:post("/write", "owner", function(c)
  local values = c:check(form)
  if not values then return c:render("_write.lhtml", { form = form }) end
  local id, _, why = posts:insert(values)
  if not id then
    c:flash(why)
    return c:render("_write.lhtml", { form = form })
  end
  c:redirect("/post/" .. id)
end)

app:post("/delete/:id", "owner", function(c)
  posts:delete(c.params.id)
  c:redirect("/")
end)

return app:handler()
