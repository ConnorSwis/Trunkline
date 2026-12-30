-- Trunkline: what the browser keeps between runs: bookmarks, history and lasting cookies.
local store = require("trunkline.store")

local data = {}

data.DIR = "/.trunkline/browser"
data.MAX_HISTORY = 100
data.MAX_BOOKMARKS = 100

local function path(name) return data.DIR .. "/" .. name end

-- A damaged file must not stop the browser from starting.
local function load(name)
  local value = store.readTable(path(name), {})
  return value or {}
end

local function entries(name)
  local out = {}
  for _, entry in ipairs(load(name)) do
    if type(entry) == "table" and type(entry.url) == "string" then
      out[#out + 1] = { url = entry.url, title = type(entry.title) == "string" and entry.title or "" }
    end
  end
  return out
end

local function save(name, value)
  return store.writeAtomic(path(name), textutils.serialise(value, { compact = true }))
end

--- Oldest first.
function data.history() return entries("history") end

function data.visit(url, title)
  local list = data.history()
  if list[#list] and list[#list].url == url then table.remove(list) end
  list[#list + 1] = { url = url:sub(1, 512), title = (title or ""):sub(1, 80) }
  while #list > data.MAX_HISTORY do table.remove(list, 1) end
  return save("history", list)
end

function data.clearHistory() return save("history", {}) end

function data.bookmarks() return entries("bookmarks") end

function data.addBookmark(url, title)
  local list = data.bookmarks()
  for _, entry in ipairs(list) do
    if entry.url == url then return nil, "exists", "already bookmarked" end
  end
  if #list >= data.MAX_BOOKMARKS then return nil, "limit", "too many bookmarks" end
  list[#list + 1] = { url = url:sub(1, 512), title = (title or ""):sub(1, 80) }
  return save("bookmarks", list)
end

function data.removeBookmark(url)
  local list = data.bookmarks()
  for i = #list, 1, -1 do
    if list[i].url == url then table.remove(list, i) end
  end
  return save("bookmarks", list)
end

--- The search engine the player picked, as the start of an address, or nil.
function data.search()
  local value = load("settings").search
  if type(value) == "string" and value:match("^https?://[%w%.%-]+$") then return value end
end

--- A host name, with http:// or https:// in front if wanted. Empty forgets it.
function data.setSearch(text)
  local address = tostring(text or ""):lower():match("^%s*(.-)%s*$"):gsub("/+$", "")
  if address == "" then
    local settings = load("settings")
    settings.search = nil
    return save("settings", settings)
  end
  if not address:match("^https?://") then address = "http://" .. address end
  if #address > 120 or not address:match("^https?://[%w%.%-]+$") then
    return nil, "invalid", "type a name such as find.craft"
  end
  local settings = load("settings")
  settings.search = address
  return save("settings", settings)
end

-- A web address: a host name, with a path if wanted, and http:// in front when nothing is.
local function address(text)
  local given = tostring(text or ""):match("^%s*(.-)%s*$")
  if given == "" then return "" end
  if not given:find("://", 1, true) then given = "http://" .. given end
  if #given > 200 or not (given:match("^https?://[%w%.%-]+$") or given:match("^https?://[%w%.%-]+/[%w%.%-_~/]*$")) then
    return nil, "invalid", "type a name such as home.craft"
  end
  return given
end
data.address = address

--- The home page the player picked, or nil.
function data.home()
  local value = load("settings").home
  if type(value) == "string" and address(value) == value then return value end
end

--- Empty forgets it.
function data.setHome(text)
  local url, code, message = address(text)
  if not url then return nil, code, message end
  local settings = load("settings")
  settings.home = url ~= "" and url or nil
  return save("settings", settings)
end

data.MAX_DISMISSED = 16

--- Whether the player said no to this suggestion of a network.
function data.dismissed(suggestion)
  for _, one in ipairs(type(load("settings").dismissed) == "table" and load("settings").dismissed or {}) do
    if one == suggestion then return true end
  end
  return false
end

--- Do not offer it again. The oldest is forgotten past 16.
function data.dismiss(suggestion)
  if data.dismissed(suggestion) then return true end
  local settings = load("settings")
  local list = type(settings.dismissed) == "table" and settings.dismissed or {}
  list[#list + 1] = tostring(suggestion):sub(1, 200)
  while #list > data.MAX_DISMISSED do table.remove(list, 1) end
  settings.dismissed = list
  return save("settings", settings)
end

function data.loadCookies(jar) jar:import(load("cookies")) end

function data.saveCookies(jar) return save("cookies", jar:export()) end

return data
