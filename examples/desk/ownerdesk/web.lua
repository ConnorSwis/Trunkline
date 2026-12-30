-- Desk section: the web sites webd serves on this computer.
return function(env)
  local path = "/etc/webd.cfg"
  if not fs.exists(path) then return nil end
  local desk = env.desk
  local store = require("trunkline.store")

  local function load() return store.readTable(path, {}) or {} end

  local function sites(config)
    local out = {}
    local function put(host, site)
      if type(site) == "string" then site = { root = site } end
      out[#out + 1] = { host = host, root = "/" .. fs.combine(site.root or "/www"), secure = site.secure == true }
    end
    local names = {}
    for host in pairs(config.sites or {}) do names[#names + 1] = host end
    table.sort(names)
    for _, host in ipairs(names) do put(host, config.sites[host]) end
    if config.default or #names == 0 then put("*", config.default or { root = "/www" }) end
    return out
  end

  local function root(host)
    for _, site in ipairs(sites(load())) do
      if site.host == host then return site.root end
    end
  end

  local function save(config)
    local ok, _, problem = store.writeTable(path, config)
    if not ok then return nil, problem end
    return true
  end

  return desk.section({
    id = "web", title = "Web sites",
    view = function()
      local rows = {}
      for _, site in ipairs(sites(load())) do
        local dev = fs.exists(fs.combine(site.root, ".dev"))
        rows[#rows + 1] = { id = site.host, text = site.host == "*" and "Every other name" or site.host,
          note = site.root .. (site.secure and ", https" or "") .. (dev and ", development mode" or ""),
          actions = { "check", dev and "live" or "develop", site.host ~= "*" and "remove" or nil } }
      end
      return {
        notes = { "Restart webd after adding or removing a site." },
        lists = { { title = "Sites", empty = "No sites.", rows = rows, actions = { "add" } } },
      }
    end,
    actions = {
      check = { label = "Check", run = function(_, ctx)
        local folder = root(ctx.row)
        if not folder or not fs.isDir(folder) then return nil, "The folder is missing." end
        local problems, count = require("trunkline.lhtml").check(folder)
        if #problems > 0 then return nil, #problems .. " to fix. " .. problems[1] end
        return count .. " files are fine."
      end },
      develop = { label = "Development on", confirm = "Enable live updates and error details?",
        run = function(_, ctx)
          local folder = root(ctx.row)
          if not folder then return nil, "No such site." end
          local key = require("trunkline.net").raw().crypto
          local ok, _, problem = store.writeAtomic(fs.combine(folder, ".dev"),
            key.toHex(key.randomBytes(16)) .. "\n")
          if not ok then return nil, problem end
          return "Turn off development mode when finished."
        end },
      live = { label = "Development off", run = function(_, ctx)
        local folder = root(ctx.row)
        if not folder then return nil, "No such site." end
        fs.delete(fs.combine(folder, ".dev"))
        return "Development mode is off."
      end },
      add = { label = "Add site", role = "owner", fields = {
        { name = "host", label = "Host name", required = true, max = 100 },
        { name = "folder", label = "Folder", required = true, max = 100 },
      }, run = function(values)
        local host = require("trunkline.dns").parseName(values.host)
        if not host then return nil, "That is not a host name." end
        local folder = "/" .. fs.combine(values.folder)
        -- Only folders which hold web pages: never system folders, settings or other services' data.
        -- /srv/sites is where web applications keep their data, password checks and keys: never served.
        if not (folder == "/www" or folder:match("^/www/") or folder == "/srv/www" or folder:match("^/srv/www/")
            or folder:match("^/sites/")) then
          return nil, "Use a folder under /www, /sites or /srv/www."
        end
        local config = load()
        config.sites = config.sites or {}
        if config.sites[host] then return nil, "That site exists." end
        config.sites[host] = { root = folder }
        if require("trunkline.secure").loadCert(host) then
          config.sites[host].secure, config.sites[host].redirect = true, true
        end
        if not fs.exists(folder) then fs.makeDir(folder) end
        local ok, problem = save(config)
        if not ok then return nil, problem end
        return "Added " .. host .. ". Restart webd."
      end },
      remove = { label = "Remove", role = "owner", confirm = "Stop serving this site? The files stay.",
        run = function(_, ctx)
          local config = load()
          if config.sites then config.sites[ctx.row] = nil end
          local ok, problem = save(config)
          if not ok then return nil, problem end
          return "Removed " .. ctx.row .. ". Restart webd."
        end },
    },
  })
end
