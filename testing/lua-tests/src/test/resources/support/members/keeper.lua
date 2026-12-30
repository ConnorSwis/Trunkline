-- acme.craft: webd with a padlock and membersd beside it, set up with 'membersd init'. A small control port
-- lets the visitor play the owner at this computer.
local net = require("trunkline.net")
local json = require("trunkline.json")
local registry = require("trunkline.registry")
local secure = require("trunkline.secure")
local members = require("accounts.members")
local store = require("trunkline.store")

waitUntil("an address", function() return net.localAddress() ~= nil end)
assert(registry.register("acme.craft"))
assert(registry.setRecords("acme.craft", { { n = "acme.craft", t = "A", ttl = 60, a = net.localAddress() } }))
assert(secure.newCert("acme.craft"))
store.writeAtomic("/www/index.html", "<title>Acme</title><h1>Acme</h1>")
store.writeTable("/etc/webd.cfg", { port = 80, sites = { ["acme.craft"] = { root = "/www", secure = true } } })

drive({ "membersd", "init", "acme.craft" }, function(screen)
  screen.answer("Your name", "ada")
  screen.answer("Shown as", "")
  screen.answer("Give a phone number?", "y")
  screen.answer("Password:", "ada-secret")
  screen.answer("Again:", "ada-secret")
  screen.waitFor("membersd code mail")
end)

local setup = require("accounts.setup")

local function db()
  return members.open(assert(members.loadConfig()))
end

local function control()
  net.serve(9000, function(conn)
    local request = json.decode(conn:readLine(10, 4096), 4096)
    local reply = {}
    if request.cmd == "code" then reply.code = assert(db():joinCode(request.service))
    elseif request.cmd == "invite" then reply.code = assert(db():invite({}))
    elseif request.cmd == "suspend" then assert(db():suspend(request.name))
    elseif request.cmd == "person" then
      local person = db():get(request.name)
      if person then reply.number, reply.state, reply.roles = person.number, person.state, table.concat(person.roles) end
    elseif request.cmd == "add" then assert(db():add({ name = request.name, password = request.password }))
    elseif request.cmd == "remove" then assert(db():remove(request.name, request.mail))
    elseif request.cmd == "free" then reply.free = db():free(request.name) == true
    elseif request.cmd == "setupcode" then reply.code = assert(setup.code(db(), request.name))
    elseif request.cmd == "expire" then
      local codes = db().data:load("setup")
      for _, entry in pairs(codes) do entry.expires = 0 end
      db().data:save("setup", codes)
    elseif request.cmd == "take" then
      local done, why = setup.take(db(), setup.code(db(), request.name), { number = true }, "here")
      reply.why = not done and why or nil
    elseif request.cmd == "passwd" then assert(db():setPassword(request.name, request.password))
    elseif request.cmd == "revoke" then assert(setup.revoke(db(), request.name, request.id))
    elseif request.cmd == "devices" then reply.count = #setup.devices(db(), request.name)
    elseif request.cmd == "owner" then
      reply.refused = not db():suspend("ada") and not db():remove("ada") and not db():setRoles("ada", { "member" })
    elseif request.cmd == "journal" then reply.text = table.concat(db():history(100), "\n")
    elseif request.cmd == "stop" then os.queueEvent("char", "q")
    end
    reply.ok = true
    conn:send(json.encode(reply) .. "\n")
  end)
end

parallel.waitForAll(function() shell.run("membersd") end, function() shell.run("webd") end, control)
