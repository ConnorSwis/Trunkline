-- browser: a web browser. Pages are data: nothing in them is executed.
local ui = require("trunkline.ui")
local http = require("trunkline.http")
local html = require("trunkline.html")
local image = require("trunkline.image")
local saved = require("trunkline.browserdata")
local trust = require("trunkline.trust")

local argv, flags = ui.args({ ... }, { monitor = true, scale = true })
if flags.help then
  print("Usage: browser [url]")
  print("g      enter address")
  print("tab    next link/field")
  print("enter  follow / submit")
  print("b f    back, forward")
  print("r      reload")
  print("a      add bookmark")
  print("m h    bookmarks, history")
  print("p      padlock page")
  print("s      send to printer")
  print("arrows scroll")
  print("q      quit")
  print("--monitor <side>")
  print("--scale <0.5-5>")
  return
end
if not ui.requireNetwork() then return end

local monitor = flags.monitor
local computerTerm = term.current()
if monitor then
  if not peripheral.isPresent(monitor) or peripheral.getType(monitor) ~= "monitor" then
    ui.fail("there is no monitor on " .. monitor, "not_found", "Name a side or network name from 'peripherals'.")
    return
  end
end

local HOME = [[<title>Start</title><h1>Trunkline browser</h1>]]
local HELP = [[<p>Press <b>g</b> and type an address, such as acme.craft</p>
<p>tab selects links, enter follows them.</p>
<p>b back, f forward, r reload, q quit.</p>
<p>a bookmarks a page.</p>
<p>p explains the padlock.</p>
<p>s sends the page to a printer.</p>
<p><a href="about:bookmarks">Bookmarks</a> <a href="about:history">History</a>
<a href="about:cookies">Cookies</a> <a href="about:settings">Settings</a></p>]]

local function anchor(address, text)
  return '<a href="' .. http.escapeHtml(address) .. '">' .. http.escapeHtml(text) .. "</a>"
end

-- What the networks this computer is on suggest: a start page, a search page, a directory. Only the player
-- chooses; nothing is opened or saved without a click.
local SUGGESTED = { { "home", "home page" }, { "search", "search page" }, { "directory", "directory" } }

local function suggestions()
  local out, seen = {}, {}
  for _, info in pairs(require("trunkline.net").raw().interfaces()) do
    for _, kind in ipairs(SUGGESTED) do
      local value = type(info.suggest) == "table" and info.suggest[kind[1]]
      local url = type(value) == "string" and value ~= "" and saved.address(value)
      if url and not seen[kind[1]] and not saved.dismissed(url) then
        local chosen
        if kind[1] == "home" then chosen = saved.home()
        elseif kind[1] == "search" then chosen = saved.search()
        else
          for _, entry in ipairs(saved.bookmarks()) do chosen = chosen or (entry.url == url and url) end
        end
        if chosen ~= url then
          seen[kind[1]] = true
          out[#out + 1] = { kind = kind[1], name = kind[2], url = url }
        end
      end
    end
  end
  return out
end

local SHOWN = 5

local function homeDocument()
  local out = { HOME }
  local engine = saved.search()
  if engine then
    out[#out + 1] = '<form action="' .. engine .. '/search"><input name="q"> <input type="submit" value="Search"></form>'
  end
  local home = saved.home()
  if home then out[#out + 1] = "<p>Home page: " .. anchor(home, home) .. "</p>" end
  for _, one in ipairs(suggestions()) do
    out[#out + 1] = "<p>This network suggests the " .. one.name .. " " .. http.escapeHtml(one.url) .. " "
      .. anchor("about:use-" .. one.kind .. "?" .. http.urlencode(one.url), "Use") .. " "
      .. anchor("about:dismiss?" .. http.urlencode(one.url), "No") .. "</p>"
  end
  local marks = saved.bookmarks()
  if #marks > 0 then
    out[#out + 1] = "<h2>Bookmarks</h2>"
    for i = 1, math.min(#marks, SHOWN) do
      out[#out + 1] = "<div>" .. anchor(marks[i].url, marks[i].title ~= "" and marks[i].title or marks[i].url)
        .. "</div>"
    end
  end
  local history = saved.history()
  if #history > 0 then
    out[#out + 1] = "<h2>Recent</h2>"
    local seen, count = {}, 0
    for i = #history, 1, -1 do
      local entry = history[i]
      if count < SHOWN and not seen[entry.url] and not entry.url:match("^about:") then
        seen[entry.url], count = true, count + 1
        out[#out + 1] = "<div>" .. anchor(entry.url, entry.title ~= "" and entry.title or entry.url) .. "</div>"
      end
    end
  end
  out[#out + 1] = HELP
  return table.concat(out)
end

local jar = http.cookieJar()
saved.loadCookies(jar)

if monitor then
  local screen = peripheral.wrap(monitor)
  local scale = tonumber(flags.scale)
  if scale then screen.setTextScale(math.max(0.5, math.min(5, math.floor(scale * 2 + 0.5) / 2))) end
  print("Browsing on " .. monitor .. ".")
  print("Touch links there; type here.")
  print("q quits.")
  term.redirect(screen)
end
local history, index = {}, 0
local width, height = term.getSize()
local focus = 0          -- index into focusables
local editing = nil      -- address being typed (display bytes), or nil
local status = ""
local shiftHeld = false
local running = true

local function current() return history[index] end
-- Pages may ask to be loaded again. It stops after this many times without a key or click, and waits while
-- the browser is not on screen.
local MAX_REFRESHES = 120
local refreshTimer, refreshFor, refreshes = nil, nil, 0
local function viewHeight() return height - 2 end

local function layout(entry)
  local page
  if entry.text then
    page = html.layoutText(entry.text, width)
  else
    page = html.layout(entry.document, width, entry.images)
  end
  -- Keep what has been typed when the screen changes size.
  if entry.page then
    for i, field in ipairs(page.fields) do
      local old = entry.page.fields[i]
      if old then field.value, field.checked, field.selected = old.value, old.checked, old.selected end
    end
  end
  entry.page = page
end

local function focusables(page)
  local out = {}
  for i, link in ipairs(page.links) do
    if link.line then out[#out + 1] = { link = i, line = link.line, x = link.x } end
  end
  for i, field in ipairs(page.fields) do
    if field.line then out[#out + 1] = { field = i, line = field.line, x = field.x } end
  end
  table.sort(out, function(a, b)
    if a.line ~= b.line then return a.line < b.line end
    return a.x < b.x
  end)
  return out
end

local function focused()
  local entry = current()
  return entry and focusables(entry.page)[focus]
end

local function focusedField()
  local item = focused()
  if item and item.field then return current().page.fields[item.field], item.field end
end

local function clampScroll()
  local entry = current()
  local limit = math.max(0, #entry.page.lines - viewHeight())
  entry.scroll = math.max(0, math.min(entry.scroll, limit))
end

-- Two cells which together draw a closed padlock.
local function drawPadlock(x)
  local lock = colours.toBlit(ui.colour(colours.lime))
  local back = colours.toBlit(ui.colour(colours.blue, true))
  term.setCursorPos(x, 1)
  term.blit("\129\130", back .. back, lock .. lock)
end

-- What an https page shows beside the padlock. A business name from a trusted authority always comes with the
-- host, and it is the name which is cut when both do not fit, never the host.
local function secureAddress(entry, room)
  local parts = http.parseUrl(entry.url)
  if entry.identity then
    local host = " (" .. parts.host .. ")"
    local name = ui.toDisplay(entry.identity.name)
    if #host + 3 <= room then return ui.clip(name, room - #host) .. host end
  end
  if #parts.host > room then return parts.host:sub(-room) end
  return ui.clip(ui.toDisplay((entry.url:gsub("^https://", ""))), room)
end

local function draw()
  local entry = current()
  term.setCursorBlink(false)
  local address = editing or (entry and ui.toDisplay(entry.url) or "")
  local room = width - 4
  -- While typing the end matters; otherwise the start, which says whose page this is.
  if editing then
    if #address > room - 1 then address = address:sub(-(room - 1)) end
  elseif entry and entry.secure then
    address = "   " .. secureAddress(entry, room - 3)
  else
    address = ui.clip(address, room)
  end
  ui.row(1, "< > " .. address, colours.white, colours.blue)
  if not editing and entry and entry.secure then drawPadlock(5) end
  if entry then
    clampScroll()
    html.render(entry.page, 2, viewHeight(), entry.scroll, focused())
  end
  local item = focused()
  local line = status
  if editing then
    line = "enter: go  tab: cancel"
  elseif item and item.link then
    line = ui.toDisplay(entry.page.links[item.link].href)
  elseif line == "" and entry then
    -- The title, with the keys kept at the right. The monitor buttons take six columns there.
    local room = width - (monitor and 6 or 0)
    local hint = room >= 40 and "g:address q:quit" or "g:url q:quit"
    local title = ui.clip(entry.page.title, math.max(0, room - #hint - 1))
    line = title == "" and hint or title .. (" "):rep(room - #title - #hint) .. hint
  end
  ui.row(height, line, colours.black, colours.lightGrey)
  -- A monitor has no wheel, so it gets buttons for scrolling.
  if monitor then
    term.setCursorPos(width - 5, height)
    term.setTextColour(ui.colour(colours.white))
    term.setBackgroundColour(ui.colour(colours.blue, true))
    term.write("[^][v]")
  end
  ui.reset()
  if editing then
    term.setCursorPos(5 + #address, 1)
    term.setTextColour(colours.white)
    term.setCursorBlink(true)
  end
end

local function errorDocument(title, message, code, hint)
  return "<title>" .. title .. "</title><h2>" .. title .. "</h2><p>" .. http.escapeHtml(message) .. "</p>"
    .. (code and ("<p>Code: " .. http.escapeHtml(code) .. "</p>") or "")
    .. "<p>" .. http.escapeHtml(hint) .. "</p><p>Press r to retry, b to go back.</p>"
end

local function link(href, text)
  return '<a href="' .. http.escapeHtml(href) .. '">' .. http.escapeHtml(text) .. "</a>"
end

-- Why a page did not come on a network which wants a sign-up: one sentence with the router's page for it. nil
-- when service has nothing to do with it.
local function planDocument(url, code)
  local why, word = ui.why()
  -- Nothing bought yet has a sentence of its own below.
  if word == "closed" then why = nil end
  if code ~= "restricted" and code ~= "timeout" and not (code == "firewall" and why) then return nil end
  local portal, walled
  for _, info in pairs(require("trunkline.net").raw().interfaces()) do
    if info.restricted or why then walled, portal = true, info.portal or portal end
  end
  local parts, signup = http.parseUrl(url), portal and http.parseUrl(portal)
  if code == "timeout" and (not walled or parts and signup and parts.host == signup.host) then return nil end
  local sentence
  if why then
    sentence = why .. (portal and " See " .. link(portal, portal) .. "." or "")
  else
    sentence = "This network needs a service before you can open this site"
      .. (portal and ": sign up at " .. link(portal, portal) or "") .. "."
  end
  return "<title>Service needed</title><h2>Service needed</h2><p>" .. sentence .. "</p><p>Press r to retry, b to go back.</p>"
end

-- The padlock page of an address: what the padlock does and does not prove, and who vouches for the site.
local function securityDocument(url)
  local out = { "<title>Padlock</title>" }
  local function add(text) out[#out + 1] = text end
  local parts = not url:match("^about:") and http.parseUrl(url)
  if not parts then
    add("<h2>Padlock</h2><p>This page is part of the browser.</p>")
  elseif parts.scheme ~= "https" then
    add("<h2>No padlock</h2><p>" .. http.escapeHtml(parts.host) .. " uses HTTP. Others can read or change what"
      .. " you send.</p>")
  else
    -- Say "proved" only after seeing it proved.
    local conn, code = require("trunkline.secure").connect(parts.host, parts.port, 8)
    if not conn then
      add("<h2>No padlock</h2><p>" .. http.escapeHtml(parts.host) .. " couldn't be verified.</p><p>"
        .. http.escapeHtml((require("trunkline.diagnose").explain(code))) .. "</p>")
      url = nil
    else
      conn:close()
      add("<h2>Padlock</h2><p>" .. http.escapeHtml(parts.host) .. " verified its address. Your connection"
        .. " is encrypted.</p><p>The padlock alone can't identify the owner.</p>")
      local list = trust.inspect(parts.host, parts.port, { fresh = true })
      if not list then
        add("<p>Couldn't check the site's endorsements.</p>")
      elseif #list == 0 then
        add("<p>No authority vouches for this site.</p>")
      end
      for _, entry in ipairs(list or {}) do
        local who = http.escapeHtml(entry.authority)
        local change = "authority=" .. http.urlencode(entry.authority) .. "&url=" .. http.urlencode(url)
        if not entry.trusted then
          add("<p>" .. who .. " vouches for this site. You do not trust " .. who .. ".</p><p>"
            .. link("about:trust?" .. change, "Trust " .. entry.authority) .. "</p>")
        else
          if entry.withdrawn == false then
            add("<p><b>" .. http.escapeHtml(entry.name) .. "</b>, says " .. who .. ".</p>")
            if entry.note then add("<p>" .. http.escapeHtml(entry.note) .. "</p>") end
          elseif entry.withdrawn then
            add("<p>" .. who .. " has withdrawn its support for this site.</p>")
          else
            add("<p>Could not confirm with " .. who .. " whether this endorsement is current.</p>")
          end
        end
      end
    end
  end
  url = url or "about:home"
  local trusted = trust.authorities()
  add("<h3>You trust</h3>")
  if #trusted == 0 then add("<p>No authority yet.</p>") end
  for _, name in ipairs(trusted) do
    add("<div>" .. http.escapeHtml(name) .. " " .. link("about:untrust?authority=" .. http.urlencode(name)
      .. "&url=" .. http.urlencode(url), "[x]") .. "</div>")
  end
  if parts then add("<p>" .. link(url, "Back to the page") .. "</p>") end
  return table.concat(out)
end

-- Pages made by the browser itself. Only they may link to about: addresses.
local function aboutDocument(url)
  local name, argument = url:match("^about:([%a%-]+)%??(.*)$")
  local out = {}
  local function add(text) out[#out + 1] = text end
  if name == "security" then
    return securityDocument(http.urldecode(argument))
  elseif name == "trust" or name == "untrust" then
    local query = http.parseQuery(argument)
    if query.authority then (name == "trust" and trust.add or trust.remove)(query.authority) end
    return securityDocument(query.url or "about:home")
  elseif name == "unbookmark" then
    saved.removeBookmark(http.urldecode(argument))
    name = "bookmarks"
  elseif name == "clear-history" then
    saved.clearHistory()
    name = "history"
  elseif name == "clear-cookies" then
    jar:clear()
    saved.saveCookies(jar)
    name = "cookies"
  elseif name == "use-home" then
    saved.setHome(http.urldecode(argument))
    name = "home"
  elseif name == "use-search" then
    saved.setSearch(http.urldecode(argument))
    name = "home"
  elseif name == "use-directory" then
    local url = saved.address(http.urldecode(argument))
    if url and url ~= "" then saved.addBookmark(url, "Directory") end
    name = "home"
  elseif name == "dismiss" then
    saved.dismiss(http.urldecode(argument))
    name = "home"
  end
  if name == "bookmarks" then
    add("<title>Bookmarks</title><h1>Bookmarks</h1>")
    local list = saved.bookmarks()
    if #list == 0 then add("<p>None yet. Press a to bookmark a page.</p>") end
    for _, entry in ipairs(list) do
      add("<div>" .. link(entry.url, entry.title ~= "" and entry.title or entry.url) .. " "
        .. link("about:unbookmark?" .. http.urlencode(entry.url), "[x]") .. "</div>")
    end
  elseif name == "history" then
    add("<title>History</title><h1>History</h1>")
    local list = saved.history()
    if #list == 0 then add("<p>No recent pages.</p>") end
    for i = #list, 1, -1 do
      add("<div>" .. link(list[i].url, list[i].title ~= "" and list[i].title or list[i].url) .. "</div>")
    end
    if #list > 0 then add("<p>" .. link("about:clear-history", "Clear history") .. "</p>") end
  elseif name == "cookies" then
    add("<title>Cookies</title><h1>Cookies</h1>")
    local hosts = {}
    for host, cookies in pairs(jar.hosts) do
      if #cookies > 0 then hosts[#hosts + 1] = host .. ": " .. #cookies end
    end
    table.sort(hosts)
    if #hosts == 0 then add("<p>No cookies.</p>") end
    for _, host in ipairs(hosts) do add("<div>" .. http.escapeHtml(host) .. "</div>") end
    if #hosts > 0 then add("<p>" .. link("about:clear-cookies", "Forget all cookies") .. "</p>") end
  elseif name == "settings" then
    add('<title>Settings</title><h1>Settings</h1><p>Empty: none.</p>')
    add('<form action="about:settings"><p>Search engine, such as find.craft</p><input name="engine" value="'
      .. http.escapeHtml((saved.search() or ""):gsub("^http://", "")) .. '"><p>Home page</p><input name="home" value="'
      .. http.escapeHtml((saved.home() or ""):gsub("^http://", "")) .. '"> <input type="submit" value="Save"></form>')
    if argument == "bad" then add("<p>That is not a name.</p>") end
    add("<p>" .. link("about:home", "Start page") .. "</p>")
  else
    return homeDocument()
  end
  return table.concat(out)
end

local function imageDocument(found)
  return { tag = "#root", attr = {}, children = { { tag = "img", attr = { src = "picture" }, children = {} } } },
    { picture = found }
end

-- The pictures a page shows: at most 8, each within the size limits of trunkline.image.
local function fetchImages(document, base)
  local images, fetched = {}, 0
  local secure = base:match("^https:") ~= nil
  for _, source in ipairs(html.imageSources(document)) do
    local url = http.resolveUrl(base, source)
    -- A page with a padlock never loads pictures without one.
    if url and secure and not url:match("^https:") then url = nil end
    if url and fetched < 8 then
      fetched = fetched + 1
      local response = http.request({ url = url, jar = jar, timeout = 10, maxBytes = image.MAX_BYTES })
      if response and response.status == 200 then
        local kind = image.kind((response.headers["content-type"] or ""):lower():match("^%s*([^;%s]*)"),
          http.parseUrl(response.url).path)
        if kind then images[source] = image.parse(kind, response.body) end
      end
    end
  end
  return images
end

-- What a request waits for, and what it means when nothing came.
local WAITS = {
  name = { "Looking up", "The name server did not answer." },
  connection = { "Connecting", "Nothing took the connection: the server's computer may be off." },
  answer = { "Waiting", "The server took the connection but sent no answer." },
}

-- A request which says on the last line what it waits for and for how long, and which 'b' gives up ('q' also leaves
-- the browser). Returns what http.request does, with "stopped" when given up.
local function waited(options)
  local net = require("trunkline.net")
  local stage, sockets, response, code, message = "name", {}, nil, nil, nil
  net.opened = function(sid) sockets[#sockets + 1] = sid end
  options.progress = function(now) stage = now end
  local ran, problem = pcall(parallel.waitForAny,
    function() response, code, message = http.request(options) end,
    function()
      local started, timer = os.clock(), os.startTimer(0)
      while true do
        local event, a = os.pullEvent()
        if event == "char" and (a == "b" or a == "q") then
          if a == "q" then running = false end
          code, message = "stopped", "You gave up waiting."
          for _, sid in ipairs(sockets) do net.raw().close(sid) end
          return
        elseif event == "timer" and a == timer then
          ui.row(height, ("%s %ds, b stops"):format(WAITS[stage][1], os.clock() - started), colours.black,
            colours.lightGrey)
          ui.reset()
          timer = os.startTimer(1)
        end
      end
    end)
  net.opened = nil
  if not ran then error(problem, 0) end
  if code == "timeout" then message = WAITS[stage][2] end
  return response, code, message
end

-- Fetch a page and turn it into a history entry. Every outcome is a page.
local function fetch(url, method, body)
  local entry = { url = url, method = method, body = body, scroll = 0 }
  if url:match("^about:") then
    entry.document = html.parse(aboutDocument(url))
    -- Reloading a page must not repeat a removal.
    local query = url:match("^about:u?n?trust%?(.*)$")
    entry.url = query and ("about:security?" .. http.urlencode(http.parseQuery(query).url or "about:home"))
      or url:gsub("^about:unbookmark.*", "about:bookmarks"):gsub("^about:clear%-", "about:")
      :gsub("^about:use%-.*", "about:home"):gsub("^about:dismiss.*", "about:home")
    layout(entry)
    return entry
  end
  status = "Loading..."
  if current() then draw() else ui.row(height, status) end
  local response, code, message = waited({
    url = url, method = method, body = body, jar = jar, timeout = 20,
    headers = method == "POST" and { ["Content-Type"] = "application/x-www-form-urlencoded" } or nil,
  })
  status = ""
  if not response then
    local titles = {
      not_found = "Server not found", refused = "Connection refused", timeout = "Timed out",
      unreachable = "Server unreachable", no_route = "Server unreachable", invalid = "Bad address",
      too_large = "Page too large", untrusted = "Not safe: stopped", expired = "Certificate expired",
      tls_failed = "No secure connection", insecure = "Stopped", stopped = "Stopped",
    }
    entry.document = html.parse(planDocument(url, code) or errorDocument(titles[code] or "Cannot load page",
      tostring(message), tostring(code), ui.hint(code)))
    entry.failed = code
    layout(entry)
    return entry
  end
  entry.url, entry.status, entry.secure = response.url, response.status, response.secure
  -- A redirect after a POST has already turned into a GET: reloading must not post again.
  entry.method = response.method
  if response.method ~= "POST" then entry.body = nil end
  saved.saveCookies(jar)
  local kind = (response.headers["content-type"] or "text/html"):lower():match("^%s*([^;%s]*)")
  local pictureKind = image.kind(kind, http.parseUrl(response.url).path)
  if pictureKind and response.status == 200 then
    local found, _, problem = image.parse(pictureKind, response.body)
    if found then
      entry.document, entry.images = imageDocument(found)
    else
      entry.document = html.parse(errorDocument("Cannot show this image", tostring(problem), nil,
        "Images are limited to " .. image.MAX_WIDTH .. "x" .. image.MAX_HEIGHT .. " cells."))
    end
  elseif kind == "text/html" then
    entry.document = html.parse(response.body)
    local seconds, target = html.refresh(entry.document)
    if seconds and response.status < 400 then
      local to = target ~= "" and http.resolveUrl(response.url, target) or response.url
      -- A secure page never sends anybody to an open one.
      if to and (not response.secure or to:match("^https:")) then entry.refresh = { seconds = seconds, url = to } end
    end
    entry.images = fetchImages(entry.document, response.url)
  elseif kind:match("^text/") or kind == "application/json" then
    entry.text = response.body
  else
    entry.document = html.parse(errorDocument("Cannot show this file", "Content type " .. kind,
      nil, "This browser shows HTML, text, nfp and bimg."))
  end
  layout(entry)
  if entry.secure then
    local parts = http.parseUrl(entry.url)
    -- Whatever goes wrong here only means no business name.
    local ok, identity = pcall(trust.identity, parts.host, parts.port)
    entry.identity = ok and identity or nil
  end
  if response.status >= 400 then
    status = response.status .. " " .. (response.reason or "")
  else
    saved.visit(entry.url, entry.page.title)
  end
  return entry
end

local function jumpTo(entry, fragment)
  local line = fragment and entry.page.anchors[fragment]
  if line then entry.scroll = line - 1 end
end

local function go(url, method, body)
  local parts = not url:match("^about:") and http.parseUrl(url)
  local entry = fetch(url, method or "GET", body)
  for i = #history, index + 1, -1 do history[i] = nil end
  history[#history + 1] = entry
  if #history > 20 then table.remove(history, 1) end
  index = #history
  focus = 0
  if parts then jumpTo(entry, parts.fragment) end
end

local function back()
  if index > 1 then
    index, focus, status = index - 1, 0, ""
    if current().page.width ~= width then layout(current()) end
  end
end

local function forward()
  if index < #history then
    index, focus, status = index + 1, 0, ""
    if current().page.width ~= width then layout(current()) end
  end
end

local function reload()
  local old = current()
  local entry = fetch(old.url, old.method, old.body)
  entry.scroll = old.scroll
  history[index], focus = entry, 0
end

-- What a link or form asks of a phone, or nil: a computer cannot call, text or keep contacts.
local function phoneOnly(href)
  local scheme, number = href:match("^%s*(%a+):([^?]*)")
  scheme = scheme and scheme:lower()
  if scheme == "trunkline" then return "That link works on a phone." end
  if scheme ~= "tel" and scheme ~= "sms" then return nil end
  local what = scheme == "tel" and "Call " or "Text "
  number = ui.toDisplay(http.urldecode(number))
  return number == "" and what .. "from a phone." or what .. number .. " from a phone."
end

local function follow(href)
  local entry = current()
  local phone = phoneOnly(href)
  if phone then
    -- The focus goes, so that the sentence is what the last line shows.
    status, focus = phone, 0
    return
  end
  if href:sub(1, 1) == "#" then
    jumpTo(entry, href:sub(2))
    return
  end
  local about = entry.url:match("^about:")
  if about and href:match("^about:") then return go(href) end
  local base = about and "http://localhost/" or entry.url
  local url = http.resolveUrl(base, href)
  if url then go(url) else status = "Cannot open " .. ui.toDisplay(href) end
end

local function submit(formIndex, submitter)
  local entry = current()
  local form = entry.page.forms[formIndex]
  if not form then return end
  if entry.url:match("^about:") then
    -- Only the browser's own two forms: its settings, and the search box of the start page.
    local values = {}
    for _, pair in ipairs(html.formData(entry.page, formIndex, submitter)) do values[pair[1]] = pair[2] end
    if entry.url:match("^about:settings") then
      local ok = saved.setSearch(values.engine or "")
      ok = saved.setHome(values.home or "") and ok
      go(ok and "about:home" or "about:settings?bad")
    elseif entry.url == "about:home" and saved.search() then
      local parts = http.parseUrl(saved.search() .. "/search")
      parts.query = http.buildQuery({ { "q", values.q or "" } })
      go(http.formatUrl(parts))
    end
    return
  end
  local action = form.action
  local phone = phoneOnly(action)
  if phone then
    status = phone
    return
  end
  if action == "" then action = http.parseUrl(entry.url).path end
  local url = http.resolveUrl(entry.url, action)
  if not url then
    status = "Bad form action"
    return
  end
  if entry.secure and not url:match("^https:") then
    status = "Not sent: that form has no padlock."
    return
  end
  local data = http.buildQuery(html.formData(entry.page, formIndex, submitter))
  if form.method == "POST" then
    go(url, "POST", data)
  else
    local parts = http.parseUrl(url)
    parts.query, parts.fragment = data ~= "" and data or nil, nil
    go(http.formatUrl(parts))
  end
end

local function cycle(field, step)
  if #field.options == 0 then return end
  field.selected = (field.selected - 1 + step) % #field.options + 1
  field.value = field.options[field.selected].value
end

local function activate()
  local item = focused()
  if not item then return end
  local page = current().page
  if item.link then return follow(page.links[item.link].href) end
  local field = page.fields[item.field]
  if field.kind == "checkbox" then
    field.checked = not field.checked
  elseif field.kind == "radio" then
    for _, other in ipairs(page.fields) do
      if other.kind == "radio" and other.name == field.name and other.form == field.form then
        other.checked = false
      end
    end
    field.checked = true
  elseif field.kind == "select" then
    cycle(field, 1)
  elseif field.kind == "textarea" then
    if #field.value < (field.maxLength or 4096) then field.value = field.value .. "\n" end
  elseif field.kind == "submit" then
    if field.form then submit(field.form, item.field) end
  elseif (field.kind == "text" or field.kind == "password") and field.form then
    -- Enter in a text box presses the form's first submit button.
    local button
    for _, i in ipairs(page.forms[field.form].fields) do
      if page.fields[i].kind == "submit" then
        button = i
        break
      end
    end
    submit(field.form, button)
  end
end

local function moveFocus(step)
  local entry = current()
  local items = focusables(entry.page)
  if #items == 0 then return end
  if focus == 0 then
    -- Start from what is on screen.
    focus = step > 0 and 1 or #items
    for i, item in ipairs(items) do
      if step > 0 and item.line > entry.scroll then
        focus = i
        break
      end
    end
  else
    focus = (focus - 1 + step) % #items + 1
  end
  local line = items[focus].line
  if line <= entry.scroll then entry.scroll = line - 1 end
  if line > entry.scroll + viewHeight() then entry.scroll = line - viewHeight() end
end

local function scrollBy(amount)
  current().scroll = current().scroll + amount
  clampScroll()
end

local function typeable(field)
  return field and (field.kind == "text" or field.kind == "password" or field.kind == "textarea")
end

local function typeText(text)
  local field = focusedField()
  if typeable(field) then
    local value = field.value .. ui.fromDisplay(text)
    if #value <= (field.maxLength or 1024) then field.value = value end
    return true
  end
  return false
end

local function eraseCharacter(value)
  return (value:gsub("[%z\1-\127\194-\244][\128-\191]*$", ""))
end

local function startEditing()
  local url = current().url
  editing = url == "about:home" and "" or ui.toDisplay(url)
end

local function submitAddress()
  local text = ui.fromDisplay(editing):match("^%s*(.-)%s*$")
  editing = nil
  if text == "" then return end
  -- Words rather than an address are searched for, once a search engine is chosen.
  local engine = saved.search()
  if engine and not text:match("^about:") and (text:find("%s") or not text:find("[%.:/]")) then
    text = engine .. "/search?" .. http.buildQuery({ { "q", text } })
  end
  go(text)
end

local function bookmark()
  local entry = current()
  if entry.url:match("^about:") then
    status = "Open a page first."
    return
  end
  local ok, _, message = saved.addBookmark(entry.url, entry.page.title)
  status = ok and "Bookmarked." or tostring(message)
end

local function padlockPage()
  local url = current().url
  if not url:match("^about:") then go("about:security?" .. http.urlencode(url)) end
end

local PRINTER = "/.trunkline/printer"

-- The page as the printer's 25 columns would show it.
local function paperText(entry)
  local page = entry.text and html.layoutText(entry.text, 25) or html.layout(entry.document, 25, entry.images)
  local lines = {}
  for _, line in ipairs(page.lines) do
    local out = ""
    for _, segment in ipairs(line) do
      if segment.text then
        out = out .. (" "):rep(segment.x - 1 - #out) .. segment.text
      end
    end
    lines[#lines + 1] = (out:gsub("%s+$", ""))
  end
  return ui.fromDisplay((table.concat(lines, "\n"):gsub("%s+$", "")))
end

local function printPage()
  local entry = current()
  if not entry then return end
  local previous = monitor and term.redirect(computerTerm)
  ui.clear()
  print("Print this page. Empty: stop.")
  local last = fs.exists(PRINTER) and require("trunkline.store").read(PRINTER) or ""
  local printer = ui.ask("Printer (name or address)", last)
  if printer ~= "" then
    local printing = require("trunkline.print")
    local job = { title = entry.page.title ~= "" and ui.fromDisplay(entry.page.title) or entry.url,
      text = paperText(entry) }
    local id, code, message = printing.submit(printer, job)
    if code == "denied" then
      local account = ui.ask("Account", "")
      if account ~= "" then
        write("Password: ")
        id, code, message = printing.submit(printer, job, { account = account, password = read("*") })
      end
    end
    if id then
      require("trunkline.store").writeAtomic(PRINTER, printer)
      status = "Sent to the printer."
    else
      status = ui.toDisplay("Not printed: " .. tostring(message or code))
    end
  end
  if previous then term.redirect(previous) end
end

local commands = {
  q = function() running = false end,
  s = printPage,
  a = bookmark,
  m = function() go("about:bookmarks") end,
  h = function() go("about:history") end,
  g = startEditing,
  b = back,
  f = forward,
  r = reload,
  p = padlockPage,
}

local function arm()
  if refreshFor == current() and (refreshTimer or not current().refresh) then return end
  if refreshTimer then os.cancelTimer(refreshTimer) end
  refreshFor = current()
  refreshTimer = refreshFor.refresh and refreshes < MAX_REFRESHES and os.startTimer(refreshFor.refresh.seconds)
    or nil
end

-- What somebody has typed or ticked must not be swept away.
local function touched(entry)
  if editing then return true end
  local fresh = html.layout(entry.document, width, entry.images)
  for i, field in ipairs(entry.page.fields) do
    local old = fresh.fields[i]
    if old and (field.value ~= old.value or field.checked ~= old.checked or field.selected ~= old.selected) then
      return true
    end
  end
  return false
end

local function refresh()
  local old = current()
  refreshTimer = nil
  if (computerTerm.isVisible and not computerTerm.isVisible()) or touched(old) then
    refreshFor = nil -- look again later
    return
  end
  refreshes = refreshes + 1
  local entry = fetch(old.refresh.url, "GET")
  entry.scroll = old.scroll
  history[index], focus = entry, 0
  clampScroll()
end

local function onKey(key)
  if key == keys.leftShift or key == keys.rightShift then
    shiftHeld = true
  elseif editing then
    if key == keys.enter or key == keys.numPadEnter then
      submitAddress()
    elseif key == keys.tab then
      editing = nil
    elseif key == keys.backspace then
      editing = editing:sub(1, -2)
    elseif key == keys.delete then
      editing = ""
    end
  elseif key == keys.up then scrollBy(-1)
  elseif key == keys.down then scrollBy(1)
  elseif key == keys.pageUp then scrollBy(-viewHeight())
  elseif key == keys.pageDown then scrollBy(viewHeight())
  elseif key == keys.home then current().scroll = 0
  elseif key == keys["end"] then current().scroll = #current().page.lines; clampScroll()
  elseif key == keys.tab then moveFocus(shiftHeld and -1 or 1)
  elseif key == keys.enter or key == keys.numPadEnter then activate()
  elseif key == keys.left or key == keys.right then
    local field = focusedField()
    local step = key == keys.left and -1 or 1
    if field and field.kind == "select" then cycle(field, step)
    elseif step < 0 then back()
    else forward() end
  elseif key == keys.backspace then
    local field = focusedField()
    if typeable(field) then
      field.value = eraseCharacter(field.value)
    else
      back()
    end
  end
end

local function onChar(char)
  if editing then
    editing = editing .. char
  elseif typeText(char) then
    return
  elseif char == " " then
    local field = focusedField()
    if field then activate() else scrollBy(viewHeight()) end
  elseif commands[char] then
    status = ""
    commands[char]()
  end
end

local function onClick(x, y)
  if y == 1 then
    if x <= 2 then back()
    elseif x <= 4 then forward()
    elseif x <= 6 and not editing and current().secure then padlockPage()
    else startEditing() end
    return
  end
  editing = nil
  if monitor and y == height and x > width - 6 then
    scrollBy((x > width - 3 and 1 or -1) * math.max(1, viewHeight() - 1))
    return
  end
  if y >= height then return end
  local entry = current()
  local line = entry.page.lines[entry.scroll + y - 1]
  for _, segment in ipairs(line or {}) do
    if x >= segment.x and x < segment.x + segment.width and (segment.link or segment.field) then
      for i, item in ipairs(focusables(entry.page)) do
        if (segment.link and item.link == segment.link) or (segment.field and item.field == segment.field) then
          focus = i
          local field = focusedField()
          if not typeable(field) then activate() end
          return
        end
      end
    end
  end
  focus = 0
end

local start = argv[1]
go(start or "about:home")

local ok, err = pcall(function()
  while running do
    draw()
    arm()
    local event, a, b, c = os.pullEvent()
    if event == "key" or event == "mouse_click" or event == "monitor_touch" or event == "mouse_scroll" then
      refreshes = 0
    end
    if event == "timer" and a == refreshTimer then refresh()
    elseif event == "key" then onKey(a)
    elseif event == "key_up" then
      if a == keys.leftShift or a == keys.rightShift then shiftHeld = false end
    elseif event == "char" then onChar(a)
    elseif event == "paste" then
      if editing then editing = editing .. a else typeText(a) end
    elseif event == "mouse_click" then
      if not monitor then onClick(b, c) end
    elseif event == "monitor_touch" then
      if a == monitor then onClick(b, c) end
    elseif event == "monitor_resize" then
      if a == monitor then
        width, height = term.getSize()
        layout(current())
      end
    elseif event == "peripheral_detach" then
      if a == monitor then error("The monitor was removed", 0) end
    elseif event == "mouse_scroll" then
      if not editing then scrollBy(a * 3) end
    elseif event == "term_resize" and not monitor then
      width, height = term.getSize()
      layout(current())
    end
  end
end)

term.setCursorBlink(false)
ui.clear()
if monitor then term.redirect(computerTerm) end
if not ok and err ~= "Terminated" then ui.fail(tostring(err), nil, "Run 'browser' again.") end
