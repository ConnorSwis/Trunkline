-- Installed packages, the desk's published sections, the browser's suggestions store and the hosting hand-over.
local packages = require("trunkline.packages")
local desk = require("ownerdesk.desk")
local browserdata = require("trunkline.browserdata")
local hostshop = require("biz.hostshop")

test("installed examples add their choices, templates and sections", function()
  for _, name in ipairs({ "bank", "shop", "isp" }) do installExample("business/" .. name, name, BUSINESS[name]) end
  for _, name in ipairs({ "search", "blog", "business", "store", "club", "forum", "status" }) do
    installExample(name == "business" and "business-site" or name, name)
  end
  for _, name in ipairs({ "bank", "shop", "isp", "search", "blog", "business", "store", "club", "forum",
      "status" }) do
    truthy(packages.installed(name), name)
  end
  eq(packages.installed("nothing"), false)
  local roles = packages.roles()
  eq(#roles, 4)
  eq(roles[1].order, 8) eq(roles[1].name, "bank")
  eq(roles[4].program, "searchd") eq(roles[4].port, 80)
  eq(#packages.templates(), 6)
  eq(table.concat(packages.deskSections(), " "), "bank shop isp")
  roles[1].label = "changed"
  eq(packages.roles()[1].label, "A bank", "callers get copies")
  for _, name in ipairs({ "bank", "shop", "isp", "search", "blog", "business", "store", "club", "forum",
      "status" }) do
    truthy(require("trunkline.pkg").remove(name))
  end
  eq(#packages.roles(), 0) eq(#packages.templates(), 0) eq(#packages.desks(), 0)
end)

test("a broken manifest is skipped and a bad entry does not take the rest", function()
  local dir, before = "/packages-test", packages.DIR
  fs.makeDir(dir)
  local function write(name, text)
    local file = fs.open(dir .. "/" .. name, "w")
    file.write(text)
    file.close()
  end
  write("a.lua", "return nonsense(")
  write("b.lua", "return os.epoch()")
  write("c.lua", 'return { id = "mine", api = 1, roles = { { order = 11, label = "Mine", program = "mined" },'
    .. ' { order = "x", label = "Bad" } }, deskSections = { "ok", "../no" } }')
  write("d.lua", "return { id = 'big', api = 1 } --" .. string.rep("x", packages.MAX_BYTES))
  packages.DIR = dir
  eq(#packages.list(), 1)
  eq(#packages.roles(), 1)
  eq(table.concat(packages.deskSections(), " "), "ok")
  packages.DIR = before
  fs.delete(dir)
end)

local function section(id)
  return { id = id, view = function() return { notes = { "here" } } end }
end

test("a published section is in the desk until it is taken back, up to the limit", function()
  eq(select(2, desk.publish({ id = "no view" })), "invalid")
  truthy(desk.publish(section("mine")))
  local open = desk.open({ builtin = false, remote = false, extra = "/no-such-folder", config = desk.config("/none") })
  eq(open:list("owner")[1].id, "mine")
  for i = 2, desk.MAX_SECTIONS do truthy(desk.publish(section("s" .. i))) end
  eq(select(2, desk.publish(section("one-more"))), "limit")
  truthy(desk.publish(section("mine")), "replacing is not one more")
  desk.unpublish("mine")
  for i = 2, desk.MAX_SECTIONS do desk.unpublish("s" .. i) end
  open = desk.open({ builtin = false, remote = false, extra = "/no-such-folder", config = desk.config("/none") })
  eq(#open:list("owner"), 0)
end)

test("the browser keeps a chosen home page and what was refused", function()
  local dir = browserdata.DIR
  browserdata.DIR = "/browser-test"
  eq(browserdata.home(), nil)
  truthy(browserdata.setHome("home.craft/start"))
  eq(browserdata.home(), "http://home.craft/start")
  eq(select(2, browserdata.setHome('a.craft"><x')), "invalid")
  truthy(browserdata.setHome(""))
  eq(browserdata.home(), nil)
  eq(browserdata.dismissed("http://a.craft"), false)
  for i = 1, browserdata.MAX_DISMISSED + 1 do browserdata.dismiss("http://n" .. i .. ".craft") end
  eq(browserdata.dismissed("http://n1.craft"), false, "the oldest is forgotten")
  eq(browserdata.dismissed("http://n2.craft"), true)
  fs.delete("/browser-test")
  browserdata.DIR = dir
end)

test("hosting time is added once for one payment", function()
  local saved, saves = { created = 1, paidUntil = 0 }, 0
  local host = { config = { days = 2 },
    info = function() return textutils.unserialise(textutils.serialise(saved)) end,
    saveInfo = function(_, _, info) saved, saves = info, saves + 1 return true end }
  local handler = hostshop.handler(host)
  local order = { ref = "ab", info = { name = "ada" } }
  eq(handler.verify(order), "not_done")
  truthy(handler.apply(order))
  local untilThen = saved.paidUntil
  truthy(untilThen >= os.epoch("utc") + 2 * 86400000 - 1000)
  eq(handler.verify(order), "done")
  truthy(handler.apply(order))
  eq(saved.paidUntil, untilThen) eq(saves, 1)
  eq(handler.apply({ ref = "cd", round = 2, info = { name = "ada" } }), true)
  eq(saved.applied[2], "cd:2")
end)
