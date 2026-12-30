-- A turtle with the wireless upgrade.
run(function()
  local card = device("trunkline_nic")
  local t = _G.trunkline
  local function about()
    ok(card.info())
    ok(card.diagnose())
  end
  about()
  await("the key", function()
    t.join("wlan0", "shape-ap", "open sesame")
    local eth = t.interfaces().wlan0
    return eth and eth.address
  end)
  about()
  os.setComputerLabel("at carried")
  -- Subscribers have no key: it joins again, and talks to the router.
  parallel.waitForAny(function() await("go_end", function() return fs.exists("go_end") end, 240) end, function()
    while true do
      local eth = t.interfaces().wlan0
      if eth and eth.address and eth.gateway then t.ping(eth.gateway) else t.join("wlan0", "shape-ap") end
      sleep(1)
    end
  end)
end)
