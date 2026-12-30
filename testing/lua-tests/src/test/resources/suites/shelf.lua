-- Packages: the folders of examples/, installed, changed and published like any package.
local pkg = require("trunkline.pkg")
local packages = require("trunkline.packages")
local store = require("trunkline.store")

local function run(...)
  local old = term.current()
  local win = window.create(old, 1, 1, 51, 200, false)
  term.redirect(win)
  local ok = shell.run(...)
  term.redirect(old)
  local lines = {}
  for y = 1, 200 do
    local line = win.getLine(y):gsub("%s+$", "")
    if line ~= "" then lines[#lines + 1] = line end
  end
  return table.concat(lines, "\n"), ok
end

local function has(text, needle)
  truthy(text:find(needle, 1, true), needle .. " in: " .. text)
end

local function names(list)
  local out = {}
  for i, each in ipairs(list) do out[i] = each.name end
  return table.concat(out, " ")
end

test("every example is a package which passes the check", function()
  for _, name in ipairs({ "blog", "business-site", "club", "forum", "search", "status", "store", "payment" }) do
    local info = store.read("/rom/examples/" .. name .. "/package.cfg")
    if info then eq(installExample(name).name, name) require("trunkline.pkg").remove(name) end
  end
  for name, info in pairs(BUSINESS) do
    eq(installExample("business/" .. name, name, info).name, name)
    truthy(pkg.remove(name))
  end
  fs.delete("/pkg")
  fs.delete(pkg.RECORD)
end)

test("nothing of an example is offered before somebody installs it", function()
  eq(#packages.roles(), 0) eq(#packages.templates(), 0) eq(#packages.deskSections(), 0)
  eq(#packages.programs(), 0)
  eq(packages.installed("shop"), false)
  for _, name in ipairs({ "bank", "shop", "isp" }) do eq(shell.resolveProgram(name), nil, name) end
  for _, program in ipairs(shell.programs()) do
    truthy(program ~= "searchd" and program ~= "bank" and program ~= "shop" and program ~= "isp", program)
  end
  eq(require("trunkline.service").KNOWN.searchd, nil)
  local list = run("trunkline", "examples")
  truthy(not list:find("searchd", 1, true), list)
end)

test("an installed package is changed and removed like any other", function()
  installExample("business/shop", "shop", BUSINESS.shop)
  eq(store.read("/pkg/shop/shop.lua"), store.read("/rom/examples/business/shop/shop.lua"))
  eq(shell.resolveProgram("shop"), "pkg/bin/shop.lua")
  eq(packages.roles()[1].start, "/pkg/shop/shop")
  eq(packages.desks()[1].title, "Shop")
  assert(store.writeAtomic("/pkg/shop/shop.lua", "print('mine')"))
  has(run("pkg", "info", "shop"), "changed: /pkg/shop/shop.lua")
  has(run("pkg", "remove", "shop"), "Removed shop.")
  eq(store.read("/pkg/shop/shop.lua"), "print('mine')")
  eq(#packages.roles(), 0)
  fs.delete("/pkg")
end)

test("an installed package is published again as it stands, with its choice and desk section", function()
  installExample("business/isp", "isp", BUSINESS.isp)
  local info = assert(store.readTable("/pkg/isp/package.cfg"))
  info.version, info.author = "2.0", "ann"
  local manifest = assert(pkg.publish("/www-shelf", "/pkg/isp", info))
  eq(manifest.author, "ann") eq(manifest.role.label, "An internet provider") eq(manifest.desk.id, "isp")
  eq(#manifest.files, 1)
  truthy(pkg.published("/www-shelf", "isp"))
  run("pkg", "remove", "isp")
  eq(fs.exists("/pkg/isp"), false)
  fs.delete("/www-shelf")
end)

test("an installed template is offered by name", function()
  installExample("blog")
  eq(packages.templates()[1].name, "blog")
  eq(packages.templates()[1].text, "your posts")
  run("pkg", "remove", "blog")
  fs.delete("/pkg")
  fs.delete(pkg.RECORD)
end)

test("what a site offers for netsetup and the desk is checked", function()
  local good = { name = "a", version = "1", type = "program",
    files = { { path = "a.lua", size = 1, sha256 = string.rep("a", 64) } } }
  local function with(key, value)
    local copy = {}
    for k, v in pairs(good) do copy[k] = v end
    copy[key] = value
    return copy
  end
  eq(select(2, pkg.check(with("command", "other"))), "invalid")
  eq(select(2, pkg.check(with("role", { label = "x" }))), "invalid")
  eq(select(2, pkg.check(with("desk", { id = "a", title = "A", settings = "/startup.lua" }))), "invalid")
  local template = with("role", { order = 1, label = "x" })
  template.type = "template"
  eq(select(2, pkg.check(template)), "invalid")
  local role = pkg.check(with("role", { order = 1, label = "x", start = "/rom/programs/rm" })).role
  eq(role.start, nil)
end)

test("the old starters are gone and searchd is an ordinary command name", function()
  eq(fs.exists("/rom/programs/trunkline-examples"), false)
  eq(fs.exists("/rom/programs/pbxd.lua") and fs.exists("/rom/programs/trunkline-examples/searchd.lua"), false)
  local file = { path = "searchd.lua", size = 1, sha256 = string.rep("a", 64) }
  eq(pkg.check({ name = "till", version = "1", type = "program", command = "searchd", files = { file } }).command,
    "searchd")
end)
