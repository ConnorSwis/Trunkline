local app = require("trunkline.app").new({ name = "locker" })
local lockers = require("trunkline.locker")
-- The address and key are in /srv/sites/locker/config. They never go into a page.
local locker = assert(lockers.connect(app.config.address, app.config.key))

app:get("/", "owner", function(c)
  local slots, _, why = locker.slots()
  local out = { c:messages() }
  if not slots then out[#out + 1] = "<p>Not now: " .. why .. '.</p><a href="/">Try again</a>' end
  for _, s in ipairs(slots or {}) do
    out[#out + 1] = "<p>Slot " .. s.slot .. (s.used and ": " or " (free): ") .. lockers.contents(s) .. "</p>"
      .. c:button("/slot", "New code", { slot = s.slot })
    if s.used and #s.items == 0 then out[#out + 1] = c:button("/slot", "Make free", { slot = s.slot, free = 1 }) end
  end
  c:page("Locker", table.concat(out), "<hr>", c:button("/signout", "Sign out"))
end)

app:post("/slot", "owner", function(c)
  local slot, free = tonumber(c.form.slot), c.form.free
  local done, _, why = (free and locker.clearCode or locker.setCode)(slot)
  c:flash(not done and "Not done: " .. why .. "." or free and "Slot " .. slot .. " is free."
    or "New code for slot " .. slot .. ": " .. done)
  c:redirect("/")
end)

return app:handler()
