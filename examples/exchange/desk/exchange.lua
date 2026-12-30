-- Desk section: the telephone exchange (pbxd) on this computer. Copy this file to /etc/desk/. It changes the settings the way the pbxd
-- commands do; a running pbxd takes them up within a second.
return function(env)
  -- The exchange package lies in /pkg/exchange.
  if package and not package.path:find("/pkg/exchange/", 1, true) then
    package.path = "/pkg/exchange/?.lua;" .. package.path
  end
  local path, data = "/etc/pbxd.cfg", "/srv/pbxd"
  if not fs.exists(path) then return nil end
  local desk = env.desk
  local store = require("trunkline.store")

  local function load()
    local pbx = require("pbx.server")
    local value = textutils.unserialise(store.read(path) or "{}")
    local config, problem = pbx.normalise(value)
    return config, pbx, problem
  end

  -- One pbxd command. password answers the question it may ask.
  local function admin(words, password)
    local config, pbx, problem = load()
    if not config then return nil, problem end
    local lines, why = pbx.admin(config, words, function() return password end, { data = data })
    if not lines then return nil, why end
    local ok, _, message = store.writeTable(path, config)
    if not ok then return nil, message end
    return lines[1] or "Done."
  end

  local function sorted(map)
    local out = {}
    for key in pairs(map) do out[#out + 1] = key end
    table.sort(out)
    return out
  end

  local function split(text)
    local out = {}
    for word in tostring(text):gmatch("[^%s,]+") do out[#out + 1] = word end
    return out
  end

  local function command(name, ctx, ...)
    local words = { name, ctx.row }
    for _, word in ipairs({ ... }) do words[#words + 1] = word end
    return admin(words)
  end

  local function number(label)
    return { name = "number", label = label or "Number", required = true, max = 32 }
  end

  return desk.section({
    id = "exchange", title = "Phones",
    view = function()
      local config, pbx, problem = load()
      if not config then return { notes = { "The settings are damaged: " .. tostring(problem) } } end
      local numbers, groups, tools = {}, {}, {}
      for _, n in ipairs(sorted(config.numbers)) do
        local entry, off = config.numbers[n], config.suspended[n]
        numbers[#numbers + 1] = { id = n, text = n .. "  " .. (entry.name or ""),
          note = "account " .. entry.account .. (off and ", suspended" or ""),
          actions = { "name", off and "resume" or "suspend", "remove" } }
      end
      local signups = pbx.loadSignups(data)
      for _, n in ipairs(sorted(signups and signups.numbers or {})) do
        local record = signups.numbers[n]
        if not config.numbers[n] then
          local off = config.suspended[n]
          numbers[#numbers + 1] = { id = n, text = n .. "  " .. (record.name or ""),
            note = "signed up" .. (off and ", suspended" or ""),
            actions = { "name", off and "resume" or "suspend", "remove" } }
        end
      end
      for _, n in ipairs(sorted(config.groups)) do
        local group = config.groups[n]
        groups[#groups + 1] = { id = n, text = "Group " .. n .. "  " .. (group.name or ""),
          note = table.concat(group.members, " ") .. ", " .. group.mode, actions = { "name", "ungroup" } }
      end
      for _, n in ipairs(sorted(config.queues)) do
        local queue = config.queues[n]
        tools[#tools + 1] = { id = n, text = "Queue " .. n .. "  " .. (queue.name or ""),
          note = table.concat(queue.members, " "), actions = { "unqueue" } }
      end
      for _, n in ipairs(sorted(config.menus)) do
        local menu, options = config.menus[n], {}
        for _, digit in ipairs(sorted(menu.options)) do
          options[#options + 1] = digit .. ": " .. menu.options[digit].label
        end
        tools[#tools + 1] = { id = n, text = "Menu " .. n .. "  " .. menu.text,
          note = table.concat(options, ", "), actions = { "option", "unmenu" } }
      end
      return {
        figures = { desk.figure("Numbers", #numbers),
          desk.figure("Domain", config.domain ~= "" and config.domain or "none"),
          desk.figure("Sign-up", config.signup.enabled and "open" or "closed") },
        lists = {
          { title = "Numbers", empty = "No numbers yet.", rows = numbers, actions = { "add", "signup" } },
          { title = "Groups", empty = "None.", rows = groups, actions = { "group" } },
          { title = "Menus and queues", empty = "None.", rows = tools, actions = { "queue", "menu" } },
        },
      }
    end,
    actions = {
      add = { label = "Add number", fields = { number(),
        { name = "password", label = "Password (blank to generate)", type = "password", max = 128 } },
        run = function(values)
          local password = values.password or desk.password()
          local done, problem = admin({ "add", values.number }, password)
          if not done then return nil, problem end
          return done .. (values.password and "" or (". Password: " .. password))
        end },
      remove = { label = "Remove", confirm = "Remove this number?", run = function(_, ctx)
        return command("remove", ctx)
      end },
      suspend = { label = "Suspend", confirm = "Stop calls and texts for this number?",
        run = function(_, ctx) return command("suspend", ctx) end },
      resume = { label = "Resume", run = function(_, ctx) return command("resume", ctx) end },
      name = { label = "Name", fields = { { name = "label", label = "Listed as", max = 32 } },
        run = function(values, ctx) return command("name", ctx, values.label) end },
      signup = { label = "Number sign-up", fields = {
        { name = "to", label = "Allow sign-up", type = "select", options = { "on", "off" } } },
        run = function(values) return admin({ "signup", values.to }) end },
      group = { label = "Add or change group", fields = { number("Group number"),
        { name = "members", label = "Members", required = true } },
        run = function(values) return admin({ "group", values.number, table.unpack(split(values.members)) }) end },
      ungroup = { label = "Remove", confirm = "Remove this group?",
        run = function(_, ctx) return command("group", ctx) end },
      queue = { label = "Add or change queue", fields = { number("Queue number"),
        { name = "label", label = "Name", required = true, max = 32 },
        { name = "members", label = "Members", required = true } },
        run = function(values)
          return admin({ "queue", values.number, values.label, table.unpack(split(values.members)) })
        end },
      unqueue = { label = "Remove", confirm = "Remove this queue?",
        run = function(_, ctx) return command("queue", ctx, "off") end },
      menu = { label = "Add or edit menu", fields = { number("Menu number"),
        { name = "words", label = "Menu message", required = true, max = 120 } },
        run = function(values)
          return admin({ "menu", values.number, "text", table.unpack(split(values.words)) })
        end },
      option = { label = "Set a key", fields = {
        { name = "digit", label = "Key", type = "select",
          options = { "1", "2", "3", "4", "5", "6", "7", "8", "9", "0" } },
        { name = "to", label = "Ring number (blank to remove)", max = 64 },
        { name = "label", label = "Called", max = 32 } },
        run = function(values, ctx)
          local words = split(values.label or "")
          return command("menu", ctx, values.digit, values.to or "off", table.unpack(words))
        end },
      unmenu = { label = "Remove", confirm = "Remove this menu?",
        run = function(_, ctx) return command("menu", ctx, "off") end },
    },
  })
end
