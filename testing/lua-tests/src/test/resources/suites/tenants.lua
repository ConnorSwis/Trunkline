-- Customers' sites: space, visit counters written rarely, and domains of their own.
local tenants = require("hosting.tenants")
local secure = require("trunkline.secure")
local store = require("trunkline.store")

local function crypto() return _G.trunkline.crypto end

local function open(name, extra)
  fs.delete("/t/" .. name)
  local config = { domain = "host.craft", quota = 24576, maxCustomers = 4, price = 0, days = 30, open = true }
  for key, value in pairs(extra or {}) do config[key] = value end
  return tenants.open(config, "/t/" .. name)
end

local function view(host, name)
  local out = {}
  local response = { status = 200, write = function(_, ...) for _, part in ipairs({ ... }) do out[#out + 1] = tostring(part) end end,
    setHeader = function() end }
  host:site(name, { path = "/", method = "GET", form = {} }, response)
  return table.concat(out), response.status
end

test("a password sign-in does not pass to a new account of the same name", function()
  local hostd = require("hosting.hostd")
  fs.delete("/t/session")
  local host = hostd.open({ domain = "host.craft", quota = 24576, maxCustomers = 4, price = 0, days = 30,
    open = true, members = false }, "/t/session")
  local cookies = {}
  local function call(method, path, form)
    local out = {}
    local response = { setHeader = function() end, setCookie = function() end, secure = true }
    function response.write(_, ...) for _, part in ipairs({ ... }) do out[#out + 1] = tostring(part) end end
    function response.redirect() end
    host:panel({ method = method, path = path, form = form or {}, query = {}, headers = {}, cookies = cookies,
      secure = true, host = "www.host.craft", remoteAddress = "10.0.0.2" }, response)
    return table.concat(out)
  end
  call("POST", "/signup", { name = "ada", password = "secret99" })
  truthy(call("GET", "/"):find("Your site", 1, true))
  truthy(host:remove("ada"))
  truthy(host:signup("ada", "other-secret9"))
  local page = call("GET", "/")
  eq(page:find("Your site", 1, true), nil)
  truthy(page:find("Sign in", 1, true))
end)

test("a customer keeps to their space and cannot write code", function()
  local host = open("a", { quota = 2000 })
  truthy(host:signup("ann", "secret99"))
  eq(select(2, host:put("ann", "a.lua", "x")), "invalid")
  eq(select(2, host:put("ann", "a.txt", string.rep("x", 4000))), "limit")
  eq(host:info("ann").v, 1)
end)

test("visits are counted at once and written at most once a minute", function()
  local host = open("b")
  truthy(host:signup("ann", "secret99"))
  truthy(host:put("ann", "index.html", "{{counter}}"))
  eq(view(host, "ann"), "<span>Visits: 1</span>")
  eq(host:info("ann").count, 1)
  eq(view(host, "ann"), "<span>Visits: 2</span>")
  eq(view(host, "ann"), "<span>Visits: 3</span>")
  eq(host:info("ann").count, 1, "not written for every view")
  host:flush(true)
  eq(host:info("ann").count, 3)
end)

-- The owner of ada.craft, on the same computer for the test; the registry's answer is stood in for.
local function ownerOf(domain)
  local seed, public = crypto().ed25519KeyPair()
  assert(store.writeAtomic("/.trunkline/keys/" .. domain .. ".key",
    textutils.serialise({ seed = crypto().toHex(seed), public = crypto().toHex(public) })))
  return public
end

test("a customer's domain is served only once its owner has signed their key", function()
  local public = ownerOf("ada.craft")
  local real = secure.ownerKey
  secure.ownerKey = function() return public end
  local ran, problem = pcall(function()
    fs.delete("/.trunkline/certs")
    local host = open("c")
    truthy(host:signup("ann", "secret99"))
    truthy(host:signup("mal", "secret99"))
    eq(select(2, host:domainRequest("ann", "host.craft")), "invalid")
    eq(select(2, host:domainRequest("ann", "x.host.craft")), "invalid")
    local pub = truthy(host:domainRequest("ann", "Ada.craft"))
    eq(host:domainRequest("ann", "ada.craft"), pub, "asking again keeps the key")
    local other = truthy(host:domainRequest("mal", "ada.craft"))
    eq(#host:domainRequests("ada.craft"), 2)
    eq(host:tenantFor("ada.craft"), nil)
    local forAnn = secure.signFor("ada.craft", pub, 30)
    -- Ann's certificate does not serve Mal.
    eq(select(2, host:domainInstall("mal", "ada.craft", forAnn)), "untrusted")
    eq(host:tenantFor("ada.craft"), nil)
    truthy(host:domainInstall("ann", "ada.craft", forAnn))
    eq(host:tenantFor("ada.craft"), "ann")
    eq(#host:certificates(), 1)
    eq(#host:domainRequests("ada.craft"), 1, "other requests end")
    eq(select(2, host:domainInstall("mal", "ada.craft", secure.signFor("ada.craft", other, 30))), "not_found")
    truthy(secure.loadCert("ada.craft"))
    truthy(host:remove("ann"))
    eq(host:tenantFor("ada.craft"), nil)
    eq(secure.loadCert("ada.craft"), nil)
  end)
  secure.ownerKey = real
  if not ran then error(problem, 0) end
end)

test("domain requests have limits", function()
  local host = open("d")
  truthy(host:signup("ann", "secret99"))
  for i = 1, tenants.MAX_DOMAINS do truthy(host:domainRequest("ann", "d" .. i .. ".craft")) end
  eq(select(2, host:domainRequest("ann", "more.craft")), "limit")
  truthy(host:domainRemove("ann", "d1.craft"))
  truthy(host:domainRequest("ann", "more.craft"))
end)
