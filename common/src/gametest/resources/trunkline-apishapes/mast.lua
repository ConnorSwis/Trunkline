-- Beside the radio tower, the server rack, a backbone terminal and a disk drive with a SIM card.
run(function()
  local tower, rack, backbone = device("trunkline_tower"), device("trunkline_rack"), device("trunkline_backbone")
  local sim = wrap("trunkline_sim", assert(trunkline_sim, "no trunkline_sim"))
  -- A rack has no password; this failure is recorded too.
  rack.unlock("pw")
  ok(tower.unlock("pw"))
  ok(backbone.unlock("pw"))
  label(tower)
  label(backbone)
  -- A rack has no password: it takes a name and no password.
  ok(rack.set({ name = "Shed", accent = 0x30C060 }))
  for _, each in ipairs({ tower, rack, backbone }) do
    ok(each.info())
    ok(each.diagnose())
  end
  ok(tower.set({ joining = "carriers" }))
  ok(tower.setCarrier("tel.mc", { down = 4000 }))
  ok(tower.setCarrier("tel.mc", { addBytes = 1000 }, { requestId = "shape-tower" }))
  ok(tower.setCarrier("tel.mc", { blocked = true }))
  ok(tower.carriers())
  ok(tower.subscribers())
  ok(tower.history({ carrier = "tel.mc" }))
  ok(tower.setCarrier("tel.mc", false))
  ok(tower.set({ joining = "key" }))
  ok(tower.set({ channel = "Ridge", key = "open sesame", carrier = "tel.mc" }))
  ok(tower.info())
  ok(tower.devices())
  -- Nobody to block or name here; the refusals are recorded.
  tower.device("02:00:00:00:00:99")
  tower.setDevice("02:00:00:00:00:99", { blocked = false })

  ok(sim.write("top", { number = "205", account = "205", password = "from the exchange", exchange = "tel.mc",
    domain = "tel.mc", name = "Ann", home = "https://town.mc",
    wifi = { { name = "Town", password = "open sesame" } }, contacts = { { name = "Mill", number = "100" } } }))
  ok(sim.read("top"))
  ok(sim.erase("top"))

  local others = ok(backbone.terminals())
  ok(backbone.unpair())
  backbone.pair(others.terminals[1].position, "pw")
  rack.factoryReset()
  ok(backbone.factoryReset())
  ok(tower.factoryReset())
end)
