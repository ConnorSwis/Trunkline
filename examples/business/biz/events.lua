-- The event names of this example. The mod knows none of them: a program which emits one, or subscribes to one by
-- its full name, loads this first.
local events = require("trunkline.events")

for name in ([[payment.settled payment.refunded payment.failed invoice.created invoice.approved invoice.cancelled
  invoice.fulfilled mandate.created mandate.cancelled order.review]]):gmatch("%S+") do
  events.CRITICAL[name] = true
end

return events
