-- A provider: beside its access router, and then beside the home router of a customer too; later a border.
run(function()
  local router = device("trunkline_router")
  ok(router.unlock("pw"))
  local providers = require("trunkline.provider")
  local function register(name)
    return await("the registry", function()
      local me, code, why = providers.register(name)
      if not me and code ~= "timeout" then error(tostring(code) .. ": " .. tostring(why)) end
      return me
    end, 60)
  end
  stage("provider")
  local alpha, beta = register("shape-alpha"), register("shape-beta")
  beta = assert(providers.requestPrefix("shape-beta", 27))

  ok(router.set({ role = "access" }))
  ok(router.set({ provider = alpha.asn }))
  ok(router.info())
  ok(router.requestAccess("billing", { "lines", "routes", "settings" }))
  ok(router.access())
  stage("rights")
  ok(router.access())
  stage("line")
  -- The customer's router has been placed on the provider's cable, on another side of this computer.
  local mine = router.info().deviceId
  local home = wrap("trunkline_router", assert(peripheral.find("trunkline_router", function(name, each)
    return name ~= "bottom" and each.info().deviceId ~= mine
  end), "no home router"))
  ok(home.unlock("pw"))
  -- Changing "Managed by provider" needs the owner's right, not only the password.
  ok(home.requestAccess("billing", { "settings" }))
  ok(home.access())
  ok(home.removeAccess(os.getComputerID()))
  ok(home.requestAccess("billing", { "settings" }))
  stage("managed")
  ok(home.access())
  local customer = await("the customer", function()
    for _, one in ipairs(ok(router.devices()).devices) do
      if one.kind == "house" then return one end
    end
  end, 90)
  ok(router.device(customer.deviceId))
  ok(home.info())
  ok(router.setDevice(customer.deviceId, { name = "Basic", down = 8000, up = 4000, addBytes = 1000000,
    addSeconds = 86400 }, { requestId = "shape-order-1" }))
  ok(router.receipt("shape-order-1"))
  ok(router.device(customer.deviceId))
  ok(home.info())
  ok(home.set({ managed = true, homePassword = "customer" }))
  ok(home.info())
  ok(home.set({ homePassword = "another" }))
  ok(home.set({ managed = false }))
  ok(home.removeAccess(os.getComputerID()))
  ok(router.setDevice(customer.deviceId, { blocked = true }))
  ok(router.device(customer.deviceId))
  ok(router.setDevice(customer.deviceId, { blocked = false }))
  -- Below stands another player's router: its cables have both warnings.
  local late = wrap("trunkline_router", assert(peripheral.wrap("bottom"), "no router below"))
  ok(late.unlock("pw"))
  await("both warnings", function()
    local warnings = ok(late.info()).warnings
    return warnings.provider and warnings.addresses and warnings
  end, 30)
  ok(router.setDevice(customer.deviceId, { service = false }))
  ok(router.ports())

  local v = stage("border")
  ok(router.set({ role = "border" }))
  ok(router.set({ provider = alpha.asn }))
  ok(router.setNeighbour(v.peer, { trust = true }))
  local peer = await("the neighbour", function()
    for _, one in ipairs(ok(router.neighbours())) do
      if one.id == v.peer and one.present then return one end
    end
  end, 60)
  ok(router.replaceRoutes("as64513", 1, { { prefix = beta.prefixes[1], nextHop = peer.address, port = peer.side,
    originAsn = beta.asn, path = { beta.asn } } }))
  ok(router.routes("as64513"))
  ok(router.setRules({ transit = { revision = 2, rules = {} } }))
  stage("end")
end)
