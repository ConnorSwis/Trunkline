-- Trunkline: sharing programs, site templates and themes between computers (docs/SHARING.md). A publisher keeps
-- packages in <site>/.pkg and webd serves them under /.trunkline/pkg/ over https; each download comes with a
-- statement signed by the site. An installer checks that statement and the hash of every file. A package may
-- name its program (command, when it is not the package's name), one netsetup choice (role) and one desk section (desk) for that program, see
-- trunkline.packages. Failures return nil, code, message.
local http = require("trunkline.http")
local store = require("trunkline.store")
local json = require("trunkline.json")
local packages = require("trunkline.packages")

local pkg = {}

pkg.FOLDER = ".pkg"
pkg.PREFIX = "/.trunkline/pkg/"
pkg.RECORD = packages.RECORD
pkg.MAX_FILES, pkg.MAX_FILE, pkg.MAX_TOTAL = 32, 65536, 262144
pkg.MAX_MANIFEST, pkg.MAX_PACKAGES = 16384, 32
pkg.TYPES = { program = true, template = true, theme = true }

local function crypto() return _G.trunkline.crypto end

function pkg.hash(data)
  return crypto().toHex(crypto().sha256(data))
end

function pkg.validName(name)
  return type(name) == "string" and #name <= 32 and name:match("^[a-z0-9][a-z0-9%-]*$") ~= nil
    and name ~= "bin" and name ~= "index" and name ~= "templates" and name ~= "themes"
end

function pkg.validVersion(version)
  return type(version) == "string" and #version <= 16 and version:match("^%d[%w%.%-]*$") ~= nil
end

--- A relative file name which cannot leave its folder or name a hidden file.
function pkg.validPath(path)
  if type(path) ~= "string" or #path > 128 or path:sub(1, 1) == "/" or path:sub(-1) == "/"
      or path:find("//", 1, true) then return false end
  local parts = 0
  for segment in path:gmatch("[^/]+") do
    parts = parts + 1
    if not segment:match("^[%w_][%w_%-%.]*$") or segment:sub(-1) == "." or #segment > 64 then return false end
  end
  return parts >= 1 and parts <= 4
end

--- -1, 0 or 1: numbers separated by dots, compared one by one.
function pkg.compare(a, b)
  local function numbers(text)
    local out = {}
    for n in tostring(text):gmatch("%d+") do out[#out + 1] = tonumber(n) end
    return out
  end
  local x, y = numbers(a), numbers(b)
  for i = 1, math.max(#x, #y) do
    local p, q = x[i] or 0, y[i] or 0
    if p ~= q then return p < q and -1 or 1 end
  end
  return 0
end

local function text(value, max)
  if type(value) ~= "string" then return "" end
  return (value:gsub("[%z\1-\31\127]", " "):sub(1, max))
end

--- A manifest as received or built, checked field by field.
function pkg.check(manifest)
  local function bad(message) return nil, "invalid", message end
  if type(manifest) ~= "table" then return bad("not a package description") end
  if not pkg.validName(manifest.name) then return bad("bad package name") end
  if not pkg.validVersion(manifest.version) then return bad("bad version number") end
  if not pkg.TYPES[manifest.type] then return bad("bad package type") end
  if type(manifest.files) ~= "table" or #manifest.files < 1 or #manifest.files > pkg.MAX_FILES then
    return bad("a package has 1 to " .. pkg.MAX_FILES .. " files")
  end
  local out = { name = manifest.name, version = manifest.version, type = manifest.type,
    title = text(manifest.title, 60), about = text(manifest.about, 200), author = text(manifest.author, 60),
    files = {} }
  local seen, total = {}, 0
  for i, file in ipairs(manifest.files) do
    if type(file) ~= "table" or not pkg.validPath(file.path) or seen[file.path:lower()] then
      return bad("bad or repeated file name")
    end
    if type(file.size) ~= "number" or file.size < 0 or file.size > pkg.MAX_FILE then
      return bad(file.path .. " is too large")
    end
    if type(file.sha256) ~= "string" or #file.sha256 ~= 64 or not file.sha256:match("^%x+$") then
      return bad("bad hash for " .. file.path)
    end
    seen[file.path:lower()] = true
    total = total + file.size
    out.files[i] = { path = file.path, size = file.size, sha256 = file.sha256:lower() }
  end
  if total > pkg.MAX_TOTAL then return bad("the package is too large") end
  if manifest.command ~= nil or manifest.role ~= nil or manifest.desk ~= nil then
    if manifest.type ~= "program" then return bad("only a program may name a command, choice or desk section") end
    local command = manifest.command
    if command ~= nil then
      if not pkg.validName(command) or not seen[command .. ".lua"] then return bad("bad command name") end
      out.command = command
    end
    if manifest.role ~= nil then
      out.role = packages.packageRole(manifest.role)
      if not out.role then return bad("bad netsetup choice") end
    end
    if manifest.desk ~= nil then
      out.desk = packages.packageDesk(manifest.desk)
      if not out.desk then return bad("bad desk section") end
    end
  end
  return out
end

---------------------------------------------------------------------------- publishing
local function walk(dir, prefix, out, depth)
  for _, name in ipairs(fs.list(dir)) do
    local path, relative = fs.combine(dir, name), prefix .. name
    if name:sub(1, 1) ~= "." and not name:match("%.new$") and not name:match("%.old$") then
      if fs.isDir(path) then
        if depth < 4 then walk(path, relative .. "/", out, depth + 1) end
      elseif relative ~= "package.cfg" then
        out[#out + 1] = { path = relative, from = path }
      end
    end
  end
end

--- The files of a folder, or of one program file.
function pkg.sources(source)
  local out = {}
  if fs.isDir(source) then
    walk(source, "", out, 1)
  elseif fs.exists(source) then
    out[1] = { path = fs.getName(source), from = source }
  end
  table.sort(out, function(a, b) return a.path < b.path end)
  return out
end

--- Put a package into <root>/.pkg/<name>. info: name, version, type, title, about, author.
function pkg.publish(root, source, info)
  local files = pkg.sources(source)
  if #files == 0 then return nil, "not_found", "nothing to publish in " .. source end
  local manifest = { name = info.name, version = info.version, type = info.type or "program", title = info.title,
    about = info.about, author = info.author, command = info.command, role = info.role, desk = info.desk,
    files = {} }
  local data = {}
  for i, file in ipairs(files) do
    if i > pkg.MAX_FILES then return nil, "limit", "at most " .. pkg.MAX_FILES .. " files" end
    local contents, code, message = store.read(file.from)
    if not contents then return nil, code, message end
    data[i] = contents
    manifest.files[i] = { path = file.path, size = #contents, sha256 = pkg.hash(contents) }
  end
  local checked, code, message = pkg.check(manifest)
  if not checked then return nil, code, message end
  local folder = fs.combine(root, pkg.FOLDER)
  local target = fs.combine(folder, checked.name)
  local old = pkg.published(root, checked.name)
  if old and old.version == checked.version then
    local same = #old.files == #checked.files
    for i, file in ipairs(checked.files) do
      same = same and old.files[i] ~= nil and old.files[i].path == file.path and old.files[i].sha256 == file.sha256
    end
    if not same then
      return nil, "exists", "version " .. checked.version .. " is already out with other files; give it a new number"
    end
  end
  if not old and fs.isDir(folder) and #fs.list(folder) >= pkg.MAX_PACKAGES then
    return nil, "limit", "at most " .. pkg.MAX_PACKAGES .. " packages"
  end
  local encoded
  encoded, code, message = json.encode(checked)
  if not encoded then return nil, code, message end
  if #encoded > pkg.MAX_MANIFEST then return nil, "limit", "the description is too long" end
  local temp = fs.combine(folder, "." .. checked.name .. ".new")
  fs.delete(temp)
  for i, file in ipairs(checked.files) do
    local ok
    ok, code, message = store.writeAtomic(fs.combine(temp, "files/" .. file.path), data[i])
    if not ok then
      fs.delete(temp)
      return nil, code, message
    end
  end
  local ok
  ok, code, message = store.writeAtomic(fs.combine(temp, "manifest"), encoded)
  if not ok then
    fs.delete(temp)
    return nil, code, message
  end
  fs.delete(target)
  fs.move(temp, target)
  return checked
end

function pkg.unpublish(root, name)
  if not pkg.validName(name) then return nil, "invalid", "bad package name" end
  local target = fs.combine(root, pkg.FOLDER .. "/" .. name)
  if not fs.isDir(target) then return nil, "not_found", "not published here" end
  fs.delete(target)
  return true
end

--- The manifest of a published package and its exact bytes.
function pkg.published(root, name)
  if not pkg.validName(name) then return nil, "invalid", "bad package name" end
  local data = store.read(fs.combine(root, pkg.FOLDER .. "/" .. name .. "/manifest"))
  local manifest = data and json.decode(data, pkg.MAX_MANIFEST)
  if not manifest or not pkg.check(manifest) then return nil, "not_found", "not published here" end
  return manifest, data
end

function pkg.list(root)
  local out, folder = {}, fs.combine(root, pkg.FOLDER)
  if not fs.isDir(folder) then return out end
  for _, name in ipairs(fs.list(folder)) do
    local manifest = pkg.validName(name) and pkg.published(root, name)
    if manifest and #out < pkg.MAX_PACKAGES then
      out[#out + 1] = { name = manifest.name, version = manifest.version, type = manifest.type,
        title = manifest.title, author = manifest.author }
    end
  end
  return out
end

local function answer(status, body, kind)
  return { status = status, headers = { ["Content-Type"] = kind or "text/plain; charset=utf-8" }, body = body }
end

--- What webd answers under /.trunkline/pkg/. certName: the certificate of the secure port.
function pkg.serve(root, request, certName)
  if not request.secure then return answer(404, "Packages are only given over https.\n") end
  if request.method ~= "GET" and request.method ~= "HEAD" then return answer(405, "Only GET.\n") end
  local rest = request.path:sub(#pkg.PREFIX + 1)
  if rest == "index" then
    return answer(200, textutils.serialiseJSON({ packages = json.array(pkg.list(root)) },
      { unicode_strings = true }), "application/json")
  end
  local name, what = rest:match("^([a-z0-9%-]+)/(.+)$")
  local manifest, data
  if name then manifest, data = pkg.published(root, name) end
  if not manifest then return answer(404, "No such package.\n") end
  if what == "manifest" then return answer(200, data, "application/json") end
  if what == "signed" then
    local secure = require("trunkline.secure")
    local cert = certName and secure.loadCert(certName)
    local token = cert and secure.sign(cert, "pkg", { iss = request.host, name = name, version = manifest.version,
      sha256 = pkg.hash(data) }, 600)
    if not token then return answer(503, "This server cannot sign right now.\n") end
    return answer(200, token)
  end
  local path = what:match("^files/(.+)$")
  -- Only a file the manifest names is ever read.
  for _, file in ipairs(manifest.files) do
    if file.path == path then
      local contents = store.read(fs.combine(root, pkg.FOLDER .. "/" .. name .. "/files/" .. file.path))
      if contents then return answer(200, contents, "application/octet-stream") end
    end
  end
  return answer(404, "No such file.\n")
end

---------------------------------------------------------------------------- installing
--- "host/name" in two parts, or nil.
function pkg.address(spec)
  local host, name = tostring(spec or ""):lower():match("^([a-z0-9%-%.]+)/([a-z0-9%-]+)$")
  if not host or not host:find(".", 1, true) or not pkg.validName(name) then
    return nil, "invalid", "write it as host/name, like shop.craft/till"
  end
  return host, name
end

local function get(host, path, max)
  local response, code, message = http.request({ url = "https://" .. host .. pkg.PREFIX .. path,
    redirects = 0, timeout = 20, maxBytes = max })
  if not response then return nil, code, message end
  if response.status ~= 200 then return nil, "not_found", host .. " has no " .. path end
  return response.body
end

--- The packages a host offers.
function pkg.browse(host)
  local body, code, message = get(host, "index", pkg.MAX_MANIFEST)
  if not body then return nil, code, message end
  local reply = json.decode(body, pkg.MAX_MANIFEST)
  if not reply or type(reply.packages) ~= "table" then return nil, "invalid", "unreadable list" end
  local out = {}
  for _, entry in ipairs(reply.packages) do
    if type(entry) == "table" and pkg.validName(entry.name) and pkg.validVersion(entry.version)
        and #out < pkg.MAX_PACKAGES then
      out[#out + 1] = { name = entry.name, version = entry.version, type = text(entry.type, 8),
        title = text(entry.title, 60), author = text(entry.author, 60) }
    end
  end
  return out
end

--- The checked manifest of host/name, proved to come from the owner of host. The second result is its hash.
function pkg.fetch(host, name)
  local token, code, message = get(host, name .. "/signed", 8192)
  if not token then return nil, code, message end
  local data
  data, code, message = get(host, name .. "/manifest", pkg.MAX_MANIFEST)
  if not data then return nil, code, message end
  local payload, issuer
  payload, issuer, message = require("trunkline.secure").verifySigned((token:gsub("%s+$", "")), "pkg")
  if not payload then return nil, issuer, "the signature is not good: " .. tostring(message) end
  local hash = pkg.hash(data)
  if issuer ~= host or payload.name ~= name or payload.sha256 ~= hash then
    return nil, "untrusted", "the signature does not match what " .. host .. " sent"
  end
  local decoded = json.decode(data, pkg.MAX_MANIFEST)
  local manifest
  manifest, code, message = pkg.check(decoded)
  if not manifest then return nil, code, message end
  if manifest.name ~= name or manifest.version ~= payload.version then
    return nil, "untrusted", "the signature is for another version"
  end
  return manifest, hash
end

--- Every file of a manifest. One wrong byte refuses the whole package.
function pkg.download(host, manifest)
  local out = {}
  for i, file in ipairs(manifest.files) do
    local path = file.path:gsub("[^%w_%-%./]", "")
    local body, code, message = get(host, manifest.name .. "/files/" .. path, pkg.MAX_FILE)
    if not body then return nil, code, message end
    if #body ~= file.size or pkg.hash(body) ~= file.sha256 then
      return nil, "untrusted", file.path .. " is not the file that was signed"
    end
    out[i] = body
  end
  return out
end

---------------------------------------------------------------------------- what is installed
function pkg.record()
  local value = store.readTable(pkg.RECORD, {})
  if not value then return nil, "invalid", pkg.RECORD .. " is damaged" end
  value.installed = type(value.installed) == "table" and value.installed or {}
  return value
end

local function save(record) return store.writeTable(pkg.RECORD, record) end

function pkg.folder(manifest)
  if manifest.type == "template" then return "/pkg/templates/" .. manifest.name end
  if manifest.type == "theme" then return "/pkg/themes/" .. manifest.name end
  return "/pkg/" .. manifest.name
end

local function fileHash(path)
  local data = store.read(path)
  return data and pkg.hash(data)
end

--- What installing would do: per file {path, dest, data, state = "new"|"same"|"update"|"conflict"}. A conflict
-- is a file on this computer which differs from what was installed there.
function pkg.plan(manifest, contents)
  local record, code, message = pkg.record()
  if not record then return nil, code, message end
  local old = record.installed[manifest.name]
  local known = {}
  for _, file in ipairs(old and old.files or {}) do known[file.dest] = file.sha256 end
  local folder, out = pkg.folder(manifest), {}
  local function entry(dest, data, path)
    local here = fs.exists(dest) and (fs.isDir(dest) and "folder" or fileHash(dest))
    local state = "new"
    if here then
      if here == pkg.hash(data) then state = "same"
      elseif here == known[dest] then state = "update"
      else state = "conflict" end
    end
    out[#out + 1] = { path = path, dest = dest, data = data, state = state }
  end
  for i, file in ipairs(manifest.files) do entry("/" .. fs.combine(folder, file.path), contents[i], file.path) end
  if manifest.type == "program" then
    local command = manifest.command or manifest.name
    for _, file in ipairs(manifest.files) do
      if file.path == command .. ".lua" then
        entry("/pkg/bin/" .. command .. ".lua", "-- Added by pkg: starts " .. command .. ".\n"
          .. "shell.execute(\"" .. folder .. "/" .. file.path .. "\", ...)\n", "bin")
      end
    end
  end
  return out, old
end

--- Write a plan. keep(entry) says whether to keep a changed file: the new one then goes beside it as .new.
-- A replaced changed file is left as .old.
function pkg.apply(host, manifest, hash, plan, keep)
  local record, code, message = pkg.record()
  if not record then return nil, code, message end
  local files, kept, listed = {}, {}, {}
  for _, entry in ipairs(plan) do
    local target = entry.dest
    if fs.isDir(target) then return nil, "exists", target .. " is a folder" end
    if entry.state == "conflict" then
      if keep(entry) then
        target = entry.dest .. ".new"
        kept[#kept + 1] = entry.dest
      else
        fs.delete(entry.dest .. ".old")
        fs.copy(entry.dest, entry.dest .. ".old")
      end
    end
    if entry.state ~= "same" then
      local ok
      ok, code, message = store.writeAtomic(target, entry.data)
      if not ok then return nil, code, message end
    end
    files[#files + 1] = { path = entry.path, dest = entry.dest, sha256 = pkg.hash(entry.data) }
    listed[entry.dest] = true
  end
  -- Files the new version no longer has go away, unless someone changed them.
  local old = record.installed[manifest.name]
  for _, file in ipairs(old and old.files or {}) do
    if not listed[file.dest] and fileHash(file.dest) == file.sha256 then fs.delete(file.dest) end
  end
  -- A description beside the files, so that the folder can be published again as it is.
  local about = "/" .. fs.combine(pkg.folder(manifest), "package.cfg")
  local described = old and old.cfg
  if not fs.exists(about) or described and fileHash(about) == described then
    local value = textutils.serialise({ name = manifest.name, version = manifest.version, type = manifest.type,
      title = manifest.title, about = manifest.about, command = manifest.command, role = manifest.role,
      desk = manifest.desk })
    local ok
    ok, code, message = store.writeAtomic(about, value)
    if not ok then return nil, code, message end
    described = pkg.hash(value)
  end
  record.installed[manifest.name] = { from = host, version = manifest.version, type = manifest.type,
    author = manifest.author, title = manifest.title, command = manifest.command, role = manifest.role,
    desk = manifest.desk, manifest = hash, files = files, cfg = described }
  local ok
  ok, code, message = save(record)
  if not ok then return nil, code, message end
  return kept
end

--- Files of an installed package which are no longer as installed.
function pkg.changed(name)
  local record = pkg.record()
  local entry = record and record.installed[name]
  if not entry then return nil, "not_found", name .. " is not installed" end
  local out = {}
  for _, file in ipairs(entry.files) do
    if fileHash(file.dest) ~= file.sha256 then out[#out + 1] = file.dest end
  end
  return out, entry
end

--- Delete what was installed, leaving changed files. Returns those.
function pkg.remove(name)
  local record, code, message = pkg.record()
  if not record then return nil, code, message end
  local entry = record.installed[name]
  if not entry then return nil, "not_found", name .. " is not installed" end
  local kept = {}
  local files = { table.unpack(entry.files) }
  if entry.cfg then
    local folder = pkg.folder({ name = name, type = entry.type })
    table.insert(files, 1, { dest = "/" .. fs.combine(folder, "package.cfg"), sha256 = entry.cfg })
  end
  for _, file in ipairs(files) do
    local here = fileHash(file.dest)
    if here == file.sha256 then
      fs.delete(file.dest)
      local dir = fs.getDir(file.dest)
      while #dir > 3 and dir:match("^pkg/") and fs.isDir(dir) and #fs.list(dir) == 0 do
        fs.delete(dir)
        dir = fs.getDir(dir)
      end
    elseif here then
      kept[#kept + 1] = file.dest
    end
  end
  record.installed[name] = nil
  local ok
  ok, code, message = save(record)
  if not ok then return nil, code, message end
  return kept
end

--- How many of the files of a manifest are code (.lua or .lhtml), which runs with all this computer can do.
function pkg.codeFiles(files)
  local n = 0
  for _, file in ipairs(files or {}) do
    local path = tostring(file.path):lower()
    if path:match("%.lua$") or path:match("%.lhtml$") then n = n + 1 end
  end
  return n
end

return pkg
