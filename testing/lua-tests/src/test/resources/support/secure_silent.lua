-- Accepts connections and never says a word.
local net = require("trunkline.net")
net.wait(function() if net.localAddress() then return true end return false end, 20)
harness.put("address", net.localAddress())
local listener = assert(trunkline.listen(9, 32))
local scheduler = net.scheduler()
assert(net.serve(7, function(conn) conn:send("here\n") end, { scheduler = scheduler }))
scheduler:spawn(function()
  while true do
    local sid = trunkline.accept(listener)
    if not sid then sleep(0.1) end
  end
end)
scheduler:run()
