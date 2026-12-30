-- Trunkline: parser, layout and safe renderer for a small HTML subset. Pages are data only: scripts
-- and styles are dropped and nothing in a page is ever executed.
local ui = require("trunkline.ui")
local image = require("trunkline.image")

local html = {}

html.MAX_BYTES = 262144
html.MAX_NODES = 6000
html.MAX_DEPTH = 48
html.MAX_LINES = 4000
-- <meta http-equiv="refresh">: never more often than this, in seconds.
html.MIN_REFRESH, html.MAX_REFRESH = 5, 3600

---------------------------------------------------------------------------- parser
local voids = { br = true, hr = true, img = true, input = true, meta = true, link = true, area = true,
  base = true, col = true, source = true, wbr = true }
local rawText = { script = true, style = true, textarea = true, title = true }
local implicit = {
  p = { p = true }, li = { li = true }, tr = { tr = true, td = true, th = true },
  td = { td = true, th = true }, th = { td = true, th = true }, option = { option = true },
}
local closesParagraph = { p = true, div = true, ul = true, ol = true, li = true, h1 = true, h2 = true,
  h3 = true, h4 = true, h5 = true, h6 = true, table = true, form = true, hr = true, pre = true }
local barriers = { ul = true, ol = true, table = true, select = true, div = true, form = true }

local named = { amp = "&", lt = "<", gt = ">", quot = '"', apos = "'", nbsp = "\194\160",
  copy = "\194\169", middot = "\194\183", times = "\195\151", ndash = "-", mdash = "--" }

local function utf8Char(code)
  if code < 128 then return string.char(code) end
  if code < 2048 then return string.char(192 + math.floor(code / 64), 128 + code % 64) end
  if code < 65536 then
    return string.char(224 + math.floor(code / 4096), 128 + math.floor(code / 64) % 64, 128 + code % 64)
  end
  return string.char(240 + math.floor(code / 262144), 128 + math.floor(code / 4096) % 64,
    128 + math.floor(code / 64) % 64, 128 + code % 64)
end

function html.decodeEntities(text)
  if not text:find("&", 1, true) then return text end
  return (text:gsub("&(#?)(%w+);", function(numeric, body)
    if numeric == "" then return named[body] end
    local code
    local hex = body:match("^[xX](%x+)$")
    if hex then code = tonumber(hex, 16) elseif body:match("^%d+$") then code = tonumber(body) end
    if code and code > 0 and code <= 1114111 then return utf8Char(code) end
  end))
end

local function attributes(text)
  local out = {}
  local position = 1
  while position <= #text do
    local start, finish, name = text:find("([^%s=/\"'<>]+)", position)
    if not start then break end
    position = finish + 1
    local value = ""
    local equals = text:match("^%s*=%s*()", position)
    if equals then
      position = equals
      local quote = text:sub(position, position)
      if quote == '"' or quote == "'" then
        local close = text:find(quote, position + 1, true)
        value = text:sub(position + 1, (close or #text + 1) - 1)
        position = (close or #text) + 1
      else
        local word = text:match("^[^%s>]*", position)
        value = word
        position = position + #word
      end
    end
    name = name:lower()
    if out[name] == nil then out[name] = html.decodeEntities(value) end
  end
  return out
end

-- The position of the ">" ending a tag which starts before `position`, skipping quoted values.
local function tagEnd(source, position)
  while true do
    local at = source:find("[>\"']", position)
    if not at then return nil end
    local char = source:sub(at, at)
    if char == ">" then return at end
    local before = source:sub(math.max(1, at - 8), at - 1)
    if before:match("=%s*$") then
      local close = source:find(char, at + 1, true)
      if not close then return nil end
      position = close + 1
    else
      position = at + 1
    end
  end
end

--- Parse into a tree of {tag, attr, children} and {tag = "#text", text}.
function html.parse(source)
  if #source > html.MAX_BYTES then source = source:sub(1, html.MAX_BYTES) end
  local root = { tag = "#root", attr = {}, children = {} }
  local stack = { root }
  local count = 0

  local function add(node)
    count = count + 1
    if count > html.MAX_NODES then return false end
    local top = stack[#stack]
    top.children[#top.children + 1] = node
    return true
  end

  local function text(value)
    if value ~= "" then return add({ tag = "#text", text = html.decodeEntities(value) }) end
    return true
  end

  local position, length = 1, #source
  while position <= length and count <= html.MAX_NODES do
    local open = source:find("<", position, true)
    if not open then
      text(source:sub(position))
      break
    end
    local after = source:sub(open + 1, open + 1)
    if source:sub(open, open + 3) == "<!--" then
      text(source:sub(position, open - 1))
      local close = source:find("-->", open + 4, true)
      position = close and close + 3 or length + 1
    elseif after == "!" or after == "?" then
      text(source:sub(position, open - 1))
      local close = source:find(">", open, true)
      position = close and close + 1 or length + 1
    elseif after == "/" or after:match("%a") then
      text(source:sub(position, open - 1))
      local close = tagEnd(source, open + 1)
      if not close then break end
      local inner = source:sub(open + 1, close - 1)
      position = close + 1
      local closing = inner:match("^/%s*([%a][%w%-]*)")
      if closing then
        closing = closing:lower()
        for i = #stack, 2, -1 do
          if stack[i].tag == closing then
            while #stack >= i do table.remove(stack) end
            break
          end
        end
      else
        local name, rest = inner:match("^([%a][%w%-]*)(.*)$")
        if name then
          name = name:lower()
          if closesParagraph[name] then
            for i = #stack, 2, -1 do
              if stack[i].tag == "p" then
                while #stack >= i do table.remove(stack) end
                break
              end
              if barriers[stack[i].tag] then break end
            end
          end
          local ends = implicit[name]
          if ends then
            for i = #stack, 2, -1 do
              local tag = stack[i].tag
              if ends[tag] then
                while #stack >= i do table.remove(stack) end
                break
              end
              if barriers[tag] then break end
            end
          end
          local node = { tag = name, attr = attributes(rest), children = {} }
          if not add(node) then break end
          if rawText[name] then
            local lower = source:lower()
            local finish = lower:find("</" .. name, position, true)
            local content = source:sub(position, (finish or length + 1) - 1)
            if name == "textarea" or name == "title" then
              node.children[1] = { tag = "#text", text = html.decodeEntities(content) }
            end
            if finish then
              local gt = source:find(">", finish, true)
              position = gt and gt + 1 or length + 1
            else
              position = length + 1
            end
          elseif not voids[name] and rest:sub(-1) ~= "/" and #stack <= html.MAX_DEPTH then
            stack[#stack + 1] = node
          end
        end
      end
    else
      -- A lone "<" is text.
      text(source:sub(position, open))
      position = open + 1
    end
  end
  return root
end

---------------------------------------------------------------------------- colours
local names = {
  white = colours.white, orange = colours.orange, magenta = colours.magenta,
  lightblue = colours.lightBlue, yellow = colours.yellow, lime = colours.lime, pink = colours.pink,
  gray = colours.grey, grey = colours.grey, lightgray = colours.lightGrey, lightgrey = colours.lightGrey,
  cyan = colours.cyan, purple = colours.purple, blue = colours.blue, brown = colours.brown,
  green = colours.green, red = colours.red, black = colours.black, silver = colours.lightGrey,
}
local palette = {
  { colours.white, 240, 240, 240 }, { colours.orange, 242, 178, 51 }, { colours.magenta, 229, 127, 216 },
  { colours.lightBlue, 153, 178, 242 }, { colours.yellow, 222, 222, 108 }, { colours.lime, 127, 204, 25 },
  { colours.pink, 242, 178, 204 }, { colours.grey, 76, 76, 76 }, { colours.lightGrey, 153, 153, 153 },
  { colours.cyan, 76, 153, 178 }, { colours.purple, 178, 102, 229 }, { colours.blue, 51, 102, 204 },
  { colours.brown, 127, 102, 76 }, { colours.green, 87, 166, 78 }, { colours.red, 204, 76, 76 },
  { colours.black, 17, 17, 17 },
}

--- A terminal colour for a CSS-like colour name or #rgb / #rrggbb value.
function html.colour(value)
  if type(value) ~= "string" then return nil end
  value = value:lower():gsub("%s", ""):gsub("[%-_]", "")
  if names[value] then return names[value] end
  local hex = value:match("^#(%x+)$")
  if not hex then return nil end
  if #hex == 3 then hex = hex:gsub("%x", "%0%0") end
  if #hex ~= 6 then return nil end
  local r, g, b = tonumber(hex:sub(1, 2), 16), tonumber(hex:sub(3, 4), 16), tonumber(hex:sub(5, 6), 16)
  local best, distance
  for _, entry in ipairs(palette) do
    local d = (r - entry[2]) ^ 2 + (g - entry[3]) ^ 2 + (b - entry[4]) ^ 2
    if not distance or d < distance then best, distance = entry[1], d end
  end
  return best
end

---------------------------------------------------------------------------- layout
local block = { div = 0, p = 1, h1 = 1, h2 = 1, h3 = 1, h4 = 0, h5 = 0, h6 = 0, ul = 0, ol = 0,
  table = 1, tr = 0, form = 0, pre = 0, blockquote = 1, center = 0, header = 0, footer = 0, nav = 0,
  section = 0, article = 0, body = 0 }
local tagColours = { h1 = colours.yellow, h2 = colours.orange, h3 = colours.lightBlue, b = colours.white,
  strong = colours.white, i = colours.lightGrey, em = colours.lightGrey, code = colours.lime }
local skipped = { script = true, style = true, head = true, title = true, template = true }

local function textContent(node)
  if node.tag == "#text" then return node.text end
  local out = {}
  for _, child in ipairs(node.children) do out[#out + 1] = textContent(child) end
  return table.concat(out)
end

--- Lay a parsed document (or HTML source) out to a width.
-- @return seconds, url ("" for the same page) of the first refresh a parsed document asks for, or nil.
function html.refresh(document)
  local function find(node)
    if node.tag == "meta" and (node.attr["http-equiv"] or ""):lower() == "refresh" then
      local content = node.attr.content or ""
      local seconds = tonumber(content:match("^%s*(%d+)"))
      if seconds then
        local url = content:match("^%s*%d+%s*[;,]%s*[uU][rR][lL]%s*=%s*[\"']?([^\"']*)") or ""
        return math.max(html.MIN_REFRESH, math.min(html.MAX_REFRESH, seconds)), url
      end
    end
    for _, child in ipairs(node.children or {}) do
      local seconds, url = find(child)
      if seconds then return seconds, url end
    end
  end
  return find(document)
end

-- @return {title, background, lines = {{segments}}, links, fields, forms, anchors}
-- A segment is {x, width, fg, bg, text?, link?, field?, row?, blit?}. images maps an <img> src to a parsed
-- picture (trunkline.image); other images show their alt text.
function html.layout(document, width, images)
  if type(document) == "string" then document = html.parse(document) end
  local page = { title = "", width = width, background = colours.black,
    lines = {}, links = {}, fields = {}, forms = {}, anchors = {} }
  local line, x, indent = {}, 1, 0
  local centred, pendingSpace = false, false
  local spaceStyle

  -- A line holding only a list marker is waiting for the item's text.
  local function markerOnly()
    return line.marker and #line == 1
  end

  local function flush(force)
    if not force and markerOnly() then
      pendingSpace = false
      return
    end
    if #line == 0 and not force then
      x = indent + 1
      pendingSpace = false
      return
    end
    if #page.lines < html.MAX_LINES then
      if line.centred and #line > 0 then
        local last = line[#line]
        local shift = math.floor((width - (last.x + last.width - 1)) / 2)
        if shift > 0 then
          for _, segment in ipairs(line) do segment.x = segment.x + shift end
        end
      end
      page.lines[#page.lines + 1] = line
    end
    line, x, pendingSpace = {}, indent + 1, false
  end

  local function blank()
    if markerOnly() then return end
    flush()
    if #page.lines > 0 and #page.lines[#page.lines] > 0 then flush(true) end
  end

  local function place(segment)
    segment.x = x
    line[#line + 1] = segment
    line.centred = centred
    if segment.link then
      local link = page.links[segment.link]
      if not link.line then link.line, link.x = #page.lines + 1, x end
    end
    if segment.field and (not segment.row or segment.row == 1) then
      local field = page.fields[segment.field]
      field.line, field.x, field.width = #page.lines + 1, x, segment.width
    end
    x = x + segment.width
  end

  local function space()
    if pendingSpace and x > indent + 1 then
      if x >= width then flush() else
        place({ text = " ", width = 1, fg = spaceStyle.fg, bg = spaceStyle.bg, link = spaceStyle.link })
      end
    end
    pendingSpace = false
  end

  -- An unbreakable piece: a word or a widget.
  local function piece(segment)
    local needed = segment.width + (pendingSpace and x > indent + 1 and 1 or 0)
    if x > indent + 1 and x + needed - 1 > width then flush() end
    space()
    place(segment)
  end

  local function word(value, style)
    local room = math.max(1, width - indent)
    while #value > room do
      if x > indent + 1 then flush() end
      piece({ text = value:sub(1, room), width = room, fg = style.fg, bg = style.bg, link = style.link })
      value = value:sub(room + 1)
    end
    if value ~= "" then
      piece({ text = value, width = #value, fg = style.fg, bg = style.bg, link = style.link })
    end
  end

  local function words(value, style)
    value = ui.toDisplay(value)
    local position = 1
    while true do
      local start, finish = value:find("[^ ]+", position)
      if not start then
        if position <= #value then pendingSpace, spaceStyle = true, style end
        return
      end
      if start > position then pendingSpace, spaceStyle = true, style end
      word(value:sub(start, finish), style)
      position = finish + 1
    end
  end

  local function preformatted(value, style)
    local first = true
    for row in (value:gsub("\r", "") .. "\n"):gmatch("([^\n]*)\n") do
      if not first then flush(true) end
      first = false
      row = ui.toDisplay((row:gsub("\t", "    ")))
      repeat
        local room = math.max(1, width - x + 1)
        local part = row:sub(1, room)
        row = row:sub(room + 1)
        if part ~= "" then place({ text = part, width = #part, fg = style.fg, bg = style.bg, link = style.link }) end
        if row ~= "" then flush() end
      until row == ""
    end
  end

  local function addField(field, style, segmentWidth)
    page.fields[#page.fields + 1] = field
    local form = field.form and page.forms[field.form]
    if form then form.fields[#form.fields + 1] = #page.fields end
    if field.kind ~= "hidden" then
      piece({ width = math.max(1, math.min(segmentWidth, width - indent)), field = #page.fields,
        fg = style.fg, bg = style.bg })
    end
  end

  -- A picture takes whole rows of its own, clipped to the width.
  local function picture(found, style)
    flush()
    local shown = math.min(found.width, width - indent)
    local shift = centred and math.floor((width - indent - shown) / 2) or 0
    local wasCentred = centred
    centred = false
    for _, row in ipairs(found.rows) do
      x = indent + 1 + shift
      place({ blit = row, width = shown, fg = style.fg, bg = style.bg, link = style.link })
      flush()
    end
    centred = wasCentred
  end

  -- A text area is a block of rows.
  local function area(field, style, segmentWidth)
    page.fields[#page.fields + 1] = field
    local index = #page.fields
    local form = field.form and page.forms[field.form]
    if form then form.fields[#form.fields + 1] = index end
    flush()
    for row = 1, field.rows do
      place({ width = math.max(3, math.min(segmentWidth, width - indent)), field = index, row = row,
        fg = style.fg, bg = style.bg })
      flush()
    end
  end

  local walk

  local function children(node, style)
    for _, child in ipairs(node.children) do walk(child, style) end
  end

  local radios = {}

  walk = function(node, style)
    local tag = node.tag
    if tag == "#text" then
      if style.pre then preformatted(node.text, style) else words(node.text, style) end
      return
    end
    if tag == "title" then
      page.title = ui.toDisplay(textContent(node)):match("^%s*(.-)%s*$")
      return
    end
    if tag == "head" then
      for _, child in ipairs(node.children) do
        if child.tag == "title" then walk(child, style) end
      end
      return
    end
    if skipped[tag] then return end

    local attr = node.attr
    local inner = {}
    for k, v in pairs(style) do inner[k] = v end
    if tagColours[tag] then inner.fg = tagColours[tag] end
    if tag == "body" then
      page.background = html.colour(attr.bgcolor) or page.background
      inner.bg = page.background
      inner.fg = html.colour(attr.text) or inner.fg
    end
    if tag == "font" then inner.fg = html.colour(attr.color) or inner.fg end
    inner.bg = html.colour(attr.bgcolor) or inner.bg
    if attr.style then
      for property, value in attr.style:gmatch("([%w%-]+)%s*:%s*([^;]+)") do
        property = property:lower()
        if property == "color" then inner.fg = html.colour(value) or inner.fg end
        if property == "background" or property == "background-color" then
          inner.bg = html.colour(value) or inner.bg
          if tag == "body" then page.background = inner.bg end
        end
      end
    end

    local margin = block[tag]
    if margin == 1 then blank() elseif margin == 0 then flush() end
    if attr.id or (tag == "a" and attr.name) then page.anchors[attr.id or attr.name] = #page.lines + 1 end

    local wasCentred, oldIndent = centred, indent
    if tag == "center" or attr.align == "center" or (attr.style and attr.style:match("text%-align%s*:%s*center")) then
      centred = true
    end

    if tag == "br" then
      flush(true)
    elseif tag == "hr" then
      flush()
      place({ text = ("-"):rep(width - indent), width = width - indent, fg = colours.lightGrey, bg = inner.bg })
      flush()
    elseif tag == "a" and attr.href then
      page.links[#page.links + 1] = { href = attr.href, text = ui.toDisplay(textContent(node)) }
      inner.link = #page.links
      inner.fg = colours.lightBlue
      children(node, inner)
      if not page.links[inner.link].line then word("[link]", inner) end
    elseif tag == "pre" then
      inner.pre = true
      local first = node.children[1]
      if first and first.tag == "#text" and first.text:sub(1, 1) == "\n" then
        node = { children = { { tag = "#text", text = first.text:sub(2) } , table.unpack(node.children, 2) } }
      end
      children(node, inner)
    elseif tag == "ul" or tag == "ol" then
      if oldIndent == 0 then blank() end
      indent = math.min(oldIndent, math.floor(width / 2))
      x = indent + 1
      -- A marker must stay short: a start such as 1e300 is brought into range.
      local start = tonumber(attr.start) or 1
      if start ~= start then start = 1 end
      inner.list, inner.number = tag, math.max(-99999, math.min(99999, math.floor(start)))
      for _, child in ipairs(node.children) do
        if child.tag == "li" then
          flush(markerOnly())
          local marker = inner.list == "ol" and (inner.number .. ". ") or "* "
          inner.number = inner.number + 1
          local base = indent
          place({ text = marker, width = #marker, fg = colours.lightGrey, bg = inner.bg })
          line.marker = true
          indent = math.max(0, math.min(base + #marker, width - 1))
          walk(child, inner)
          flush(markerOnly())
          indent = base
          x = indent + 1
        else
          walk(child, inner)
        end
      end
    elseif tag == "li" then
      children(node, inner)
      if not inner.list then flush() end
    elseif tag == "tr" then
      local first = true
      for _, cell in ipairs(node.children) do
        if cell.tag == "td" or cell.tag == "th" then
          if not first then
            pendingSpace, spaceStyle = true, inner
            word("|", { fg = colours.grey, bg = inner.bg })
            pendingSpace, spaceStyle = true, inner
          end
          first = false
          walk(cell, inner)
          pendingSpace, spaceStyle = true, inner
        end
      end
    elseif tag == "img" then
      local found = images and attr.src and images[attr.src]
      if found then
        picture(found, inner)
      else
        word("[" .. ui.toDisplay(attr.alt or "image") .. "]", { fg = colours.lightGrey, bg = inner.bg, link = inner.link })
      end
    elseif tag == "form" then
      page.forms[#page.forms + 1] = {
        action = attr.action or "", method = (attr.method or "get"):upper() == "POST" and "POST" or "GET",
        fields = {},
      }
      inner.form = #page.forms
      children(node, inner)
    elseif tag == "input" then
      local kind = (attr.type or "text"):lower()
      local field = { name = attr.name, form = inner.form, value = attr.value or "" }
      if kind == "submit" or kind == "button" or kind == "image" then
        field.kind = kind == "button" and "button" or "submit"
        field.value = attr.value or "Submit"
        addField(field, inner, #ui.toDisplay(field.value) + 4)
      elseif kind == "checkbox" or kind == "radio" then
        field.kind = kind
        field.value = attr.value or "on"
        field.checked = attr.checked ~= nil
        if kind == "radio" then radios[#radios + 1] = field end
        addField(field, inner, 3)
      elseif kind == "hidden" then
        field.kind = "hidden"
        addField(field, inner, 0)
      else
        field.kind = kind == "password" and "password" or "text"
        field.maxLength = tonumber(attr.maxlength)
        local size = math.max(3, math.min(tonumber(attr.size) or 16, 40))
        addField(field, inner, size + 2)
      end
    elseif tag == "textarea" then
      local value = textContent(node):gsub("\r", "")
      if value:sub(1, 1) == "\n" then value = value:sub(2) end
      area({ kind = "textarea", name = attr.name, form = inner.form, value = value,
        rows = math.max(1, math.min(math.floor(tonumber(attr.rows) or 3), 8)),
        maxLength = tonumber(attr.maxlength) },
        inner, math.max(1, math.min(math.floor(tonumber(attr.cols) or 24), 60)) + 2)
    elseif tag == "button" then
      local label = textContent(node):match("^%s*(.-)%s*$")
      addField({ kind = (attr.type or "submit"):lower() == "submit" and "submit" or "button",
        name = attr.name, form = inner.form, value = attr.value or label, label = label },
        inner, #ui.toDisplay(label) + 4)
    elseif tag == "select" then
      local field = { kind = "select", name = attr.name, form = inner.form, options = {}, selected = 1 }
      local longest = 1
      local function options(parentNode)
        for _, child in ipairs(parentNode.children) do
          if child.tag == "option" then
            local label = textContent(child):match("^%s*(.-)%s*$")
            field.options[#field.options + 1] = { label = label, value = child.attr.value or label }
            if child.attr.selected then field.selected = #field.options end
            longest = math.max(longest, #ui.toDisplay(label))
          elseif child.tag ~= "#text" then
            options(child)
          end
        end
      end
      options(node)
      field.value = field.options[field.selected] and field.options[field.selected].value or ""
      addField(field, inner, longest + 4)
    else
      children(node, inner)
    end

    if margin == 1 then blank() elseif margin == 0 then flush() end
    centred, indent = wasCentred, oldIndent
    if margin then x = indent + 1 end
  end

  walk(document, { fg = colours.white, bg = colours.black })
  flush()
  while #page.lines > 0 and #page.lines[#page.lines] == 0 do table.remove(page.lines) end
  return page
end

--- Lay out plain text without interpreting it.
function html.layoutText(source, width)
  return html.layout({ tag = "#root", attr = {}, children = { { tag = "pre", attr = {},
    children = { { tag = "#text", text = source:sub(1, html.MAX_BYTES) } } } } }, width)
end

--- The sources of the pictures in a parsed document, without repeats.
function html.imageSources(document)
  local out, seen = {}, {}
  local function scan(node)
    if node.tag == "img" and node.attr.src and not seen[node.attr.src] then
      seen[node.attr.src] = true
      out[#out + 1] = node.attr.src
    end
    for _, child in ipairs(node.children or {}) do scan(child) end
  end
  scan(document)
  return out
end

-- The text of a text area broken into rows of at most `width` display characters.
local function wrapLines(value, width)
  local out = {}
  for line in (value .. "\n"):gmatch("([^\n]*)\n") do
    line = ui.toDisplay(line)
    repeat
      out[#out + 1] = line:sub(1, width)
      line = line:sub(width + 1)
    until line == ""
  end
  return out
end

--- The text a form widget shows; row selects the row of a text area, which shows its end.
function html.widgetText(field, width, row)
  local inner = math.max(0, width - 2)
  if field.kind == "textarea" then
    local lines = wrapLines(field.value, inner)
    local line = lines[math.max(0, #lines - field.rows) + (row or 1)] or ""
    return "|" .. line .. (" "):rep(inner - #line) .. "|"
  end
  if field.kind == "checkbox" then return field.checked and "[x]" or "[ ]" end
  if field.kind == "radio" then return field.checked and "(*)" or "( )" end
  if field.kind == "submit" or field.kind == "button" then
    local label = ui.clip(ui.toDisplay(field.label or field.value), inner - 2)
    return "[ " .. label .. " ]" .. (" "):rep(width - #label - 4)
  end
  if field.kind == "select" then
    local option = field.options[field.selected]
    local label = ui.clip(ui.toDisplay(option and option.label or ""), width - 4)
    return "< " .. label .. (" "):rep(width - 4 - #label) .. " >"
  end
  local value = ui.toDisplay(field.value)
  if field.kind == "password" then value = ("*"):rep(#value) end
  if #value > inner then value = value:sub(-inner) end
  return "[" .. value .. ("_"):rep(inner - #value) .. "]"
end

--- Draw lines scroll+1 .. scroll+height to the current terminal with its top at row `top`.
-- focus is {link = i} or {field = i}.
function html.render(page, top, height, scroll, focus)
  focus = focus or {}
  local background = ui.colour(page.background, true)
  local width = term.getSize()
  local colour = term.isColour()
  for row = 1, height do
    term.setCursorPos(1, top + row - 1)
    term.setBackgroundColour(background)
    term.write((" "):rep(width))
    for _, segment in ipairs(page.lines[scroll + row] or {}) do
      local fg, bg = ui.colour(segment.fg), ui.colour(segment.bg, true)
      if fg == bg then fg = bg == colours.black and colours.white or colours.black end
      if segment.blit then
        term.setCursorPos(segment.x, top + row - 1)
        term.blit(image.blitRow(segment.blit, segment.width, colours.toBlit(background), colour))
      else
        local text = segment.text
        if segment.field then
          local field = page.fields[segment.field]
          text = html.widgetText(field, segment.width, segment.row)
          fg, bg = colours.white, ui.colour(colours.grey, true)
          if focus.field == segment.field then fg, bg = colours.black, colours.white end
        elseif segment.link and focus.link == segment.link then
          fg, bg = colours.black, colours.white
        end
        term.setCursorPos(segment.x, top + row - 1)
        term.setTextColour(fg)
        term.setBackgroundColour(bg)
        term.write(text)
      end
    end
  end
  ui.reset()
end

--- The {name, value} list a form submits, as UTF-8. submitter is the pressed button's field index.
function html.formData(page, formIndex, submitter)
  local out = {}
  local form = page.forms[formIndex]
  for _, index in ipairs(form and form.fields or {}) do
    local field = page.fields[index]
    local include = field.name and field.name ~= ""
    if field.kind == "checkbox" or field.kind == "radio" then include = include and field.checked end
    if field.kind == "submit" or field.kind == "button" then include = include and index == submitter end
    if include then out[#out + 1] = { field.name, field.value } end
  end
  return out
end

return html
