-- Desk section: the mail boxes of the maild on this computer.
return function(env)
  local path = "/etc/maild.cfg"
  if not fs.exists(path) then return nil end
  local desk = env.desk
  local store = require("trunkline.store")
  local mailserver = require("mailer.server")
  local mail = require("trunkline.mail")

  local function load() return assert(mailserver.loadConfig(path)) end

  local function full(config, name)
    if not name:find("@", 1, true) then name = name .. "@" .. tostring(config.domains[1]) end
    return mail.parseAddress(name)
  end

  local function saveAliases(aliases)
    local raw, _, problem = store.readTable(path, {})
    if not raw then return nil, problem end
    raw.aliases = aliases
    local ok, _, why = store.writeTable(path, raw)
    if not ok then return nil, why end
    return true
  end

  local function said(message, ok, _, problem)
    if not ok then return nil, problem end
    return message
  end

  return desk.section({
    id = "mail", title = "Mail",
    view = function()
      local config = load()
      local boxes = {}
      local users = mailserver.users(config)
      table.sort(users)
      for _, user in ipairs(users) do
        local record = mailserver.account(config, user)
        local used, count = mailserver.usage(config, user)
        local member = record and record.member
        boxes[#boxes + 1] = { id = user, text = user,
          note = ("%d messages, %d of %d KiB%s"):format(count, math.ceil(used / 1024),
            math.floor(mailserver.quota(config, user) / 1024), member and ", member (see People)" or ""),
          actions = member and { "quota" } or { "remove", "password", "quota" } }
      end
      local aliases, names = {}, {}
      for name in pairs(config.aliases) do names[#names + 1] = name end
      table.sort(names)
      for _, name in ipairs(names) do
        aliases[#aliases + 1] = { id = name, text = name, note = "to " .. table.concat(config.aliases[name], " "),
          actions = { "unalias" } }
      end
      return {
        figures = { desk.figure("Boxes", #boxes), desk.figure("Waiting to send", #mailserver.queue(config)) },
        notes = #config.domains == 0 and { "Run maild init <domain> on the mail server." }
          or { "Domains: " .. table.concat(config.domains, " ") },
        lists = {
          { title = "Boxes", empty = "No mailboxes.", rows = boxes, actions = { "add" } },
          { title = "Aliases", empty = "None.", rows = aliases, actions = { "alias" } },
        },
      }
    end,
    actions = {
      add = { label = "Add mailbox", fields = {
        { name = "name", label = "Name", required = true, max = 100 },
        { name = "password", label = "Password (blank to generate)", type = "password", max = 128 },
      }, run = function(values)
        local config = load()
        local address = full(config, values.name:lower())
        if not address then return nil, "That is not an address." end
        local password = values.password or desk.password()
        return said("Added " .. address .. (values.password and "" or (". Password: " .. password)),
          mailserver.addUser(config, address, password))
      end },
      remove = { label = "Remove", confirm = "Delete this mailbox and all its mail?", run = function(_, ctx)
        return said("Removed " .. ctx.row, mailserver.removeUser(load(), ctx.row))
      end },
      password = { label = "New password", fields = {
        { name = "password", label = "Password (blank to generate)", type = "password", max = 128 },
      }, run = function(values, ctx)
        local password = values.password or desk.password()
        return said(values.password and "Password changed." or ("New password: " .. password),
          mailserver.setPassword(load(), ctx.row, password))
      end },
      quota = { label = "Size", fields = { { name = "kib", label = "KiB (blank for default)", max = 8 } },
        run = function(values, ctx)
          local kib = tonumber(values.kib)
          if values.kib and not kib then return nil, "Give a number of KiB." end
          return said("Saved.", mailserver.setQuota(load(), ctx.row, kib and math.floor(kib) * 1024))
        end },
      alias = { label = "Add alias", fields = {
        { name = "name", label = "Alias", required = true, max = 100 },
        { name = "to", label = "Delivers to (names)", required = true },
      }, run = function(values)
        local config = load()
        local alias, _, domain = full(config, values.name:lower())
        if not alias or not mailserver.isLocal(config, domain) then return nil, "That is not an address here." end
        if mailserver.account(config, alias) then return nil, "Mailbox name already in use." end
        local targets = {}
        for word in values.to:lower():gmatch("[^%s,]+") do
          local target = full(config, word)
          if not target or not (mailserver.account(config, target) or config.aliases[target]) then
            return nil, word .. " is not a box or alias here."
          end
          if #targets < 20 then targets[#targets + 1] = target end
        end
        if #targets == 0 then return nil, "Name at least one box." end
        local count = 0
        for _ in pairs(config.aliases) do count = count + 1 end
        if count >= 100 then return nil, "Too many aliases." end
        config.aliases[alias] = targets
        local ok, problem = saveAliases(config.aliases)
        if not ok then return nil, problem end
        return alias .. " added."
      end },
      unalias = { label = "Remove", confirm = "Remove this alias?", run = function(_, ctx)
        local aliases = load().aliases
        aliases[ctx.row] = nil
        local ok, problem = saveAliases(aliases)
        if not ok then return nil, problem end
        return "Removed " .. ctx.row
      end },
    },
  })
end
