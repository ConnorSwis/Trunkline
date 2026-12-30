-- A provider's own software, from pieces of the public API: it adds a customer, names them, reserves an address,
-- sets a plan, cuts off who does not pay, restores them and reacts to plugging in and out. No screen after the
-- first setup, and nothing is asked again and again: it waits for events.
run(function()
  -- Beside the computer: the provider's router, and a managed router of a customer's house.
  local router, house
  for _, name in ipairs(peripheral.getNames()) do
    if peripheral.getType(name) == "trunkline_router" then
      local each = peripheral.wrap(name)
      if each.info().unlocked == false then
        local _, code = each.devices()
        assert(code == "denied", "a stranger reads the devices")
        local _, changed = each.setDevice("02:00:00:00:00:01", { blocked = true })
        assert(changed == "denied", "a stranger blocks")
        if each.unlock("pw") then router = each else house = each end
      end
    end
  end
  assert(router and house, "both routers")

  -- With the home password of the house: its own devices and nothing of the provider's.
  assert(house.unlock("welcome"), "home password")
  ok(house.devices())
  assert(ok(house.access()).computers == nil, "the home password sees the rights")
  for name, call in pairs({ service = function() return house.setDevice("02:00:00:00:00:01", { bytes = 1 }) end,
      managing = function() return house.set({ managed = false }) end,
      password = function() return house.set({ password = "mine" }) end }) do
    local _, code = call()
    assert(code == "denied", "the home password reaches " .. name)
  end

  ok(router.setPort("east", { address = "10.60.0.1/24", dhcp = true, name = "Street" }))
  local seen = 0
  local function on(action, id)
    local timer = os.startTimer(60)
    while true do
      while seen < #record.events do
        seen = seen + 1
        local each = record.events[seen]
        local change = each.name == "trunkline_device" and each.args["2"]
        if change and change.action == action and (not id or change.deviceId == id) then return change end
      end
      local event, which = os.pullEvent()
      if event == "timer" and which == timer then error("no " .. action .. " event") end
    end
  end

  stage("ready")
  local id = on("joined").deviceId

  -- A new customer.
  ok(router.setDevice(id, { name = "Bakery", address = "10.60.0.50" }))
  ok(router.setDevice(id, { down = 8000 }))
  assert(on("named", id).name == "Bakery")
  assert(on("reserved", id).address == "10.60.0.50")
  local row = ok(router.device(id))
  assert(row.name == "Bakery" and row.address == "10.60.0.50" and row.side == "east" and row.state == "active",
    textutils.serialise(row))

  -- Does not pay, then does.
  ok(router.setDevice(id, { blocked = true }))
  on("blocked", id)
  assert(ok(router.diagnose(id)).code == "blocked")
  ok(router.setDevice(id, { blocked = false }))
  on("restored", id)
  assert(ok(router.diagnose(id)).ok)

  stage("unplug")
  on("left", id)
  assert(ok(router.device(id)).attached == false, "the customer is remembered")
end)
