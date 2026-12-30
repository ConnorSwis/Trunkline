-- What netsetup and membersd say about services which are running or failing.
local service = require("trunkline.service")

local function state(name)
  local each = service.status().services[name]
  return each and each.state
end

local function wizard(rest)
  local said
  drive({ "netsetup" }, function(screen)
    screen.answer("fixed address", "n")
    rest(screen)
    screen.waitFor("Help: trunkline", 60)
    said = screen.text()
  end, { 51, 60 })
  return said
end

test("netsetup says when a package's service did not start, and why", function()
  installExample("search")
  local file = fs.open("/etc/searchd.cfg", "w")
  file.write("this is not a table")
  file.close()
  local said = wizard(function(screen)
    screen.answer("Name (blank", "")
    screen.answer("Number [", "2")
  end)
  contains(said, "searchd did not start:")
  contains(said, "Error: ")
  eq(said:find("Started searchd", 1, true), nil)
  eq(state("searchd"), "waiting")
end)

test("netsetup says a service started when it did", function()
  fs.delete("/etc/searchd.cfg")
  local said = wizard(function(screen)
    screen.answer("Name (blank", "")
    screen.answer("Number [", "2")
    screen.answer("Its name", "acme.craft")
    screen.answer("Title", "")
    screen.answer("Let anyone add", "")
    screen.answer("Sites to read", "acme.craft")
  end)
  contains(said, "Started searchd.")
  eq(state("searchd"), "running")
  assert(service.disable("searchd"))
end)

test("membersd init beside a running web server says to restart it", function()
  local function init()
    local said
    drive({ "membersd", "init", "acme.craft" }, function(screen)
      screen.answer("Your name", "ada")
      screen.answer("Shown as", "")
      screen.answer("Give a phone number?", "n")
      screen.answer("Password:", "ada-secret")
      screen.answer("Again:", "ada-secret")
      screen.waitFor("Services join")
      said = screen.text()
    end, { 51, 60 })
    return said
  end
  eq(init():find("service restart webd", 1, true), nil)
  -- A secure site of the domain, where membersd mounts its pages.
  shell.run("webd", "init")
  assert(require("trunkline.secure").newCert("acme.craft"))
  assert(require("trunkline.store").writeTable("/etc/webd.cfg", { port = 80, default = { root = "/www" },
    log = "/srv/webd/access.log", sites = { ["acme.craft"] = { root = "/www", secure = true, redirect = true } } }))
  shell.run("service", "enable", "webd")
  waitUntil("webd", function() return state("webd") == "running" end)
  contains(output("membersd", "init", "acme.craft"), "service restart webd")
end)
