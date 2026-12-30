-- Beside a cable tap, a network relay and, on top, a signal lamp.
run(function()
  local lamp = device("trunkline_lamp")
  lamp.set({ name = "Shed", rgb = 0x30C060, pattern = "steady" })
  lamp.set({ pattern = "blink" })
  lamp.info()
  lamp.clear()
  for _, kind in ipairs({ "trunkline_tap", "trunkline_relay" }) do
    local each = device(kind)
    ok(each.unlock("pw"))
    label(each)
    ok(each.info())
    ok(each.diagnose())
  end
end)
