-- Another computer: mail, chat, phone exchange, print server and a shop's web site, all joined to acme.craft.
local net = require("trunkline.net")
local dns = require("trunkline.dns")
local json = require("trunkline.json")
local registry = require("trunkline.registry")
local secure = require("trunkline.secure")
local store = require("trunkline.store")

waitUntil("an address", function() return net.localAddress() ~= nil end)
assert(registry.register("shop.craft"))
assert(registry.setRecords("shop.craft", { { n = "shop.craft", t = "A", ttl = 60, a = net.localAddress() } }))
assert(secure.newCert("shop.craft"))

local keeper
waitUntil("the keeper", function()
  dns.flush()
  keeper = net.resolve("acme.craft")
  local conn = keeper and net.connect(keeper, 9000, 3)
  if conn then conn:close() end
  return conn ~= nil
end, 60)

local function code(service)
  local conn = assert(net.connect(keeper, 9000, 5))
  conn:send(json.encode({ cmd = "code", service = service }) .. "\n")
  local reply = json.decode(conn:readLine(10, 4096), 4096)
  conn:close()
  return reply.code
end

for program, service in pairs({ maild = "mail", ircd = "chat", pbxd = "phone", printd = "print", webd = "web" }) do
  contains(output(program, "members", "join", "acme.craft", code(service)), "Joined acme.craft")
end

-- Old local accounts, which keep working.
contains(output("maild", "adduser", "bob@acme.craft", "bob-secret"), "Added bob@acme.craft")
assert(require("trunkline.web").users("/srv/shop-users"):register("bob", "bob-web-secret"))
shell.run("ircd", "init", "irc.acme.craft")
shell.run("pbxd", "init", "acme.craft", "--signup", "off", "--cert", "off")

store.writeAtomic("/shop/app/login.lua", [[
local members = require("accounts.members")
local users = members.users("/srv/shop-users")
return function(request, response)
  local ok, why = users:check(request.query.name, request.query.password)
  response:write(ok and "welcome" or ("no " .. tostring(why)))
end
]])
store.writeAtomic("/shop/app/enter.lua", [[
local site = require("accounts.members").site({ host = "shop.craft" })
return function(request, response)
  if request.query.signin then
    local person, why = site:accept(request, response)
    if not person then return "no " .. tostring(why) end
    return response:redirect("/me")
  end
  response:redirect(site:signInUrl(request, response, { host = "acme.craft", back = "/enter" }))
end
]])
store.writeAtomic("/shop/app/me.lua", [[
local site = require("accounts.members").site({ host = "shop.craft" })
return function(request, response)
  local person = site:user(request, response)
  response:write(person and ("hello " .. person.name) or "nobody")
end
]])
store.writeTable("/etc/webd.cfg", { port = 80, sites = { ["shop.craft"] = { root = "/shop", secure = true } },
  rate = false })

local run = {}
for _, program in ipairs({ "maild", "ircd", "pbxd", "printd", "webd" }) do
  run[#run + 1] = function() shell.run(program) end
end
parallel.waitForAll(table.unpack(run))
