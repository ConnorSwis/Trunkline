-- pkg: share programs, site templates and themes, and install what others share.
local ui = require("trunkline.ui")

local argv, flags = ui.args({ ... }, { version = true, site = true, name = true, type = true })
local command, target = argv[1], argv[2]

local function usage()
  print("Usage: pkg <cmd>")
  print(" list <host>")
  print(" install <host>/<name>")
  print(" update [name]")
  print(" info [name]")
  print(" remove <name>")
  print("Share your own:")
  print(" publish <folder|file>")
  print(" unpublish <name>")
  print(" published")
end

if flags.help or not command or command == "help" then return usage() end

local pkg = require("trunkline.pkg")
local store = require("trunkline.store")

-- What is only about this computer needs no network.
local function offline()
  if command == "publish" or command == "unpublish" or command == "published" then return false end
  if command == "remove" or command == "info" and not tostring(target):find("/", 1, true) then return true end
  if command == "list" and not target then return true end
  if command == "update" then
    local record = pkg.record()
    for name, entry in pairs(record and record.installed or {}) do
      if not target or name == target then return false end
    end
    return true
  end
  return false
end
if not offline() and not ui.requireNetwork() then return end

local function failed(code, message)
  ui.fail(tostring(message), code, code == "invalid" and "Run 'pkg --help'."
    or code == "untrusted" and "Do not use it. Tell the publisher." or nil)
end

local function show(text) print(ui.toDisplay(tostring(text))) end

-- What a package which is offered says about itself.
local function describe(host, manifest)
  ui.print(manifest.name .. " " .. manifest.version .. " (" .. manifest.type .. ")", colours.yellow)
  show("From " .. host .. " (signed)")
  if manifest.author ~= "" then show("Author: " .. manifest.author) end
  if manifest.title ~= "" then show(manifest.title) end
  if manifest.about ~= "" then show(manifest.about) end
end

---------------------------------------------------------------------------- installing
local function install(spec, updating)
  local host, name = pkg.address(spec)
  if not host then return failed(name, "write it as host/name, like shop.craft/till") end
  local record, code, message = pkg.record()
  if not record then return failed(code, message) end
  local old = record.installed[name]
  if old and old.from ~= host then
    return failed("exists", name .. " is installed from " .. old.from .. ". Run 'pkg remove " .. name .. "' first.")
  end
  print("Asking " .. host .. " ...")
  local manifest, hash, problem = pkg.fetch(host, name)
  if not manifest then return failed(hash, problem) end
  if old and old.manifest == hash then
    print(name .. " " .. old.version .. " is up to date.")
    return
  end
  describe(host, manifest)
  if old then
    print("You have " .. old.version .. ".")
    if pkg.compare(manifest.version, old.version) < 0 then
      ui.print("Warning: older version.", colours.orange)
    elseif manifest.version == old.version then
      ui.print("Same version, new files.", colours.orange)
    end
  end
  print("Files:")
  for _, file in ipairs(manifest.files) do print((" %s (%d)"):format(file.path, file.size)) end
  -- What it adds besides its files.
  local command = manifest.command or name
  for _, file in ipairs(manifest.files) do
    if manifest.type == "program" and file.path == command .. ".lua" then
      show("Adds the command: " .. command)
    end
  end
  if manifest.role then show("Adds to netsetup: " .. manifest.role.label) end
  if manifest.desk then show("Adds to the desk: " .. manifest.desk.title) end
  local scripts = pkg.codeFiles(manifest.files)
  if scripts > 0 then
    ui.print("This package contains code (" .. scripts .. (scripts == 1 and " file)." or " files)."), colours.orange)
  end
  ui.print("Programs have full access to this computer. Install only from trusted sources.", colours.orange)
  if not flags.yes and not ui.confirm(updating and "Update" or "Install", false) then
    print("Nothing changed.")
    return
  end
  local contents
  contents, code, message = pkg.download(host, manifest)
  if not contents then return failed(code, message) end
  local plan
  plan, code, message = pkg.plan(manifest, contents)
  if not plan then return failed(code, message) end
  local kept
  kept, code, message = pkg.apply(host, manifest, hash, plan, function(entry)
    show("You changed " .. entry.dest)
    -- Without an answer the file stays as it is.
    return flags.yes or not ui.confirm("Replace it (old one kept as .old)", false)
  end)
  if not kept then return failed(code, message) end
  ui.print("Installed " .. manifest.name .. " " .. manifest.version .. ".", colours.lime)
  for _, path in ipairs(kept) do show("Kept yours: " .. path .. " (new: .new)") end
  local run = manifest.command or name
  if manifest.type == "program" and fs.exists("/pkg/bin/" .. run .. ".lua") then
    if not shell.path():find("/pkg/bin", 1, true) then shell.setPath(shell.path() .. ":/pkg/bin") end
    print("Run it: " .. run)
    local found = shell.resolveProgram(run)
    if found and found ~= "pkg/bin/" .. run .. ".lua" and shell.aliases()[run] == nil then
      print("(Another " .. run .. " is found first: run /pkg/bin/" .. run .. ")")
    end
  elseif manifest.type == "template" then
    print("Use it: site new " .. name)
  elseif manifest.type == "theme" then
    print("Use it: site theme " .. name)
  end
end

---------------------------------------------------------------------------- publishing
local function siteRoot()
  if flags.site then return "/" .. shell.resolve(flags.site) end
  local config = store.readTable("/etc/webd.cfg", {})
  if not config then return nil end
  local roots = {}
  local hosts = {}
  for host in pairs(config.sites or {}) do hosts[#hosts + 1] = host end
  table.sort(hosts)
  for _, host in ipairs(hosts) do
    local site = config.sites[host]
    roots[#roots + 1] = { host = host, root = type(site) == "string" and site or site.root or "/www",
      secure = type(site) == "table" and site.secure }
  end
  if config.default then
    local site = config.default
    roots[#roots + 1] = { host = type(site) == "table" and site.host or "default",
      root = type(site) == "string" and site or site.root or "/www", secure = type(site) == "table" and site.secure }
  end
  if #roots == 0 then return nil end
  local pick = 1
  if #roots > 1 then
    local labels = {}
    for i, each in ipairs(roots) do labels[i] = each.host end
    pick = ui.choose("Which site", labels, 1)
  end
  return "/" .. fs.combine(roots[pick].root), roots[pick]
end

local function publish()
  if not target then return usage() end
  local source = "/" .. shell.resolve(target)
  if not fs.exists(source) then return failed("not_found", "no such file or folder: " .. source) end
  local folder = fs.isDir(source)
  local configPath = folder and fs.combine(source, "package.cfg")
  local info = configPath and store.readTable(configPath, {}) or {}
  local record = pkg.record() or { installed = {} }
  record.published = record.published or {}
  local name = flags.name or info.name
    or fs.getName(source):gsub("%.lua$", ""):lower():gsub("[^a-z0-9%-]", "-")
  if not folder then info = record.published[name] or info end
  info.name = name
  if not pkg.validName(name) then
    return failed("invalid", "the name " .. name .. " has to be small letters, digits and -")
  end
  info.type = flags.type or info.type
  if not info.type then
    local kinds = { "program", "template", "theme" }
    info.type = folder and kinds[ui.choose("What is it", { "a program", "a site template", "a site theme" }, 1)]
      or "program"
  end
  info.version = flags.version or ui.ask("Version", info.version or "1.0")
  info.title = info.title or ui.ask("Short title", name)
  info.about = info.about or ui.ask("One line about it", "")
  info.author = info.author or ui.ask("Author", os.getComputerLabel() or "")
  local root, chosen = siteRoot()
  if not root then
    return failed("not_found", "no website here yet. Run 'webd init', 'cert <name>' and 'webd', or give --site.")
  end
  local manifest, code, message = pkg.publish(root, source, info)
  if not manifest then return failed(code, message) end
  if folder then store.writeTable(configPath, info) else record.published[name] = info end
  if not folder then store.writeTable(pkg.RECORD, record) end
  ui.print("Published " .. name .. " " .. manifest.version .. ".", colours.lime)
  for _, file in ipairs(manifest.files) do print(" " .. file.path) end
  if not chosen or not chosen.secure then
    print("It needs https: run")
    print("'cert <name>' and set")
    print("secure = true in webd.cfg.")
  else
    -- A site for every name is reached by the domain this computer holds.
    local host = chosen.host
    if host == "default" then
      local owned = require("trunkline.registry").owned()
      host = #owned == 1 and owned[1] or "<your domain>"
    end
    print("Others run:")
    print(" pkg install " .. host .. "/" .. name)
  end
  print("Restart webd after an update.")
end

---------------------------------------------------------------------------- commands
if command == "list" then
  if not target then
    local record = pkg.record()
    local any = false
    for name, entry in pairs(record and record.installed or {}) do
      any = true
      print(name .. " " .. entry.version .. "  " .. entry.from)
    end
    if not any then
      print("Nothing installed.")
      print("See what a host offers:")
      print(" pkg list <host>")
    end
    return
  end
  local host = target:lower()
  local list, code, message = pkg.browse(host)
  if not list then return failed(code, message) end
  if #list == 0 then print(host .. " shares nothing.") end
  for _, entry in ipairs(list) do
    ui.print(entry.name .. " " .. entry.version .. " (" .. entry.type .. ")", colours.yellow)
    if entry.title ~= "" then show(" " .. entry.title) end
  end
  if #list > 0 then print("pkg install " .. host .. "/<name>") end
elseif command == "install" then
  if not target then return usage() end
  install(target)
elseif command == "update" then
  local record, code, message = pkg.record()
  if not record then return failed(code, message) end
  local names = {}
  for name in pairs(record.installed) do
    if not target or name == target then names[#names + 1] = name end
  end
  table.sort(names)
  if #names == 0 then print("Nothing to update.") end
  for _, name in ipairs(names) do
    install(record.installed[name].from .. "/" .. name, true)
  end
elseif command == "info" then
  if not target then
    print("Run 'pkg info <name>'.")
    return
  end
  if target:find("/", 1, true) then
    local host, name = pkg.address(target)
    if not host then return failed(name, "write it as host/name, like shop.craft/till") end
    local manifest, code, problem = pkg.fetch(host, name)
    if not manifest then return failed(code, problem) end
    describe(host, manifest)
    for _, file in ipairs(manifest.files) do show((" %s (%d)"):format(file.path, file.size)) end
    return
  end
  local changed, entry, message = pkg.changed(target)
  if not changed then return failed(entry, message) end
  ui.print(target .. " " .. entry.version .. " (" .. entry.type .. ")", colours.yellow)
  show("From " .. entry.from)
  if entry.author ~= "" then show("Author: " .. entry.author) end
  for _, file in ipairs(entry.files) do show(" " .. file.dest) end
  if #changed == 0 then print("No file has changed.") end
  for _, path in ipairs(changed) do ui.print("changed: " .. path, colours.orange) end
elseif command == "remove" then
  if not target then return usage() end
  local kept, code, message = pkg.remove(target)
  if not kept then return failed(code, message) end
  print("Removed " .. target .. ".")
  for _, path in ipairs(kept) do show("Kept (you changed it): " .. path) end
elseif command == "publish" then
  publish()
elseif command == "unpublish" then
  local root = target and siteRoot()
  if not root then return usage() end
  local ok, code, message = pkg.unpublish(root, target)
  if not ok then return failed(code, message) end
  print("No longer shared.")
elseif command == "published" then
  local root = siteRoot()
  if not root then return print("No website here.") end
  local list = pkg.list(root)
  if #list == 0 then print("Nothing published.") end
  for _, entry in ipairs(list) do print(entry.name .. " " .. entry.version) end
else
  usage()
end
