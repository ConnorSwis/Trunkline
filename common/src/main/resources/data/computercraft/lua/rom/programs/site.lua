-- site: make a website from a template, work on it, check it and publish it.
local ui = require("trunkline.ui")
local store = require("trunkline.store")

local argv, flags = ui.args({ ... }, { domain = true, title = true, at = true })

local CONFIG, WEBD = "/etc/site.cfg", "/etc/webd.cfg"
local TEMPLATES = "rom/trunkline/templates"
-- The templates of the base; installed packages and 'pkg' add more.
local BASE = {
  { "blank", "one page" }, { "home", "your homepage" }, { "form", "contact form" }, { "event", "sign-up list" },
}
local INSTALLED = "/pkg/templates"

local function templates()
  local list, seen = {}, {}
  local function add(name, text)
    if type(name) == "string" and name:match("^[a-z0-9%-]+$") and not seen[name] then
      seen[name] = true
      list[#list + 1] = { name, type(text) == "string" and text or "" }
    end
  end
  for _, each in ipairs(BASE) do add(each[1], each[2]) end
  local found, packages = pcall(require, "trunkline.packages")
  if found and packages.templates then
    local ran, more = pcall(packages.templates)
    if ran and type(more) == "table" then
      for _, each in ipairs(more) do add(each.name, each.text) end
    end
  end
  for _, dir in ipairs({ TEMPLATES, INSTALLED }) do
    if fs.isDir(dir) then
      for _, name in ipairs(fs.list(dir)) do
        if fs.isDir(fs.combine(dir, name)) then add(name, "") end
      end
    end
  end
  return list
end

local function usage()
  print("Usage:")
  print(" site new [template]")
  print(" site theme [name]")
  print(" site edit [file]")
  print(" site check")
  print(" site publish")
  print(" site dev [off]")
  print(" site owner [name]")
  print(" site use <folder>")
  print(" site hooks <url> <key>")
  print("Releases and access:")
  print(" site content")
  print(" site push <file> [as]")
  print(" site pull <path> [file]")
  print(" site drop <path>")
  print(" site release [note]")
  print(" site releases")
  print(" site rollback <n>")
  print(" site preview")
  print(" site grant <role> [who]")
  print(" site grants")
  print(" site revoke <id>")
  print(" site handoff <id> [keep]")
  print(" site join <host> <code>")
  print("With --at <host> these work")
  print("on a site elsewhere.")
end

local command = argv[1]
if flags.help or not command then return usage() end

local sites = store.readTable(CONFIG, {}) or {}
sites.folders = sites.folders or {}

local function ask(question, default)
  write(question .. (default and default ~= "" and (" [" .. default .. "]") or "") .. ": ")
  local answer = read()
  if not answer or answer:match("^%s*$") then return default end
  return (answer:match("^%s*(.-)%s*$"))
end

local function save() assert(store.writeTable(CONFIG, sites)) end

-- The site being worked on.
local function current()
  local folder = sites.current
  if not folder or not fs.isDir(folder) then
    ui.fail("no site yet", "not_found", "Run 'site new'.")
    return nil
  end
  return folder, sites.folders[folder] or { name = fs.getName(folder) }
end

local function dataDir(entry) return "/srv/sites/" .. entry.name end

local function setData(entry, changes)
  local path = dataDir(entry) .. "/config"
  local config = store.readTable(path, {}) or {}
  for key, value in pairs(changes) do config[key] = value end
  return store.writeTable(path, config)
end

local function key()
  return _G.trunkline.crypto.toHex(_G.trunkline.crypto.randomBytes(16))
end

local function development(folder, on)
  local path = fs.combine(folder, ".dev")
  if not on then
    fs.delete(path)
    return
  end
  if not fs.exists(path) then assert(store.writeAtomic(path, key() .. "\n")) end
  local secret = store.read(path):match("%x+")
  local address = require("trunkline.net").localAddress()
  print("Development mode is on:")
  print("changes show at once, and")
  print("you see errors. Elsewhere,")
  print("open this once:")
  print(" " .. (address or "<address>") .. "/?dev=" .. secret)
end

local function copyTemplate(from, to, replacements)
  local kept = {}
  for _, name in ipairs(fs.list(from)) do
    local source, target = fs.combine(from, name), fs.combine(to, name)
    if fs.isDir(source) then
      for _, path in ipairs(copyTemplate(source, target, replacements)) do kept[#kept + 1] = path end
    elseif name == "package.cfg" then
      -- It describes the template, it is no page of the site.
    elseif fs.exists(target) then
      kept[#kept + 1] = target
    else
      local text = store.read(source)
      for word, value in pairs(replacements) do text = text:gsub(word, (value:gsub("%%", "%%%%"))) end
      assert(store.writeAtomic(target, text))
    end
  end
  return kept
end

-- Make webd serve the folder, without disturbing what it serves already.
local function serve(folder, domain)
  local config, _, problem = store.readTable(WEBD, {})
  if not config then return ui.fail(problem, "invalid", "Fix " .. WEBD) end
  config.port = config.port or 80
  local function same(site)
    return site and fs.combine(type(site) == "string" and site or site.root or "/www") == fs.combine(folder)
  end
  local entry = domain and config.sites and config.sites[domain]
  if domain then
    config.sites = config.sites or {}
    if not same(entry) then config.sites[domain] = { root = folder } end
    local secure = require("trunkline.secure")
    if secure.loadCert(domain) then
      config.sites[domain] = type(config.sites[domain]) == "table" and config.sites[domain] or { root = folder }
      config.sites[domain].secure, config.sites[domain].redirect = true, true
    end
  elseif not same(config.default) then
    local found = false
    for _, site in pairs(config.sites or {}) do found = found or same(site) end
    if not found then
      if config.default or config.sites and next(config.sites) then
        return false
      end
      config.default = { root = folder }
    end
  end
  assert(store.writeTable(WEBD, config))
  return true
end

---------------------------------------------------------------------------- content: releases and access
local CONTENT = { push = true, pull = true, drop = true, release = true, releases = true, rollback = true,
  preview = true, grant = true, grants = true, revoke = true, handoff = true }

local function problem(code, message) return ui.fail(tostring(message), code) end

-- Turn a site's folder into content: its pages and pictures become the first release.
local function startContent()
  local folder, entry = current()
  if not folder then return end
  local content = require("trunkline.content")
  local dir = entry.content or ("/srv/content/" .. entry.name)
  local held, code, message = content.open(dir, { host = entry.domain })
  if not held then return problem(code, message) end
  local added = 0
  local function import(from, prefix)
    for _, name in ipairs(fs.list(from)) do
      local source, path = fs.combine(from, name), prefix .. name
      if fs.isDir(source) then
        if prefix == "" and name ~= "app" then import(source, name .. "/") end
      elseif content.validPath(path) then
        local ok, _, why = held:put(path, store.read(source) or "")
        if ok then added = added + 1 else ui.print(path .. ": " .. tostring(why), colours.orange) end
      end
    end
  end
  if not entry.content then
    import(folder, "")
    if added > 0 then
      local number
      number, code, message = held:publish("first")
      if not number then return problem(code, message) end
    end
  end
  if serve(folder, entry.domain) == false then
    print("Add " .. folder .. " to " .. WEBD .. " first.")
    return
  end
  local config = store.readTable(WEBD, {})
  local function ours(site)
    return site and fs.combine(type(site) == "string" and site or site.root or "/www") == fs.combine(folder)
  end
  -- The entry which serves this folder: by its domain, else the default, else whichever name has it.
  local holder, at = config, "default"
  if entry.domain and config.sites and config.sites[entry.domain] then
    holder, at = config.sites, entry.domain
  elseif not ours(config.default) then
    for name, site in pairs(config.sites or {}) do
      if ours(site) then holder, at = config.sites, name end
    end
  end
  local served = holder[at]
  if type(served) == "string" then
    served = { root = served }
    holder[at] = served
  end
  if not served then
    print("Add " .. folder .. " to " .. WEBD .. " first.")
    return
  end
  served.content = dir
  assert(store.writeTable(WEBD, config))
  entry.content = dir
  sites.folders[folder] = entry
  save()
  ui.print("Releases are on (" .. added .. " files).", colours.lime)
  print("Change pages with")
  print(" site push <file>")
  print(" site release")
  if not served.secure then
    print("Editing from elsewhere needs")
    print("https: cert <name>.")
  end
  print("Then: service restart webd")
end

local function contentCommand()
  local host = flags.at and tostring(flags.at):lower()
  local content = require("trunkline.content")
  local held, remote
  if host then
    local token = sites.remotes and sites.remotes[host]
    if not token then return problem("denied", "no access to " .. host .. ". Run 'site join " .. host .. " <code>'.") end
    if not ui.requireNetwork() then return end
    remote = function(fields)
      fields.token = token
      return content.call(host, fields)
    end
  else
    local folder, entry = current()
    if not folder then return end
    if not entry.content then return problem("not_found", "releases are off here. Run 'site content'.") end
    local code, message
    held, code, message = content.open(entry.content, { host = entry.domain })
    if not held then return problem(code, message) end
  end

  local function done(value, code, message)
    if not value then
      problem(code, message)
      return false
    end
    return true
  end

  if command == "push" then
    local file = argv[2]
    if not file then return usage() end
    local data, code, message = store.read("/" .. shell.resolve(file))
    if not data then return problem(code, message) end
    local path = argv[3] or fs.getName(file)
    if host then
      if done(remote({ action = "put", path = path, data = data })) then print("In the draft: " .. path) end
    elseif done(held:put(path, data)) then
      print("In the draft: " .. path)
    end
  elseif command == "pull" then
    local path = argv[2]
    if not path then return usage() end
    local target = "/" .. shell.resolve(argv[3] or fs.getName(path))
    if fs.exists(target) then return problem("exists", target .. " is already here. Move it first.") end
    local data, code, message
    if host then data, code, message = remote({ action = "get", path = path })
    else data, code, message = held:read(path) end
    if not data then return problem(code, message) end
    assert(store.writeAtomic(target, data))
    print("Saved " .. target)
  elseif command == "drop" then
    if not argv[2] then return usage() end
    local ok
    if host then ok = done(remote({ action = "rm", path = argv[2] }))
    else ok = done(held:delete(argv[2])) end
    if ok then print("Removed from the draft.") end
  elseif command == "release" then
    local note = table.concat(argv, " ", 2)
    local number, code, message
    if host then number, code, message = remote({ action = "publish", note = note })
    else number, code, message = held:publish(note) end
    if done(number, code, message) then ui.print("Release " .. tostring(number):match("%d+") .. " is live.", colours.lime) end
  elseif command == "releases" then
    if host then
      local text, code, message = remote({ action = "releases" })
      if done(text, code, message) then write(text) end
    else
      local list, code, message = held:releases()
      if not done(list, code, message) then return end
      if #list == 0 then print("No releases yet.") end
      for _, each in ipairs(list) do
        print(each.n .. (each.live and " live " or "      ") .. tostring(each.note))
      end
    end
  elseif command == "rollback" then
    if not tonumber(argv[2]) then return usage() end
    local ok
    if host then ok = done(remote({ action = "rollback", release = argv[2] }))
    else ok = done(held:rollback(tonumber(argv[2]))) end
    if ok then print("Release " .. argv[2] .. " is live.") end
  elseif command == "preview" then
    local key, link, message
    if host then
      key, link, message = remote({ action = "preview" })
      if not done(key, link, message) then return end
      link = "https://" .. host .. content.PREVIEW .. "?k=" .. key:match("%x+")
    else
      key, link, message = held:preview()
      if not done(key, link, message) then return end
    end
    print("Open once, within 10 min:")
    print(link or (content.PREVIEW .. "?k=" .. key))
  elseif command == "grant" then
    local role = argv[2]
    if not role then return usage() end
    local label = table.concat(argv, " ", 3)
    local secret, id, message
    if host then
      local reply, code, why = remote({ action = "grant", role = role, label = label })
      if not done(reply, code, why) then return end
      secret, id = reply:match("^(%S+) (%S+)")
    else
      secret, id, message = held:grant(role, label)
      if not done(secret, id, message) then return end
    end
    print("Give them this code, good")
    print("for 10 minutes:")
    ui.print(" " .. secret, colours.yellow)
    print("Grant " .. id .. " (" .. role .. ")")
  elseif command == "grants" then
    if host then
      local text, code, message = remote({ action = "grants" })
      if done(text, code, message) then write(text) end
    else
      local list, code, message = held:grants()
      if not done(list, code, message) then return end
      if #list == 0 then print("Nobody else has access.") end
      for _, each in ipairs(list) do
        print(each.id .. " " .. each.role .. " " .. each.label .. (each.waiting and " (waiting)" or ""))
      end
    end
  elseif command == "revoke" or command == "handoff" then
    local id = argv[2]
    if not id then return usage() end
    local keep = argv[3] == "keep"
    if command == "handoff" and not keep and not flags.yes
        and not ui.confirm("Make " .. id .. " owner and end all other access", false) then
      return
    end
    local ok
    if host then
      ok = done(remote({ action = command, id = id, keep = keep and "1" or nil }))
    elseif command == "revoke" then
      ok = done(held:revoke(id))
    else
      ok = done(held:handoff(id, keep))
    end
    if ok then print("Done.") end
  end
end

if command == "content" then
  startContent()
elseif command == "join" then
  local host, secret = argv[2] and argv[2]:lower(), argv[3]
  if not host or not secret then return usage() end
  if not ui.requireNetwork() then return end
  local content = require("trunkline.content")
  local reply, code, message = content.call(host, { action = "redeem", code = secret })
  if not reply then return problem(code, message) end
  sites.remotes = sites.remotes or {}
  sites.remotes[host] = reply:match("%x+")
  save()
  ui.print("You have access to " .. host .. ".", colours.lime)
  print("Try: site releases --at " .. host)
elseif CONTENT[command] then
  contentCommand()
elseif command == "theme" then
  local folder, entry = current()
  if not folder then return end
  local name = argv[2]
  local from = name and name:match("^[a-z0-9%-]+$") and fs.combine("/pkg/themes", name)
  if not from or not fs.isDir(from) then
    print("Themes: pkg install host/name")
    for _, each in ipairs(fs.isDir("/pkg/themes") and fs.list("/pkg/themes") or {}) do print(" " .. each) end
    return
  end
  -- A theme which brings code into a served folder is asked about first.
  local scripts = {}
  local function look(dir, prefix)
    for _, each in ipairs(fs.list(dir)) do
      local path = fs.combine(dir, each)
      if fs.isDir(path) then
        look(path, prefix .. each .. "/")
      elseif each:match("%.lua$") or each:match("%.lhtml$") then
        scripts[#scripts + 1] = prefix .. each
      end
    end
  end
  look(from, "")
  if #scripts > 0 and not flags.yes then
    ui.print("This theme contains code (" .. #scripts .. "):", colours.orange)
    for _, path in ipairs(scripts) do print(" " .. path) end
    if ask("Copy it (y/n)", "n"):lower():sub(1, 1) ~= "y" then
      print("Nothing changed.")
      return
    end
  end
  local replacements = { __NAME__ = entry.name, __TITLE__ = entry.name }
  for _, path in ipairs(copyTemplate(from, folder, replacements)) do
    if ask("Replace " .. path .. " (y/n)", "n"):lower():sub(1, 1) == "y" then
      local source = fs.combine(from, path:sub(#fs.combine(folder) + 2))
      fs.delete(path .. ".old")
      fs.copy(path, path .. ".old")
      assert(store.writeAtomic(path, store.read(source)))
    end
  end
  print("Theme copied.")
elseif command == "new" then
  local template = argv[2]
  if not template then
    local list = templates()
    for i, entry in ipairs(list) do print((" %d %-8s %s"):format(i, entry[1], entry[2]):sub(1, 26)) end
    local answer = ask("Which", "1")
    template = list[tonumber(answer)] and list[tonumber(answer)][1] or answer
  end
  local from = TEMPLATES .. "/" .. template
  if not fs.isDir(from) and template:match("^[a-z0-9%-]+$") then
    from = fs.combine(INSTALLED, template)
  end
  if not template:match("^[a-z0-9%-]+$") or not fs.isDir(from) then
    return ui.fail("no template " .. template, "not_found", "Run 'site new' for the list.")
  end
  local folder = "/" .. fs.combine(argv[3] or ask("Folder", "/www"))
  local name = fs.getName(folder):gsub("[^%w_%-]", "_")
  if name == "" or folder == "/rom" or folder:match("^/rom/") then
    return ui.fail("not a folder for a site", "invalid")
  end
  local title = (flags.title or ask("Name of the site", "My site")):gsub('[%c\\<>"&?]', ""):sub(1, 40)
  local domain = flags.domain or ask("Domain (blank for none)", "")
  domain = domain ~= "" and domain:lower() or nil
  local entry = { name = name, template = template, domain = domain }

  local index = fs.combine(folder, "index.html")
  if fs.exists(index) then
    print("The folder has an index.html,")
    print("which would hide the new")
    print("front page.")
    if ask("Rename it to index.old", "y"):lower():sub(1, 1) == "y" then
      fs.delete(fs.combine(folder, "index.old"))
      fs.move(index, fs.combine(folder, "index.old"))
    end
  end
  local kept = copyTemplate(from, folder, { __NAME__ = name, __TITLE__ = title })
  for _, path in ipairs(kept) do print("kept " .. path) end
  local changes = {}
  if template == "status" then
    changes.hookKey = require("trunkline.hooks").key()
  end
  assert(setData(entry, changes))
  sites.folders[folder], sites.current = entry, folder
  save()
  local served = serve(folder, domain)
  ui.print("Made " .. folder, colours.lime)
  if served == false then
    print("webd already serves another")
    print("folder. Add this one to")
    print(WEBD .. " (help webd),")
    print("or give it a domain.")
  end
  development(folder, true)
  if template == "status" then print("Key for reports: " .. changes.hookKey) end
  if template ~= "blank" and template ~= "home" then print("Next: site owner <name>") end
  print("Then: webd")
elseif command == "edit" then
  local folder = current()
  if not folder then return end
  local file = argv[2]
  if not file then
    print("Files in " .. folder .. ":")
    for _, name in ipairs(fs.list(folder)) do
      if name:sub(1, 1) ~= "." then print(" " .. name .. (fs.isDir(fs.combine(folder, name)) and "/" or "")) end
    end
    file = ask("Edit which", "index.lhtml")
    if not fs.exists(fs.combine(folder, file)) and fs.exists(fs.combine(folder, "_list.lhtml")) then
      file = "_list.lhtml"
    end
  end
  if not fs.exists(fs.combine(folder, ".dev")) then development(folder, true) end
  shell.run("edit", "/" .. fs.combine(folder, file))
elseif command == "check" or command == "publish" then
  local folder, entry = current()
  if not folder then return end
  local problems, count = require("trunkline.lhtml").check(folder)
  for _, problem in ipairs(problems) do ui.print(problem, colours.red) end
  if #problems > 0 then
    return ui.fail(#problems .. " to fix", "invalid", "Run 'site edit <file>'.")
  end
  ui.print(count .. " files are fine.", colours.lime)
  if command == "publish" then
    development(folder, false)
    if serve(folder, entry.domain) == false then
      print("Add " .. folder .. " to " .. WEBD .. ".")
    end
    ui.print("Published.", colours.lime)
    print("Restart webd to serve it:")
    print(" service enable webd")
    print(" service restart webd")
  end
elseif command == "dev" then
  local folder = current()
  if not folder then return end
  development(folder, argv[2] ~= "off")
  if argv[2] == "off" then print("Development mode is off.") end
elseif command == "owner" then
  local folder, entry = current()
  if not folder then return end
  local app = require("trunkline.app").new({ name = entry.name })
  local name = (argv[2] or ask("Owner's name", "owner")):lower()
  if not app.users:exists(name) then
    write("New password: ")
    local password = read("*")
    local ok, code, message = app.users:register(name, password)
    if not ok then return ui.fail(message, code) end
  end
  app:setRole(name, "owner")
  ui.print(name .. " is an owner.", colours.lime)
  print("Sign in at /signin.")
elseif command == "use" then
  local folder = argv[2] and ("/" .. fs.combine(argv[2]))
  if not folder or not fs.isDir(folder) then return ui.fail("no such folder", "not_found") end
  sites.current = folder
  sites.folders[folder] = sites.folders[folder] or { name = fs.getName(folder) }
  save()
  print("Working on " .. folder)
elseif command == "hooks" then
  local hooks = require("trunkline.hooks")
  if not argv[2] then
    print("Events go to:")
    for _, subscriber in ipairs(hooks.subscribers()) do print(" " .. subscriber.url) end
    return
  end
  if argv[3] == "off" then
    hooks.unsubscribe(argv[2])
    print("Removed.")
    return
  end
  local ok, code, message = hooks.subscribe(argv[2], argv[3])
  if not ok then return ui.fail(message, code) end
  print("Events will be sent there.")
else
  usage()
end
