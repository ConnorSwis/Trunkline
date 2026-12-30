-- Desk section: the members of the domain (on the computer which keeps them).
return function(env)
  local members = require("accounts.members")
  local config = members.loadConfig()
  if not config then return nil end
  local desk = env.desk
  local function open() return members.open(config) end

  -- What a db call returned, as an action's answer.
  local function said(ok, _, problem, message)
    if not ok then return nil, problem end
    return message
  end

  -- Staff act on members only, never on an owner or another staff member.
  local function target(ctx)
    local found, _, problem = open():get(ctx.row or "")
    if not found then return nil, problem end
    if ctx.role ~= "owner" and (members.hasRole(found, "owner") or members.hasRole(found, "staff")) then
      return nil, "Only an owner may do that."
    end
    return found
  end

  return desk.section({
    id = "people", title = "People",
    view = function()
      local db = open()
      local people, active = {}, 0
      for _, each in ipairs(db:list()) do
        if each.state == "active" then active = active + 1 end
        local note = { each.state, table.concat(each.roles, " ") }
        if each.number then note[#note + 1] = "phone " .. each.number end
        people[#people + 1] = { id = each.name, text = each.name .. "@" .. config.domain,
          note = table.concat(note, ", "),
          actions = { each.state == "suspended" and "resume" or "suspend", "password", "roles", "remove" } }
      end
      local waiting = {}
      for _, entry in ipairs(db:invites()) do
        waiting[#waiting + 1] = { id = entry.key, text = entry.name or "Anyone with the code",
          note = table.concat(entry.roles, " ") .. ", until " .. os.date("!%d %b", entry.expires),
          actions = { "revoke" } }
      end
      return {
        figures = { desk.figure("Active", active), desk.figure("Sign-up", config.open and "open" or "invitation") },
        lists = {
          { title = "People", empty = "Nobody yet.", rows = people, actions = { "add", "invite" } },
          { title = "Pending invitations", empty = "None.", rows = waiting },
          { title = "Other computers", actions = { "code" }, rows = {} },
        },
      }
    end,
    actions = {
      add = { label = "Add", fields = {
        { name = "name", label = "Name", required = true, max = 16 },
        { name = "password", label = "Password (blank to generate)", type = "password", max = 128 },
        { name = "phone", label = "Phone number", type = "select", options = { "yes", "no" }, value = "yes" },
      }, run = function(values, ctx)
        local name = values.name:lower()
        local db = open()
        if db:get(name) then return nil, "That name is taken." end
        local password = values.password or desk.password()
        local made, _, problem = db:add({ name = name, password = password,
          number = values.phone == "no" and false or "" }, ctx.who)
        if not made then return nil, problem end
        return "Added " .. name .. "@" .. config.domain
          .. (values.password and "" or (". Password: " .. password))
          .. (made.number and (". Phone " .. made.number) or "")
      end },
      invite = { label = "Invite", fields = { { name = "name", label = "Name (blank to let them choose)", max = 16 } },
        run = function(values, ctx)
          local text, _, problem = open():invite({ name = values.name and values.name:lower() }, ctx.who)
          if not text then return nil, problem end
          local link = members.joinLink(config, text)
          return "Code " .. text .. ", good once for 7 days: "
            .. (link or ("but " .. config.host .. " has no join page here. Use Add, or see 'membersd invite'."))
        end },
      revoke = { label = "Revoke", confirm = "Revoke this invitation?", run = function(_, ctx)
        return said(open():revoke(ctx.row, ctx.who), nil, nil, "Invitation revoked.")
      end },
      suspend = { label = "Suspend", confirm = "Suspend this account? The user will be signed out within a minute.",
        run = function(_, ctx)
          local found, why = target(ctx)
          if not found then return nil, why end
          local done, _, problem = open():suspend(ctx.row, ctx.member)
          if not done then return nil, problem end
          return ctx.row .. " is suspended."
        end },
      resume = { label = "Resume", run = function(_, ctx)
        local found, why = target(ctx)
        if not found then return nil, why end
        local done, _, problem = open():resume(ctx.row, ctx.member)
        if not done then return nil, problem end
        return ctx.row .. " is " .. done.state .. "."
      end },
      password = { label = "New password", confirm = "Reset this password?", fields = {
        { name = "password", label = "Password (blank to generate)", type = "password", max = 128 },
      }, run = function(values, ctx)
        local found, why = target(ctx)
        if not found then return nil, why end
        local password = values.password or desk.password()
        local done, _, problem = open():setPassword(ctx.row, password, ctx.who)
        if not done then return nil, problem end
        return values.password and "Password changed." or ("New password: " .. password)
      end },
      roles = { label = "Roles", role = "owner", fields = {
        { name = "roles", label = "Roles (owner staff member ...)", required = true, max = 100 },
      }, run = function(values, ctx)
        local words = {}
        for word in values.roles:lower():gmatch("%S+") do words[#words + 1] = word end
        local done, _, problem = open():setRoles(ctx.row, words, ctx.member)
        if not done then return nil, problem end
        return "Roles of " .. ctx.row .. ": " .. table.concat(done.roles, " ")
      end },
      remove = { label = "Remove", confirm = "Permanently remove this account?", fields = {
        { name = "mail", label = "Their mail", type = "select", options = { "keep 7 days", "delete" },
          value = "keep 7 days" },
      }, run = function(values, ctx)
        local found, why = target(ctx)
        if not found then return nil, why end
        local done, _, problem = open():remove(ctx.row, values.mail == "delete" and "delete" or "keep", ctx.member)
        if not done then return nil, problem end
        return "Removed " .. ctx.row .. "."
      end },
      code = { label = "Code for another computer", role = "owner", fields = {
        { name = "service", label = "Service", type = "select", options = members.SERVICES, value = "mail" },
      }, run = function(values, ctx)
        local text, _, problem = open():joinCode(values.service, ctx.who)
        if not text then return nil, problem end
        local programs = { mail = "maild", phone = "<your phone company>", chat = "ircd", print = "printd", web = "webd" }
        return "On that computer, within 10 minutes: " .. programs[values.service] .. " members join "
          .. config.domain .. " " .. text
      end },
    },
  })
end
