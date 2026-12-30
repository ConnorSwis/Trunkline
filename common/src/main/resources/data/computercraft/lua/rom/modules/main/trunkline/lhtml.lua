-- Trunkline: pages with Lua run on the server (*.lhtml). <?lua code ?>, <?= value ?> (escaped), <?raw value ?>.
-- A page is compiled from a file of the site and nothing else: a visitor's input is only ever a value, never code.
-- Templates run with everything the server computer can do, like the applications under app/.
local lhtml = {}

lhtml.MAX_OUTPUT = 262144
lhtml.MAX_TEMPLATE = 131072
lhtml.MAX_DEPTH = 8

-- The "?>" which closes a tag starting at `at`, skipping Lua strings and comments. Returns the last position
-- of the code and the position of "?>".
local function findEnd(source, at)
  local i = at
  while true do
    local s = source:find("[?\"'%-%[]", i)
    if not s then return nil end
    local c = source:sub(s, s)
    if c == "?" then
      if source:sub(s + 1, s + 1) == ">" then return s - 1, s end
      i = s + 1
    elseif c == '"' or c == "'" then
      local j = s + 1
      while j <= #source do
        local d = source:sub(j, j)
        if d == c or d == "\n" then break end
        j = j + (d == "\\" and 2 or 1)
      end
      i = j + 1
    elseif c == "-" and source:sub(s + 1, s + 1) == "-" then
      local eq = source:match("^%[(=*)%[", s + 2)
      if eq then
        local close = source:find("]" .. eq .. "]", s + 4, true)
        i = close and close + #eq + 2 or #source + 1
      else
        local newline = source:find("\n", s + 2, true)
        local close = source:find("?>", s + 2, true)
        -- The comment is left out: it would swallow what is compiled after it.
        if close and (not newline or close < newline) then return s - 1, close end
        i = newline or #source + 1
      end
    elseif c == "[" then
      local eq = source:match("^%[(=*)%[", s)
      if eq then
        local close = source:find("]" .. eq .. "]", s + 2, true)
        i = close and close + #eq + 2 or #source + 1
      else
        i = s + 1
      end
    else
      i = s + 1
    end
  end
end

local function newlines(text)
  return select(2, text:gsub("\n", ""))
end

--- The Lua source of a template, or nil and a message "name:line: why". Line numbers are those of the template.
function lhtml.translate(source, name)
  local out = { "local _ENV = ...; " }
  local position = 1
  local function text(value)
    if value == "" then return end
    local quoted = ("%q"):format(value):gsub("\\\n", "\\n")
    out[#out + 1] = "__w(" .. quoted .. ");" .. ("\n"):rep(newlines(value))
  end
  while true do
    local open, after, kind = nil, nil, nil
    local at = position
    while true do
      local s = source:find("<?", at, true)
      if not s then break end
      if source:sub(s + 2, s + 2) == "=" then
        open, after, kind = s, s + 3, "="
      elseif source:match("^lua%f[%s?]", s + 2) then
        open, after, kind = s, s + 5, "lua"
      elseif source:match("^raw%f[%s]", s + 2) then
        open, after, kind = s, s + 5, "raw"
      end
      if open then break end
      at = s + 2
    end
    if not open then
      text(source:sub(position))
      break
    end
    text(source:sub(position, open - 1))
    local last, close = findEnd(source, after)
    if not close then
      return nil, ("%s:%d: a <? tag is never closed with ?>"):format(name, newlines(source:sub(1, open)) + 1)
    end
    local code = source:sub(after, last)
    local skipped = newlines(source:sub(last + 1, close - 1))
    if kind == "lua" then
      out[#out + 1] = code .. " ;"
    else
      out[#out + 1] = (kind == "=" and "__w(__e(" or "__w((") .. code .. "));"
    end
    out[#out + 1] = ("\n"):rep(skipped)
    position = close + 2
  end
  return table.concat(out)
end

function lhtml.compile(source, name)
  local translated, problem = lhtml.translate(source, name)
  if not translated then return nil, problem end
  return load(translated, "@" .. name, "t", _ENV)
end

---------------------------------------------------------------------------- rendering
local Engine = {}
Engine.__index = Engine

--- Templates of the site in `root`. globals: what pages see besides the usual Lua, such as require.
function lhtml.new(root, globals)
  return setmetatable({ root = fs.combine(root), globals = setmetatable(globals or {}, { __index = _G }),
    cache = {} }, Engine)
end

-- The file of a template name, which can never leave the site directory.
function Engine:path(name)
  if type(name) ~= "string" or name:find("\\", 1, true) then return nil end
  local segments = require("trunkline.http").safeSegments("/" .. name:gsub("^/", ""))
  if not segments or #segments == 0 then return nil end
  if segments[1]:lower() == "app" then return nil end
  local relative = table.concat(segments, "/")
  local lower = relative:lower()
  if not (lower:match("%.lhtml$") or lower:match("%.html$")) then return nil end
  local path = fs.combine(self.root, relative)
  if not fs.exists(path) or fs.isDir(path) then return nil end
  return path, relative
end

function Engine:exists(name)
  return self:path(name) ~= nil
end

-- A compiled template, or for .html its text. Read again when the file has changed.
function Engine:load(name)
  local path, relative = self:path(name)
  if not path then error("there is no template " .. tostring(name), 0) end
  local attributes = fs.attributes(path)
  local stamp = attributes.modified .. ":" .. attributes.size
  local cached = self.cache[relative]
  if cached and cached.stamp == stamp then return cached.value end
  if attributes.size > lhtml.MAX_TEMPLATE then error(relative .. " is too large", 0) end
  local handle = assert(fs.open(path, "rb"))
  local source = handle.readAll() or ""
  handle.close()
  local value = source
  if relative:lower():match("%.lhtml$") then
    local problem
    value, problem = lhtml.compile(source, relative)
    if not value then error(problem, 0) end
  end
  self.cache[relative] = { stamp = stamp, value = value }
  return value
end

local function render(engine, name, vars, content)
  local escape = require("trunkline.http").escapeHtml
  local out, size, depth, wrap = {}, 0, 0, nil

  local function write(value)
    if value == nil then return end
    value = tostring(value)
    size = size + #value
    if size > lhtml.MAX_OUTPUT then error("the page is larger than " .. lhtml.MAX_OUTPUT .. " bytes", 0) end
    out[#out + 1] = value
  end

  local base = setmetatable({}, { __index = engine.globals })
  base.__w = write
  base.__e = function(value) return value == nil and "" or escape(tostring(value)) end
  base.e = base.__e
  base.write = function(value) write(base.__e(value)) end

  local function run(template, env)
    local value = engine:load(template)
    if type(value) == "string" then return write(value) end
    depth = depth + 1
    if depth > lhtml.MAX_DEPTH then error("templates include each other too deeply", 0) end
    value(env)
    depth = depth - 1
  end

  local current
  base.include = function(template, locals)
    local outer = current
    current = setmetatable(locals or {}, { __index = outer })
    run(template, current)
    current = outer
  end
  base.layout = function(template, locals)
    wrap = { template, locals }
  end

  current = setmetatable({}, { __index = base })
  for key, value in pairs(vars or {}) do current[key] = value end
  if content then
    current.content = content
    run(name, current)
  else
    run(name, current)
  end

  local layers = 0
  while wrap do
    layers = layers + 1
    if layers > lhtml.MAX_DEPTH then error("layouts wrap each other too deeply", 0) end
    local template, locals = wrap[1], wrap[2]
    wrap = nil
    local inner = table.concat(out)
    out, size = {}, 0
    current = setmetatable(locals or {}, { __index = current })
    current.content = inner
    run(template, current)
  end
  return table.concat(out)
end

--- The text of a page. Raises on a mistake in a template, with its name and line.
function Engine:render(name, vars)
  return render(self, name, vars)
end

--- `body` inside a layout template, which writes it with <?raw content ?>.
function Engine:wrap(template, body, vars)
  return render(self, template, vars, body)
end

--- Every template and application file of a site which does not compile, as a list of messages.
function lhtml.check(root)
  local problems, count = {}, 0
  local function walk(dir, inApp, depth)
    for _, name in ipairs(fs.list(dir)) do
      local path = fs.combine(dir, name)
      local relative = path:sub(#fs.combine(root) + 1):gsub("^/", "")
      if fs.isDir(path) then
        if depth < 8 then walk(path, inApp or (depth == 0 and name == "app"), depth + 1) end
      elseif name:lower():match("%.lhtml$") or inApp and name:match("%.lua$") then
        count = count + 1
        local handle = assert(fs.open(path, "rb"))
        local source = handle.readAll() or ""
        handle.close()
        local ok, problem
        if name:match("%.lua$") then
          ok, problem = load(source, "@" .. relative, "t", _ENV)
        else
          ok, problem = lhtml.compile(source, relative)
        end
        if not ok then problems[#problems + 1] = tostring(problem) end
      end
    end
  end
  if fs.isDir(root) then walk(fs.combine(root), false, 0) end
  return problems, count
end

return lhtml
