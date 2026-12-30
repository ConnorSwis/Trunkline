-- Between a router and a switch which both ask for approval of new devices; then the router as a home router.
run(function()
  local router, switch = device("trunkline_router"), device("trunkline_switch")
  ok(router.unlock("pw"))
  ok(switch.unlock("pw"))
  stage("approval")
  ok(router.set({ approval = true }))
  assert(ok(router.info()).approval == true, "approval is not on")
  ok(switch.set({ approval = true }))
  assert(ok(switch.info()).approval == true, "approval is not on")
  stage("waiting")
  local held = await("a waiting device", function()
    local list = ok(switch.devices({ only = "waiting" })).devices
    return #list > 0 and list
  end, 60)
  local first = held[1].deviceId
  ok(switch.setDevice(first, { approved = true }))
  ok(switch.setDevice(first, { approved = false }))
  ok(switch.setDevice(first, { approved = true, name = "Till" }))
  ok(switch.device(first))
  ok(switch.devices())
  ok(switch.setDevice(first, false))
  sleep(2)
  ok(switch.set({ approval = false }))
  local waiting = await("a device waiting at the router", function()
    local list = ok(router.devices({ only = "waiting" })).devices
    return #list > 0 and list
  end, 60)
  local id = waiting[1].deviceId
  ok(router.setDevice(id, { approved = true }))
  ok(router.setDevice(id, { approved = false }))
  ok(router.setDevice(id, { approved = true }))
  -- What changed comes as an event within a second.
  sleep(2)
  ok(router.set({ approval = false }))

  ok(router.info())
  ok(router.set({ role = "home", wan = "auto" }))
  ok(router.info())
  ok(router.setRules({ forwards = { { proto = "stream", first = 80, to = "192.168.1.10", toPort = 8080,
    name = "web" } } }))
  assert(#ok(router.rules()).forwards == 1, "the forward was not kept")
  ok(router.setRules({ forwards = {} }))
  ok(router.ports())
  ok(router.set({ role = "routed" }))
  stage("end")
end)
