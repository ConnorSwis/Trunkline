-- Desk section: the print server on this computer.
return function(env)
  local path = "/etc/printd.cfg"
  if not fs.exists(path) then return nil end
  local desk = env.desk
  local store = require("trunkline.store")

  local function load()
    return require("printing.server").normalise(textutils.unserialise(store.read(path) or "{}"))
  end

  local function change(edit, message)
    local config, problem = load()
    if not config then return nil, problem end
    local ok, why = edit(config)
    if ok == false then return nil, why end
    ok, why = require("printing.server").normalise(config)
    if not ok then return nil, why end
    local written, _, message_ = store.writeTable(path, config)
    if not written then return nil, message_ end
    return message
  end

  return desk.section({
    id = "print", title = "Printing",
    view = function()
      local config, problem = load()
      if not config then return { notes = { "The settings are damaged: " .. tostring(problem) } } end
      local accounts, names = {}, {}
      for name in pairs(config.accounts) do names[#names + 1] = name end
      table.sort(names)
      for _, name in ipairs(names) do
        accounts[#accounts + 1] = { id = name, text = name, actions = { "remove" } }
      end
      return {
        figures = { desk.figure("Name", config.name), desk.figure("Who may print",
          config.access == "open" and "everyone" or config.access == "accounts" and "accounts" or "this network"),
          desk.figure("Price per page", config.price > 0 and config.price or "free") },
        lists = {
          { title = "Print accounts", empty = "None.", rows = accounts, actions = { "add", "access", "name" } },
        },
      }
    end,
    actions = {
      add = { label = "Add account", fields = {
        { name = "name", label = "Name", required = true, max = 32 },
        { name = "password", label = "Password (blank to generate)", type = "password", max = 128 },
      }, run = function(values)
        if not values.name:match("^[%w_%-%.]+$") then return nil, "Use letters and digits for the name." end
        local password = values.password or desk.password()
        if #password < 4 then return nil, "The password needs 4 characters or more." end
        local record, _, problem = require("trunkline.auth").register(password)
        if not record then return nil, problem end
        return change(function(config)
          if config.accounts[values.name] then return false, "That account exists." end
          config.accounts[values.name] = record
        end, "Added " .. values.name .. (values.password and "" or (". Password: " .. password)))
      end },
      remove = { label = "Remove", confirm = "Remove this print account?", run = function(_, ctx)
        return change(function(config) config.accounts[ctx.row] = nil end, "Removed " .. ctx.row)
      end },
      access = { label = "Who may print", role = "owner", fields = {
        { name = "access", label = "Allow", type = "select", options = { "this network", "accounts", "everyone" } },
      }, run = function(values)
        return change(function(config)
          if values.access == "accounts" then config.access = "accounts"
          elseif values.access == "everyone" then config.access = "open"
          else config.access, config.networks = "networks", {} end
        end, "Saved.")
      end },
      name = { label = "Rename printer", fields = { { name = "label", label = "Name", required = true, max = 32 } },
        run = function(values) return change(function(config) config.name = values.label end, "Saved.") end },
    },
  })
end
