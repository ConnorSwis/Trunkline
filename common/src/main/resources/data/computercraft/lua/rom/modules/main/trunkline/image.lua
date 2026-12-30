-- Trunkline: nfp and bimg pictures from untrusted servers. They are parsed as data with fixed size limits:
-- nothing is ever loaded as Lua.
local image = {}

image.MAX_BYTES = 65536
image.MAX_WIDTH = 164
image.MAX_HEIGHT = 81
image.MAX_PIXELS = 164 * 81
image.MAX_DEPTH = 6

local function invalid(message) return nil, "invalid", message end

--- "nfp" or "bimg" for a content type or path, or nil.
function image.kind(contentType, path)
  if contentType == "image/nfp" then return "nfp" end
  if contentType == "image/bimg" then return "bimg" end
  local extension = tostring(path or ""):lower():match("%.(%a+)$")
  if extension == "nfp" or extension == "bimg" then return extension end
end

-- A space in a colour string means "the page behind shows through".
function image.parseNfp(source)
  if #source > image.MAX_BYTES then return nil, "too_large", "image file is too large" end
  local rows, width = {}, 0
  for line in (source:gsub("\r", "") .. "\n"):gmatch("([^\n]*)\n") do
    if #line > image.MAX_WIDTH then return nil, "too_large", "image is too wide" end
    rows[#rows + 1] = line:lower():gsub("[^0-9a-f]", " ")
    width = math.max(width, #line)
    if #rows > image.MAX_HEIGHT + 1 then return nil, "too_large", "image is too tall" end
  end
  while #rows > 0 and rows[#rows]:match("^ *$") do rows[#rows] = nil end
  if #rows > image.MAX_HEIGHT then return nil, "too_large", "image is too tall" end
  if #rows == 0 or width == 0 then return invalid("empty image") end
  local out = {}
  for i, line in ipairs(rows) do
    local bg = line .. (" "):rep(width - #line)
    out[i] = { text = (" "):rep(width), fg = ("0"):rep(width), bg = bg }
  end
  return { width = width, height = #out, rows = out }
end

-- The subset of textutils.serialise output a bimg needs: tables, strings, numbers and booleans.
local function parseLiteral(source)
  local position, count = 1, 0

  local function skip()
    while true do
      position = source:match("^%s*()", position)
      if source:sub(position, position + 1) ~= "--" then return end
      position = source:match("^[^\n]*()", position)
    end
  end

  local escapes = { n = "\n", t = "\t", r = "\r", a = "\a", b = "\b", f = "\f", v = "\v",
    ['"'] = '"', ["'"] = "'", ["\\"] = "\\", ["\n"] = "\n" }

  local function text()
    local quote = source:sub(position, position)
    position = position + 1
    local parts = {}
    while true do
      local at = source:find("[\\\"'\n]", position)
      if not at then error("unfinished string", 0) end
      parts[#parts + 1] = source:sub(position, at - 1)
      local char = source:sub(at, at)
      position = at + 1
      if char == quote then return table.concat(parts) end
      if char == "\n" then error("unfinished string", 0) end
      if char == "\\" then
        local digits = source:match("^%d%d?%d?", position)
        local hex = source:match("^x(%x%x)", position)
        if digits then
          local code = tonumber(digits)
          if code > 255 then error("bad escape", 0) end
          parts[#parts + 1] = string.char(code)
          position = position + #digits
        elseif hex then
          parts[#parts + 1] = string.char(tonumber(hex, 16))
          position = position + 3
        else
          local escaped = escapes[source:sub(position, position)]
          if not escaped then error("bad escape", 0) end
          parts[#parts + 1] = escaped
          position = position + 1
        end
      else
        parts[#parts + 1] = char
      end
    end
  end

  local function value(depth)
    count = count + 1
    if count > 20000 then error("too many values", 0) end
    skip()
    local char = source:sub(position, position)
    if char == '"' or char == "'" then return text() end
    if char == "{" then
      if depth >= image.MAX_DEPTH then error("too deeply nested", 0) end
      position = position + 1
      local out, index = {}, 1
      while true do
        skip()
        if source:sub(position, position) == "}" then
          position = position + 1
          return out
        end
        local key
        if source:sub(position, position) == "[" then
          position = position + 1
          key = value(depth + 1)
          skip()
          if source:sub(position, position) ~= "]" then error("expected ]", 0) end
          position = position + 1
          skip()
          if source:sub(position, position) ~= "=" then error("expected =", 0) end
          position = position + 1
        else
          local name, after = source:match("^([%a_][%w_]*)%s*=()", position)
          if name then key, position = name, after end
        end
        local item = value(depth + 1)
        if key == nil then key, index = index, index + 1 end
        if key ~= key then error("bad key", 0) end
        out[key] = item
        skip()
        local separator = source:sub(position, position)
        if separator == "," or separator == ";" then
          position = position + 1
        elseif separator ~= "}" then
          error("expected , or }", 0)
        end
      end
    end
    local word = source:match("^%a+", position)
    if word == "true" or word == "false" then
      position = position + #word
      return word == "true"
    end
    local number = source:match("^%-?[%d%.]+[eE]?[%+%-]?%d*", position)
    if number and tonumber(number) then
      position = position + #number
      return tonumber(number)
    end
    error("unexpected input", 0)
  end

  local result = value(0)
  skip()
  if position <= #source then error("trailing input", 0) end
  return result
end

--- The first frame of a bimg file.
function image.parseBimg(source)
  if #source > image.MAX_BYTES then return nil, "too_large", "image file is too large" end
  local ok, data = pcall(parseLiteral, source)
  if not ok then return invalid("not a bimg file: " .. tostring(data)) end
  local frame = type(data) == "table" and data[1]
  if type(frame) ~= "table" or #frame == 0 then return invalid("the image has no frame") end
  if #frame > image.MAX_HEIGHT then return nil, "too_large", "image is too tall" end
  local rows, width = {}, nil
  for i, line in ipairs(frame) do
    if type(line) ~= "table" then return invalid("bad image line") end
    local text, fg, bg = line[1], line[2], line[3]
    if type(text) ~= "string" or type(fg) ~= "string" or type(bg) ~= "string"
        or #fg ~= #text or #bg ~= #text then
      return invalid("bad image line")
    end
    width = width or #text
    if #text ~= width then return invalid("lines of different length") end
    if width > image.MAX_WIDTH then return nil, "too_large", "image is too wide" end
    rows[i] = {
      text = (text:gsub("[%z\t\n\r]", " ")),
      fg = fg:lower():gsub("[^0-9a-f]", " "),
      bg = bg:lower():gsub("[^0-9a-f]", " "),
    }
  end
  if width == 0 then return invalid("empty image") end
  return { width = width, height = #rows, rows = rows }
end

--- Parse by kind ("nfp" or "bimg").
function image.parse(kind, source)
  if kind == "nfp" then return image.parseNfp(source) end
  if kind == "bimg" then return image.parseBimg(source) end
  return invalid("unknown image type")
end

-- Greyscale terminals have black, grey, light grey and white only.
local greys = { ["0"] = "0", ["1"] = "8", ["2"] = "8", ["3"] = "8", ["4"] = "0", ["5"] = "8", ["6"] = "0",
  ["7"] = "7", ["8"] = "8", ["9"] = "7", a = "7", b = "7", c = "7", d = "7", e = "7", f = "f" }

--- One row as term.blit arguments: transparent cells take `page` (a hex digit), and greyscale terminals get
-- greys, with text kept readable against its background.
function image.blitRow(row, width, page, colour)
  local text = row.text:sub(1, width)
  local fg, bg = {}, {}
  for i = 1, #text do
    local f, b = row.fg:sub(i, i), row.bg:sub(i, i)
    if f == " " then f = "0" end
    if b == " " then b = page end
    if not colour then
      f, b = greys[f] or "0", greys[b] or "f"
      if f == b and text:sub(i, i) ~= " " then f = (b == "0" or b == "8") and "f" or "0" end
    end
    fg[i], bg[i] = f, b
  end
  return text, table.concat(fg), table.concat(bg)
end

return image
