-- The pastes of scripts/pastebin.py (mounted at /rom/paste, each with its name as its code) on a computer
-- with a stand-in for http.
local ROOTS = { locker = "/locker", snippets = "/snippets" }
for _, name in ipairs({ "blog", "business-site", "club", "forum", "status", "store", "payment", "dialler",
    "messages" }) do
  ROOTS[name] = "/pkg/templates/" .. name
end
local function root(name) return ROOTS[name] or "/pkg/" .. name end

local function read(path)
  local file = assert(fs.open(path, "rb"), path)
  local text = file.readAll() or ""
  file.close()
  return text
end

local function write(path, text)
  local file = assert(fs.open(path, "wb"))
  file.write(text)
  file.close()
end

local function files(folder, under, out)
  out = out or {}
  for _, name in ipairs(fs.list(fs.combine(folder, under or ""))) do
    local path = fs.combine(under or "", name)
    if fs.isDir(fs.combine(folder, path)) then
      if name ~= "tests" then files(folder, path, out) end
    else
      out[#out + 1] = path
    end
  end
  return out
end

local function clean()
  for _, path in ipairs({ "/pkg", "/locker", "/snippets" }) do fs.delete(path) end
end

local function reply(text, kind)
  return { readAll = function() return text end, close = function() end,
    getResponseHeaders = function() return { ["Content-Type"] = kind or "text/plain; charset=utf-8" } end }
end

-- Runs a paste as 'pastebin run' would; opts: answers, get(name), free, over (globals to replace).
local function run(paste, opts, ...)
  opts = opts or {}
  local out, fetched, answers = {}, {}, { table.unpack(opts.answers or {}) }
  local env = setmetatable({}, { __index = _ENV })
  local function say(text) out[#out + 1] = tostring(text) end
  env.print, env.printError, env.write = say, say, say
  env.textutils = setmetatable({ pagedPrint = say }, { __index = textutils })
  env.read = function() return table.remove(answers, 1) or "" end
  env.http = { get = function(url)
    local name = url:match("^https://pastebin%.com/raw/([^?]+)")
    fetched[#fetched + 1] = name
    if opts.get then
      local result = { opts.get(name) }
      if result[1] ~= nil then return table.unpack(result, 1, 3) end
    end
    -- Pastebin serves CR LF line ends.
    return reply((read("/rom/paste/" .. name .. ".lua"):gsub("\n", "\r\n")))
  end }
  for key, value in pairs(opts.over or {}) do env[key] = value end
  local chunk = assert(load(read("/rom/paste/" .. paste .. ".lua"), "=" .. paste, "t", env))
  chunk(...)
  return table.concat(out, "\n"), fetched
end

local function has(text, part) truthy(text:find(part, 1, true), "'" .. part .. "' in:\n" .. text) end
local function same(name)
  local source = "/rom/examples/" .. name
  local expected = files(source)
  for _, path in ipairs(expected) do
    eq(read(fs.combine(root(name), path)), read(fs.combine(source, path)), name .. "/" .. path)
  end
  eq(#files(root(name)), #expected, name .. " file count")
end

local names = {}
for _, name in ipairs(fs.list("/rom/examples")) do
  if fs.isDir("/rom/examples/" .. name) then names[#names + 1] = name end
end
-- The small folders share the paste "small".
local function shared(name) return not fs.exists("/rom/paste/" .. name .. ".lua") end

test("every bundle, run by itself, writes its folder byte for byte", function()
  eq(#names, 22, "folders")
  for _, name in ipairs(names) do
    clean()
    local out
    if shared(name) then out = run("small", nil, name) else out = run(name) end
    has(out, "Nothing was started")
    same(name)
  end
end)

test("the index lists every example", function()
  local out, fetched = run("index")
  for _, name in ipairs(names) do has(out, name .. " - ") end
  eq(#fetched, 0, "fetched")
end)

test("the index installs each example with what it needs", function()
  for _, name in ipairs(names) do
    clean()
    local out = run("index", nil, name)
    has(out, name .. " is in " .. root(name))
    same(name)
  end
  clean()
  local out, fetched = run("index", nil, "store", "members")
  eq(table.concat(fetched, " "), "members desk business small")
  for _, name in ipairs({ "members", "desk", "business", "store" }) do same(name) end
end)

test("the shared paste is fetched once and writes only what is named", function()
  eq(#fs.list("/rom/paste"), 13, "pastes")
  clean()
  local _, fetched = run("index", nil, "blog", "dialler")
  eq(table.concat(fetched, " "), "small")
  same("blog")
  same("dialler")
  eq(table.concat(fs.list("/pkg/templates"), " "), "blog dialler")
  eq(fs.exists("/locker") or fs.exists("/snippets"), false)
end)

test("the shared paste run by itself lists its names and takes them", function()
  clean()
  local out = run("small")
  for _, name in ipairs(names) do
    if shared(name) then has(out, name) end
  end
  has(run("small", nil, "blog", "nothing"), "There is no 'nothing'")
  eq(fs.exists("/pkg") or fs.exists("/locker") or fs.exists("/snippets"), false)
  run("small", nil, "locker", "snippets")
  same("locker")
  same("snippets")
  eq(fs.exists("/pkg"), false)
end)

test("a changed file is kept unless the player says otherwise", function()
  clean()
  run("index", nil, "chat")
  write("/pkg/chat/ircd.lua", "-- mine")
  fs.delete("/pkg/chat/irc.lua")
  local out = run("index", nil, "chat")
  has(out, "/pkg/chat/ircd.lua differs")
  has(out, "1 files written, 1 of yours kept")
  eq(read("/pkg/chat/ircd.lua"), "-- mine")
  eq(read("/pkg/chat/irc.lua"), read("/rom/examples/chat/irc.lua"))
  run("index", { answers = { "r" } }, "chat")
  same("chat")
  write("/pkg/chat/ircd.lua", "-- mine")
  write("/pkg/chat/irc.lua", "-- mine")
  run("index", { answers = { "a" } }, "chat")
  same("chat")
end)

test("a repeat install writes nothing", function()
  clean()
  run("index", nil, "exchange")
  local out = run("index", nil, "exchange")
  has(out, "0 files written, 0 of yours kept")
end)

test("too little room: says so and writes nothing", function()
  clean()
  local out = run("index", { over = { fs = setmetatable({ getFreeSpace = function() return 100000 end },
    { __index = fs }) } }, "business")
  has(out, "Not enough disk space")
  has(out, "100 KB free")
  eq(fs.exists("/pkg"), false)
end)

test("a write which fails is reported and the command can be run again", function()
  clean()
  local broken = setmetatable({ move = function(from, to)
    if to == "/pkg/chat/ircd.lua" then error("Out of space", 0) end
    return fs.move(from, to)
  end }, { __index = fs })
  local out = run("index", { over = { fs = broken } }, "chat")
  has(out, "Could not write /pkg/chat/ircd.lua: Out of space")
  has(out, "run the same command again")
  eq(fs.exists("/pkg/chat/ircd.lua.tkpart"), false)
  run("index", nil, "chat")
  same("chat")
end)

test("a missing paste, a captcha and a blocked site write nothing", function()
  clean()
  local out = run("index", { get = function(name)
    if name == "desk" then return false, "Not Found" end
  end }, "business")
  has(out, "Could not get desk: Not Found")
  has(out, "Nothing was written")
  out = run("index", { get = function() return reply("<html>", "text/html") end }, "chat")
  has(out, "captcha")
  out = run("index", { get = function() return false, "Domain not permitted" end }, "chat")
  has(out, "HTTP rules block pastebin.com")
  eq(fs.exists("/pkg"), false)
end)

test("http off, Trunkline missing and unknown names are said plainly", function()
  clean()
  has(run("index", { over = { http = false } }, "chat"), "http.enabled")
  has(run("index", { over = { trunkline = false } }, "chat"), "Trunkline is not installed")
  has(run("chat", { over = { trunkline = false } }), "Trunkline is not installed")
  has(run("index", nil, "chat", "nothing"), "There is no example 'nothing'")
  eq(fs.exists("/pkg"), false)
end)

test("a bundle run by itself names what else it needs", function()
  clean()
  has(run("hosting"), "needs the example 'members'")
  has(run("small", nil, "store"), "store also needs the example 'business'")
end)
