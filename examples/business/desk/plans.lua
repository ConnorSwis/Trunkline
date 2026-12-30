-- Desk section: the plans of the router beside this computer. Copy this file to /etc/desk/.
return function(env)
  if not peripheral or not peripheral.find("trunkline_router") then return nil end
  local desk = env.desk

  -- A call of the router, unlocked with the password kept in the desk settings, if any.
  local function router(method, ...)
    local device = peripheral.find("trunkline_router")
    if not device then return nil, "No router beside this computer." end
    if env.config.routerPassword and device.unlock then
      device.unlock(env.config.routerPassword)
    end
    local result, code, message = device[method](...)
    if result == nil then
      return nil, tostring(message or code) .. (code == "denied" and " (desk router <password>)" or "")
    end
    return result
  end

  local function limits(record)
    local out = {}
    if record.bytes then out[#out + 1] = math.floor(record.bytes / 1000) .. " kB left" end
    if record.down then out[#out + 1] = math.floor(record.down / 1000) .. " kB/s" end
    if record.ends then
      out[#out + 1] = math.max(0, math.ceil((record.ends - os.epoch("utc")) / 60000)) .. " min left"
    end
    if record.state ~= "active" then out[#out + 1] = (record.state:gsub("_", " ")) end
    return #out > 0 and table.concat(out, ", ") or "no limit"
  end

  return desk.section({
    id = "plans", title = "Plans",
    view = function()
      local rows = {}
      local list = router("devices", { only = "customers" })
      for _, record in ipairs(list and list.devices or {}) do
        if record.service then
          rows[#rows + 1] = { id = record.deviceId, text = record.name or "Plan",
            note = record.deviceId:sub(1, 8) .. ": " .. limits(record), actions = { "clear" } }
        end
      end
      local rules, problem = router("rules")
      return {
        figures = { desk.figure("Plans", #rows),
          desk.figure("Without a plan", rules and (rules.open and "open" or "sign-in page only") or "?") },
        notes = rules and rules.portal and { "Sign-up page: " .. rules.portal } or { problem },
        lists = { { title = "Devices with a plan", empty = "None.", rows = rows,
          actions = { "set", "open", "close" } } },
      }
    end,
    actions = {
      set = { label = "Assign plan", fields = {
        { name = "device", label = "Device ID", required = true, max = 64 },
        { name = "label", label = "Plan name", max = 24 },
        { name = "kb", label = "Data in kB (blank for unlimited)", max = 10 },
        { name = "minutes", label = "Minutes (blank for unlimited)", max = 8 },
      }, run = function(values)
        local changes = { name = values.label or "Plan", bytes = false, ends = false }
        if values.kb then
          if not tonumber(values.kb) then return nil, "Enter the data limit in kB." end
          changes.bytes = math.floor(tonumber(values.kb) * 1000)
        end
        if values.minutes then
          if not tonumber(values.minutes) then return nil, "Enter a number of minutes." end
          changes.ends = os.epoch("utc") + math.floor(tonumber(values.minutes) * 60000)
        end
        local done, problem = router("setDevice", values.device, changes)
        if not done then return nil, problem end
        return "Plan set."
      end },
      clear = { label = "Remove", confirm = "Remove this plan?", run = function(_, ctx)
        local done, problem = router("setDevice", ctx.row, { service = false })
        if not done then return nil, problem end
        return "Removed."
      end },
      open = { label = "Allow full access", role = "owner", confirm = "Allow full access without a plan?",
        run = function()
          local done, problem = router("setRules", { open = true })
          if not done then return nil, problem end
          return "Full access enabled."
        end },
      close = { label = "Require a plan", role = "owner", confirm = "Restrict access for devices without a plan?", fields = {
        { name = "portal", label = "Sign-up page (https://...)", required = true },
        { name = "free", label = "Free addresses (name server, bank)", required = true },
      }, run = function(values)
        local free = {}
        for word in values.free:gmatch("[^%s,]+") do free[#free + 1] = word end
        local done, problem = router("setRules", { open = false, portal = values.portal, free = free })
        if not done then return nil, problem end
        return "Devices now need a plan."
      end },
    },
  })
end
