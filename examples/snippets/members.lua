-- A members' page with accounts and sign-in: members [port]. It writes a small application with trunkline.app
-- and serves it. 'site new club' makes a fuller one.
local http = require("trunkline.http")
local net = require("trunkline.net")

local port = tonumber((...)) or 8081
local root = "/srv/members-site"

local app = [==[
local web = require("trunkline.web")
local http = require("trunkline.http")
local app = require("trunkline.app").new({ name = "members", users = "/srv/members-users", cookie = "member",
  signup = true })

local form = { submit = "Go", fields = {
  { name = "name", label = "Name", required = true, max = 32 },
  { name = "password", label = "Password", type = "password", required = true, max = 128 },
  { name = "join", label = "New account", type = "checkbox" },
} }

local function home(c, message)
  if c.user then
    return c:page("Members", "<p>Signed in as ", http.escapeHtml(c.user.name), "</p>",
      c:button("/signout", "Sign out"))
  end
  c:page("Members", message and ("<p>" .. http.escapeHtml(message) .. "</p>") or "",
    web.form(form, c:session().token, c.form.name and { name = c.form.name }, c.errors))
end

app:get("/", home)

app:post("/", function(c)
  local values = c:check(form)
  if not values then return home(c) end
  local ok, _, why
  if values.join then
    ok, _, why = c:register(values.name, values.password)
  else
    ok, _, why = c:signIn(values.name, values.password)
  end
  if not ok then return home(c, why) end
  c:redirect("/")
end)

return app:handler()
]==]

fs.makeDir(root .. "/app")
fs.delete(root .. "/app/index.lua")
local file = fs.open(root .. "/app/_site.lua", "w")
file.write(app)
file.close()

local server = http.server({ port = port, default = { root = root } })
local scheduler = net.scheduler()
local handle, code = server:start(scheduler)
if not handle then
  printError("Cannot listen on port " .. port .. ": " .. tostring(code))
  return
end
print("Members page on port " .. port)
local ok, err = pcall(scheduler.run, scheduler)
handle.close()
if not ok and err ~= "Terminated" then printError(tostring(err)) end
