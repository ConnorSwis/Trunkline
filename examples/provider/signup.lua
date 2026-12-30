-- The sign-up page of a provider: customers make an account and their line (house or phone) gets their name.
-- Copy to /www/app/index.lua on the computer touching the access router. Change 1000 to your help desk's number.
local web = require("trunkline.web")
local http = require("trunkline.http")

local users = web.users("/accounts")

local form = web.form({ submit = "Sign in", fields = {
  { name = "name", label = "Name" },
  { name = "password", label = "Password", type = "password" },
} })

return function(request, response)
  local router = peripheral.find("trunkline_router")
  local out = "<title>Town Net</title><h1>Town Net</h1>"

  -- Which house or phone is asking? The router knows by the address.
  local line = router.device(request.remoteAddress)
  if not line then
    return out .. "<p>Open this page from a house or phone on Town Net.</p>"
  end
  local me = line.name

  if request.method == "POST" then
    local name = (request.form.name or ""):lower()
    local password = request.form.password or ""
    local ok, code, message
    if me and me ~= name then
      message = "This line already belongs to " .. me .. "."
    elseif users:exists(name) then
      ok, code, message = users:check(name, password)
    else
      ok, code, message = users:register(name, password)
    end
    if ok and not me then
      ok, code, message = router.setDevice(line.deviceId, { name = name })
      if ok then me = name end
    end
    if not ok then
      out = out .. "<p>" .. http.escapeHtml(message or code) .. "</p>"
    end
  end

  if me then
    out = out .. "<p>This line belongs to " .. http.escapeHtml(me) .. ".</p>"
  else
    out = out .. "<p>New here? Choose a name and a password of 6 letters or more.</p>"
  end
  if line.state == "active" then
    out = out .. "<p>Your internet is ON.</p>"
  else
    out = out .. "<p>Your internet is OFF. Ask the provider to switch it on.</p>"
  end
  out = out .. '<p><a href="tel:1000">Call the help desk</a> | <a href="sms:1000">Text the help desk</a></p>'
  return out .. form
end
