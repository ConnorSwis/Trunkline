-- Hosting for coins: paid time is handed over once, also after a stop in the middle. hostshop.mount(host, pay) gives
-- a trunkline.hostd host of your own a settle(ref) over your biz.pay object; the payments it has already counted are kept in the customer's record,
-- which is written in the same write as the time they bought.
local hostshop = {}

hostshop.KEPT = 16 -- payments remembered for each customer

local function keyOf(order) return order.ref .. (order.round and ":" .. order.round or "") end

local function counted(info, key)
  for _, one in ipairs(info.applied or {}) do
    if one == key then return true end
  end
  return false
end

local function nameOf(order) return order.info and order.info.name end

--- The handler for pay:fulfil of a host's orders.
function hostshop.handler(host)
  return {
    apply = function(order)
      local name, key = nameOf(order), keyOf(order)
      local info = name and host:info(name)
      if not info then return false, "there is no such customer" end
      if counted(info, key) then return true end
      info.paidUntil = math.max(os.epoch("utc"), info.paidUntil or 0) + host.config.days * 86400000
      info.applied = info.applied or {}
      info.applied[#info.applied + 1] = key
      while #info.applied > hostshop.KEPT do table.remove(info.applied, 1) end
      if not host:saveInfo(name, info) then return false, "the record could not be saved" end
      return true
    end,
    verify = function(order)
      local name = nameOf(order)
      local info = name and host:info(name)
      if not info then return "unknown", "there is no such customer" end
      return counted(info, keyOf(order)) and "done" or "not_done"
    end,
  }
end

function hostshop.mount(host, pay)
  local handler = hostshop.handler(host)
  --- true when time was added now.
  function host:settle(ref)
    return (pay:fulfil(ref, handler)) ~= nil
  end
  return host
end

return hostshop
