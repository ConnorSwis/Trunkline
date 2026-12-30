-- pub.craft: a shop made from the site template, and a package others can install.
local store = require("trunkline.store")
host("pub.craft")
-- The store example as an installed template called shop; its bank is named in the site's settings.
fs.makeDir("/pkg/templates")
fs.copy("/rom/examples/store", "/pkg/templates/shop")
fs.delete("/pkg/templates/shop/package.cfg")
shell.run("site", "new", "shop", "/www", "--title", "Pub", "--domain", "pub.craft")
store.writeTable("/srv/sites/www/config", { bank = "bank.craft", account = "shop" })
store.writeTable("/etc/webd.cfg", { port = 80, sites = { ["pub.craft"] = { root = "/www", secure = true } },
  rate = false })
local app = require("trunkline.app").new({ name = "www" })
assert(app.users:register("boss", "boss-secret"))
assert(app:setRole("boss", "owner"))
store.writeAtomic("/www/about.lhtml", "<title>About</title><p>We sell marmalade and more.</p>")
store.writeAtomic("/www/_list.lhtml", store.read("/www/_list.lhtml") .. '<p><a href="/about">About</a></p>')
store.writeAtomic("/www/broken.lhtml", "line one\n<?lua error('secret detail') ?>")
parallel.waitForAll(control, function() tab("/rom/programs/webd.lua") end)
