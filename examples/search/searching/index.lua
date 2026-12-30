-- trunkline.index: a small search index which respects robots rules: a polite crawler and pages of text kept as
-- one file for each site, written only when that site's pages change (section 9). No ready-made search engine:
-- trunkline.searchd adds one.
-- Failures return nil, code, message. Codes: denied invalid not_found expired revoked used_up full limit busy
-- rate_limited storage_full quota conflict review.
local http = require("trunkline.http")
local html = require("trunkline.html")
local store = require("trunkline.store")

local index = {}

index.AGENT = "trunkline-search"
index.DEFAULTS = { perSite = 30, maxPages = 200, maxSites = 40, maxBytes = 320000, delay = 1 }
index.MAX_PAGE, index.MAX_DEPTH, index.MAX_WORDS = 65536, 5, 900

--- A site name from what somebody typed, or nil.
function index.host(name)
  if type(name) ~= "string" then return nil end
  name = name:lower():gsub("^%a+://", ""):gsub("/.*$", ""):gsub("%.$", "")
  if #name > 100 or name:find("..", 1, true) or not name:match("^[a-z0-9%-%.]+%.[a-z0-9%-]+$") then return nil end
  return name
end

---------------------------------------------------------------------------- robots.txt
--- The rules which concern us: {rules = {{allow, path}}, delay}.
function index.robots(text)
  local groups, agents, rules = {}, nil, nil
  local lines = 0
  for line in (tostring(text or ""):sub(1, 16384) .. "\n"):gmatch("([^\n]*)\n") do
    lines = lines + 1
    if lines > 400 then break end
    line = line:gsub("#.*", "")
    local key, value = line:match("^%s*([%a%-]+)%s*:%s*(.-)%s*$")
    key = key and key:lower()
    if key == "user-agent" then
      if not agents or rules.used then
        agents, rules = {}, { rules = {} }
        groups[#groups + 1] = { agents = agents, set = rules }
      end
      agents[#agents + 1] = value:lower()
    elseif rules and (key == "disallow" or key == "allow") then
      rules.used = true
      local _, stars = value:gsub("%*", "")
      if value ~= "" and #value <= 128 and stars <= 2 and #rules.rules < 40 then
        rules.rules[#rules.rules + 1] = { allow = key == "allow", path = value }
      end
    elseif rules and key == "crawl-delay" then
      rules.used = true
      rules.delay = tonumber(value)
    end
  end
  local anyone
  for _, group in ipairs(groups) do
    for _, agent in ipairs(group.agents) do
      if agent == index.AGENT then return group.set end
      if agent == "*" then anyone = anyone or group.set end
    end
  end
  return anyone or { rules = {} }
end

--- The longest rule which matches decides; allow wins a tie.
function index.allowed(robots, path)
  local best, allow = -1, true
  for _, rule in ipairs(robots.rules) do
    local anchored = rule.path:sub(-1) == "$"
    local body = anchored and rule.path:sub(1, -2) or rule.path
    local pattern = "^" .. body:gsub("[%^%$%(%)%%%.%[%]%+%-%?]", "%%%0"):gsub("%*", ".-") .. (anchored and "$" or "")
    if path:find(pattern) and (#rule.path > best or (#rule.path == best and rule.allow)) then
      best, allow = #rule.path, rule.allow
    end
  end
  return allow
end

---------------------------------------------------------------------------- crawling
local skipped = { script = true, style = true, template = true, title = true, textarea = true }

local function read(document)
  local title, texts, links = "", {}, {}
  local function walk(node, depth)
    if depth > 64 then return end
    if node.tag == "#text" then
      texts[#texts + 1] = node.text
      return
    end
    if node.tag == "title" then
      title = node.children[1] and node.children[1].text or ""
      return
    end
    if skipped[node.tag] then return end
    if node.tag == "a" and node.attr.href and #links < 100 then links[#links + 1] = node.attr.href end
    for _, child in ipairs(node.children) do walk(child, depth + 1) end
  end
  walk(document, 0)
  return title, table.concat(texts, " "), links
end

local function clean(text, max)
  return (text:gsub("[%z\1-\32\127]+", " "):match("^%s*(.-)%s*$"):sub(1, max))
end

local function wordList(text)
  local seen, out, size = {}, {}, 0
  for word in text:lower():gmatch("[%w]+") do
    if #word >= 2 and #word <= 24 and not seen[word] then
      if size + #word + 1 > index.MAX_WORDS then break end
      seen[word] = true
      out[#out + 1] = word
      size = size + #word + 1
    end
  end
  return " " .. table.concat(out, " ") .. " "
end

--- What the index keeps of one page, and its links.
function index.page(url, body, kind)
  kind = kind or "text/html"
  local title, text, links = "", body, {}
  if kind == "text/html" then
    if body:lower():find("<meta[^>]-robots[^>]-noindex") then
      local _, _, found = read(html.parse(body))
      return nil, found
    end
    title, text, links = read(html.parse(body))
  end
  local plain = clean(text, 8000)
  return { url = url, title = clean(title, 60), snippet = plain:sub(1, 120),
    words = wordList(title .. " " .. url:gsub("^%a+://", "") .. " " .. plain) }, links
end

local function fetch(url)
  return http.request({ url = url, redirects = 0, timeout = 10, maxBytes = index.MAX_PAGE,
    headers = { ["User-Agent"] = index.AGENT } })
end

--- The pages of one site, or nil and why it was left alone. options: perSite, delay, fetch, sleep.
function index.crawlPages(host, options)
  local get, wait = options.fetch or fetch, options.sleep or sleep
  local base = "https://" .. host
  local response, code, message = get(base .. "/robots.txt")
  -- A padlock which cannot be trusted is not worked around.
  if not response and (code == "refused" or code == "timeout" or code == "closed") then
    base = "http://" .. host
    response, code, message = get(base .. "/robots.txt")
  end
  if not response then return nil, code, message end
  if response.status == 429 or response.status >= 500 then return nil, "refused", "the site asks us to wait" end
  local robots = index.robots(response.status == 200 and response.body or "")
  local delay = math.max(options.delay or 1, math.min(30, tonumber(robots.delay) or 0))
  local queue, head = { { base .. "/", 0 } }, 1
  local seen, texts, pages = { [base .. "/"] = true }, {}, {}
  local requests, limitPages = 0, options.perSite or 30
  local function follow(from, href, depth)
    if depth > index.MAX_DEPTH or #queue >= 200 or #href > 200 then return end
    local url = http.resolveUrl(from, href)
    if not url then return end
    url = url:gsub("#.*$", "")
    if url:sub(1, #base + 1) ~= base .. "/" or #url > 200 or url:find("/.trunkline", 1, true) or seen[url] then return end
    seen[url] = true
    queue[#queue + 1] = { url, depth }
  end
  while head <= #queue and #pages < limitPages and requests < limitPages * 2 do
    local url, depth = queue[head][1], queue[head][2]
    head = head + 1
    if index.allowed(robots, url:sub(#base + 1)) then
      wait(delay)
      requests = requests + 1
      local page = get(url)
      if page and page.status == 429 then break end
      if page and page.status >= 300 and page.status < 400 and page.headers["location"] then
        follow(url, page.headers["location"], depth + 1)
      elseif page and page.status == 200 then
        local kind = (page.headers["content-type"] or "text/html"):lower():match("^%s*([^;%s]*)")
        if kind == "text/html" or kind == "text/plain" then
          local entry, links = index.page(url, page.body, kind)
          if entry and not texts[entry.title .. entry.words] then
            texts[entry.title .. entry.words] = true
            pages[#pages + 1] = entry
          end
          for _, href in ipairs(links) do follow(url, href, depth + 1) end
        end
      end
    end
  end
  return pages
end

---------------------------------------------------------------------------- what is kept
local function cost(page) return #page.url + #page.title + #page.snippet + #page.words + 60 end

--- The first of pages which fit beside the other sites, within maxPages and maxBytes.
function index.fit(sites, host, pages, maxPages, maxBytes)
  local count, bytes = 0, 0
  for name, site in pairs(sites) do
    if name ~= host then
      for _, page in ipairs(site.pages) do count, bytes = count + 1, bytes + cost(page) end
    end
  end
  local kept = {}
  for _, page in ipairs(pages) do
    bytes = bytes + cost(page)
    if count + #kept >= maxPages or bytes > maxBytes then break end
    kept[#kept + 1] = page
  end
  return kept
end

--- {[host] = {pages, at}} of the files in dir. A file which cannot be read is left out, so the site is read again.
function index.load(dir)
  local sites = {}
  if not fs.isDir(dir) then return sites end
  local names = {}
  for _, file in ipairs(fs.list(dir)) do
    -- A crash between two renames leaves only the hidden copy, which store.read brings back.
    local name = file:match("^%.(.+)%.bak$") or file
    if index.host(name) == name then names[name] = true end
  end
  for name in pairs(names) do
    local path = fs.combine(dir, name)
    local text = store.read(path)
    local value = text and textutils.unserialise(text)
    if type(value) == "table" and type(value.pages) == "table" then
      sites[name] = { pages = value.pages, at = fs.attributes(path).modified }
    end
  end
  return sites
end

--- Keep a site's pages. Nothing is written when the file already says the same.
function index.writeSite(dir, host, pages)
  if index.host(host) ~= host then return nil, "invalid", "not a site name" end
  local path = fs.combine(dir, host)
  local text = textutils.serialise({ v = 1, pages = pages }, { compact = true, allow_repetitions = true })
  if fs.exists(path) and store.read(path) == text then return true end
  local ok, code, message = store.writeAtomic(path, text)
  if not ok then return nil, code, message end
  return true
end

function index.removeSite(dir, host)
  if index.host(host) ~= host then return nil, "invalid", "not a site name" end
  local path = fs.combine(dir, host)
  fs.delete(path)
  fs.delete(fs.combine(dir, "." .. host .. ".bak"))
  return true
end

--- Every page of sites ({[host] = {pages}}) holding all the words, best first: {page, score}.
function index.searchSites(sites, query)
  local terms = {}
  for word in tostring(query or ""):sub(1, 100):lower():gmatch("[%w]+") do
    if #word >= 2 and #terms < 5 then terms[#terms + 1] = word:sub(1, 24) end
  end
  if #terms == 0 then return {} end
  local out = {}
  for _, site in pairs(sites) do
    for _, page in ipairs(site.pages) do
      local score, title = 0, page.title:lower()
      for _, term in ipairs(terms) do
        local points = 0
        if page.words:find(" " .. term .. " ", 1, true) then points = 3
        elseif page.words:find(" " .. term, 1, true) then points = 1 end
        if title:find(term, 1, true) then points = points + 10 end
        if points == 0 then
          score = 0
          break
        end
        score = score + points
      end
      if score > 0 then out[#out + 1] = { page = page, score = score } end
    end
  end
  table.sort(out, function(a, b)
    if a.score ~= b.score then return a.score > b.score end
    return a.page.url < b.page.url
  end)
  return out
end

---------------------------------------------------------------------------- an index of one's own
local Index = {}
Index.__index = Index

--- An index kept in dir. options: perSite (30), maxPages (200), maxSites (40), maxBytes (320000), delay.
function index.open(dir, options)
  if type(dir) ~= "string" or dir == "" then return nil, "invalid", "a folder" end
  local made = pcall(fs.makeDir, dir)
  if not made then return nil, "storage_full", "cannot make " .. dir end
  local settings = {}
  for key, value in pairs(index.DEFAULTS) do settings[key] = (options or {})[key] or value end
  settings.fetch, settings.sleep = (options or {}).fetch, (options or {}).sleep
  return setmetatable({ dir = dir, options = settings, held = index.load(dir) }, Index)
end

--- The sites held, by name: {host, pages (how many), at}.
function Index:sites()
  local out = {}
  for host, site in pairs(self.held) do out[#out + 1] = { host = host, pages = #site.pages, at = site.at } end
  table.sort(out, function(a, b) return a.host < b.host end)
  return out
end

--- Replace the pages of one site. Returns how many fit.
function Index:putSite(host, pages)
  host = index.host(host)
  if not host then return nil, "invalid", "not a site name" end
  if not self.held[host] and #self:sites() >= self.options.maxSites then return nil, "limit", "too many sites" end
  local kept = index.fit(self.held, host, pages, self.options.maxPages, self.options.maxBytes)
  local ok, code, message = index.writeSite(self.dir, host, kept)
  if not ok then return nil, code, message end
  self.held[host] = { pages = kept, at = os.epoch("utc") }
  return #kept
end

function Index:remove(host)
  host = index.host(host)
  if not host or not self.held[host] then return nil, "not_found", "no such site" end
  self.held[host] = nil
  return index.removeSite(self.dir, host)
end

--- Read a site and keep what was found. url: a site name or its address. Returns how many pages are kept.
function Index:crawl(url, options)
  local host = index.host(url)
  if not host then return nil, "invalid", "not a site name" end
  local settings = {}
  for key, value in pairs(self.options) do settings[key] = value end
  for key, value in pairs(options or {}) do settings[key] = value end
  local pages, code, message = index.crawlPages(host, settings)
  if not pages then return nil, code, message end
  return self:putSite(host, pages)
end

--- Add or replace one page: {url, title, snippet, words}, or {url, body, kind} to have it read.
function Index:put(page)
  if type(page) ~= "table" or type(page.url) ~= "string" or #page.url > 200 then return nil, "invalid", "a page" end
  local host = index.host(page.url)
  if not host then return nil, "invalid", "the page needs a full address" end
  if type(page.body) == "string" then
    page = index.page(page.url, page.body:sub(1, index.MAX_PAGE), page.kind)
    if not page then return nil, "denied", "the page asks not to be listed" end
  elseif type(page.title) ~= "string" or type(page.snippet) ~= "string" or type(page.words) ~= "string" then
    return nil, "invalid", "a page has a title, a snippet and words"
  end
  local pages, found = {}, false
  for _, each in ipairs(self.held[host] and self.held[host].pages or {}) do
    if each.url == page.url then
      pages[#pages + 1], found = page, true
    else
      pages[#pages + 1] = each
    end
  end
  if not found then
    if #pages >= self.options.perSite then return nil, "limit", "this site has all its pages" end
    pages[#pages + 1] = page
  end
  local kept, code, message = self:putSite(host, pages)
  if not kept then return nil, code, message end
  if kept < #pages then return nil, "full", "the index is full" end
  return true
end

--- Matches, best first: {page, score}. options: limit.
function Index:search(query, options)
  local found = index.searchSites(self.held, query)
  local most = options and tonumber(options.limit)
  while most and #found > math.max(0, most) do table.remove(found) end
  return found
end

return index
