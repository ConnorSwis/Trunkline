-- Journey 2: a per-minute phone service. Runs beside the exchange and writes one invoice for each answered call,
-- once, from the public call.ended event. The price is the example's own, not a rule of the mod.
local journey = dofile("/journey.lua")
package.path = "/pkg/business/?.lua;" .. package.path
local billing = journey.ok(require("biz.billing").open("/meter/billing", {}))
local PRICE = 1

while true do
  local _, kind, envelope = os.pullEvent("trunkline_event")
  if kind == "call.ended" then
    local data = envelope.data
    local seen = "/meter/seen/" .. tostring(data.call)
    if not fs.exists(seen) and (data.talkSec or 0) > 0 then
      local invoice = journey.ok(billing:create({ subject = tostring(data.from), what = "phone call",
        amount = math.ceil(data.talkSec / 60) * PRICE,
        info = { call = tostring(data.call), talk = data.talkSec, held = data.heldSec } }))
      journey.write(seen, journey.json({ invoice = invoice.id or invoice, talk = data.talkSec,
        held = data.heldSec }))
    end
  end
end
