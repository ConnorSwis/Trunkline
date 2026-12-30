-- Automatic domain renewal, against a registry whose leases last LEASE seconds.
local registry = require("trunkline.registry")
local service = require("trunkline.service")

local function left(name)
  return truthy(registry.info(name), name .. " is not registered").expiresIn
end

test("a domain is renewed only when under a third of its lease remains", function()
  truthy(registry.register("own.craft"))
  assert(registry.createKey("unregistered.craft"))
  sleep(LEASE / 4)
  registry.autoRenew()
  truthy(left("own.craft") <= LEASE * 3 / 4, "renewed too early")
  waitUntil("the last third", function() return left("own.craft") < LEASE / 3 - 1 end, LEASE)
  registry.autoRenew()
  truthy(left("own.craft") >= LEASE - 3, "not renewed")
  eq(registry.check("unregistered.craft").available, true, "a key alone registers nothing")
end)

test("a computer which does not know the lease length finds out", function()
  fs.delete("/.trunkline/keys/own.craft.lease")
  sleep(5)
  local stated = registry.info("own.craft").lease
  registry.autoRenew()
  if stated then
    -- The registry says how long a lease is: nothing needs renewing to learn it.
    truthy(left("own.craft") <= LEASE - 3, "renewed early")
  else
    truthy(left("own.craft") >= LEASE - 3, "not renewed")
    sleep(4)
    registry.autoRenew()
    truthy(left("own.craft") <= LEASE - 3, "renewed again")
  end
end)

test("the service supervisor keeps the domain past its lease", function()
  local h = fs.open("/idle.lua", "w")
  h.write("while true do sleep(1) end")
  h.close()
  assert(service.enable("idle", "/idle.lua", {}))
  parallel.waitForAny(
    function() shell.run("service", "run", "--no-shell") end,
    function() sleep(LEASE * 1.5) end)
  truthy(left("own.craft") > 0, "the lease ran out")
  assert(service.disable("idle"))
end)

test("a helper renews only what the owner named, with its own key", function()
  truthy(registry.register("helped.craft"))
  local helper = assert(registry.delegateKey())
  eq(registry.delegateKey(), helper, "the same key every time")
  truthy(registry.delegate("helped.craft", helper, { records = true }))
  eq(registry.delegates("helped.craft")[1].records, true)
  eq(registry.delegates("helped.craft")[1].renew, false)
  -- From here on this computer is only the helper.
  registry.deleteKey("helped.craft")
  truthy(registry.maintain("helped.craft"))
  eq(registry.maintained()[1], "helped.craft")
  truthy(registry.setRecords("helped.craft", {}))
  local denied, code = registry.renew("helped.craft")
  eq(denied, nil); eq(code, "denied")
  eq(select(2, registry.release("helped.craft")), "not_found", "a helper has no key to release with")
  registry.unmaintain("helped.craft")
  eq(#registry.maintained(), 0)
  eq(select(2, registry.setRecords("helped.craft", {})), "not_found")
end)

test("a helper's maintained domain is renewed, and renewal can be turned off", function()
  truthy(registry.register("kept.craft"))
  truthy(registry.delegate("kept.craft", assert(registry.delegateKey()), { renew = true }))
  registry.deleteKey("kept.craft")
  truthy(registry.maintain("kept.craft"))
  truthy(registry.setAutoRenew("kept.craft", false))
  waitUntil("the last third", function() return left("kept.craft") < LEASE / 3 - 1 end, LEASE)
  registry.autoRenew()
  truthy(left("kept.craft") < LEASE / 3, "renewed although turned off")
  truthy(registry.setAutoRenew("kept.craft", true))
  local h = fs.open("/etc/trunkline.cfg", "w")
  h.write("{ autoRenew = { domains = false } }")
  h.close()
  eq(registry.autoRenewSettings().certificates, true)
  eq(#registry.autoRenew(), 0)
  fs.delete("/etc/trunkline.cfg")
  registry.autoRenew()
  truthy(left("kept.craft") >= LEASE - 3, "not renewed by the helper")
  registry.unmaintain("kept.craft")
end)
