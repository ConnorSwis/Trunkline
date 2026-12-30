local store = require("trunkline.store")
host("find.craft")
store.writeTable("/etc/searchd.cfg", { host = "find.craft", title = "Find", sites = { "pub.craft" }, open = false })
parallel.waitForAll(control, function() tab("/rom/examples/search/searchd.lua") end)
