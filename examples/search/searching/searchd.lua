-- Trunkline: a small search engine (docs/SHARING.md) on trunkline.index: the list of sites, the loop which reads
-- them and the pages which answer searches. It only reads the sites on its list, and it obeys their robots.txt.
local http = require("trunkline.http")
local index = require("searching.index")
local store = require("trunkline.store")
local limit = require("trunkline.limit")
local layout = require("trunkline.layout")

local searchd = {}

searchd.CONFIG, searchd.SITES = "/etc/searchd.cfg", "/srv/searchd/sites"
searchd.AGENT = index.AGENT
searchd.DEFAULTS = { port = 80, perSite = 30, maxPages = 200, maxSites = 40, delay = 1, every = 3600, open = false }
searchd.MAX_PAGE, searchd.MAX_DEPTH = index.MAX_PAGE, index.MAX_DEPTH
searchd.MAX_WORDS, searchd.MAX_BYTES = index.MAX_WORDS, index.DEFAULTS.maxBytes
searchd.PER_PAGE = 8

searchd.host = index.host

function searchd.config()
  local config, code, message = store.readTable(searchd.CONFIG, {})
  if not config then return nil, code, message end
  for key, value in pairs(searchd.DEFAULTS) do
    if config[key] == nil then config[key] = value end
  end
  config.sites = type(config.sites) == "table" and config.sites or {}
  config.pending = type(config.pending) == "table" and config.pending or {}
  return config
end

function searchd.saveConfig(config) return store.writeTable(searchd.CONFIG, config) end

local function has(list, value)
  for i, each in ipairs(list) do
    if each == value then return i end
  end
end

--- Put a site on the list to crawl (or, with list "pending", to be approved).
function searchd.add(config, host, list)
  list = list or "sites"
  host = searchd.host(host)
  if not host then return nil, "invalid", "that is not a site name, like acme.craft" end
  if has(config.sites, host) then return nil, "exists", host .. " is already on the list" end
  if has(config[list], host) then return nil, "exists", host .. " is already waiting" end
  if #config[list] >= config.maxSites then return nil, "limit", "the list is full" end
  if list == "sites" and has(config.pending, host) then table.remove(config.pending, has(config.pending, host)) end
  config[list][#config[list] + 1] = host
  return host
end

function searchd.removeSite(config, host)
  local found = false
  for _, list in ipairs({ config.sites, config.pending }) do
    local i = has(list, host)
    if i then
      table.remove(list, i)
      found = true
    end
  end
  return found
end

searchd.robots, searchd.allowed, searchd.page = index.robots, index.allowed, index.page
searchd.crawl = index.crawlPages

---------------------------------------------------------------------------- the index
-- Which table of pages each site's file holds, so that only changed sites are written.
local written = setmetatable({}, { __mode = "k" })

--- {sites = {[host] = {pages = {...}, at}}}
function searchd.index()
  local state = { sites = index.load(searchd.SITES) }
  written[state] = {}
  for host, site in pairs(state.sites) do written[state][host] = site.pages end
  return state
end

--- Replace one site's pages, staying within the limits of the whole index.
function searchd.put(state, config, host, pages)
  local kept = index.fit(state.sites, host, pages, config.maxPages, searchd.MAX_BYTES)
  state.sites[host] = { pages = kept, at = os.epoch("utc") }
  return #kept
end

--- Write the sites which changed and remove those which left.
function searchd.save(state)
  written[state] = written[state] or {}
  local held = written[state]
  local gone = {}
  for host in pairs(held) do
    if not state.sites[host] then gone[#gone + 1] = host end
  end
  for _, host in ipairs(gone) do
    index.removeSite(searchd.SITES, host)
    held[host] = nil
  end
  for host, site in pairs(state.sites) do
    if held[host] ~= site.pages then
      local ok, code, message = index.writeSite(searchd.SITES, host, site.pages)
      if not ok then return nil, code, message end
      held[host] = site.pages
    end
  end
  return true
end

function searchd.search(state, query)
  return index.searchSites(state.sites, query)
end

---------------------------------------------------------------------------- the pages people see
local e = http.escapeHtml

local function form(query)
  return '<form method="get" action="/search"><input name="q" value="' .. e(query or "")
    .. '"> <input type="submit" value="Search"></form>'
end

--- Handlers for http.server. state: {index, config}; save() writes the config.
function searchd.handlers(state)
  local suggestions = limit.new(3, 60)
  local function foot(request) return layout.bottom(request.host) end
  local function home(request, response)
    local title = state.config.title or "Search"
    response:write(layout.top(title), form(), '<p><a href="/add">Add a site</a></p>', foot(request))
  end
  return {
    ["/"] = home,
    ["/robots.txt"] = function(_, response)
      response:setHeader("Content-Type", "text/plain")
      response:write("User-agent: *\nDisallow: /search\nDisallow: /add\n")
    end,
    ["/search"] = function(request, response)
      local query = (request.query.q or ""):sub(1, 100)
      if query:match("^%s*$") then return home(request, response) end
      local found = searchd.search(state.index, query)
      local pages = math.max(1, math.ceil(#found / searchd.PER_PAGE))
      local page = math.max(1, math.min(pages, math.floor(tonumber(request.query.page) or 1)))
      response:write("<title>", e(query), "</title>", form(query))
      if #found == 0 then
        response:write("<p>Nothing found. Try fewer words.</p>")
      end
      for i = (page - 1) * searchd.PER_PAGE + 1, math.min(#found, page * searchd.PER_PAGE) do
        local entry = found[i].page
        response:write('<p><a href="', e(entry.url), '">', e(entry.title ~= "" and entry.title or entry.url),
          "</a><br>", e((entry.url:gsub("^%a+://", ""))), "<br>", e(entry.snippet), "</p>")
      end
      local function link(number, label)
        return '<a href="/search?q=' .. e(http.urlencode(query)) .. "&amp;page=" .. number .. '">' .. label .. "</a> "
      end
      if pages > 1 then
        response:write("<p>", page > 1 and link(page - 1, "Back") or "", page .. "/" .. pages .. " ",
          page < pages and link(page + 1, "More") or "", "</p>")
      end
      response:write('<p><a href="/">Home</a></p>', foot(request))
    end,
    ["/add"] = function(request, response)
      ---@type string?
      local note = ""
      if request.method == "POST" then
        if not suggestions:take(tostring(request.remoteAddress)) then
          note = "Too many at once. Wait a minute."
        else
          local config = searchd.config()
          if config then
            local list = config.open and "sites" or "pending"
            local host, _, message = searchd.add(config, request.form.host, list)
            if host then
              searchd.saveConfig(config)
              state.config = config
              note = config.open and "Added. It will be read soon." or "Thanks. The owner will look at it."
            else
              note = message
            end
          end
        end
      end
      response:write(layout.top("Add a site", state.config.title or "Search"), layout.note(note ~= "" and note or nil),
        '<form method="post"><input name="host"> <input type="submit" value="Add"></form>',
        "<p>e.g. acme.craft</p><p><a href=\"/\">Home</a></p>", foot(request))
    end,
  }
end

--- The crawl loop: a round over every site, then a rest. Sites added meanwhile are read at once.
function searchd.work(state, say)
  while true do
    local config = searchd.config() or state.config
    state.config = config
    local listed = {}
    for _, host in ipairs(config.sites) do listed[host] = true end
    for host in pairs(state.index.sites) do
      if not listed[host] then
        state.index.sites[host] = nil
        searchd.save(state.index)
      end
    end
    for _, host in ipairs(config.sites) do
      local site = state.index.sites[host]
      if not site or os.epoch("utc") - (site.at or 0) >= config.every * 1000 then
        local pages, code = searchd.crawl(host, config)
        if pages then
          say(host .. ": " .. searchd.put(state.index, config, host, pages) .. " pages")
        else
          say(host .. ": left out (" .. tostring(code) .. ")")
          state.index.sites[host] = { pages = site and site.pages or {}, at = os.epoch("utc") }
        end
        searchd.save(state.index)
      end
    end
    sleep(20)
  end
end

return searchd
