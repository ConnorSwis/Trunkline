-- The completeness and example-value checks of the API reference (docs/api). API_JSON holds api.json,
-- EXAMPLES_JSON holds examples.json.
-- Each fault found is reported to the Java harness as fault001, fault002, ...
local api = assert(textutils.unserialiseJSON(API_JSON))
-- The modules of examples/ (docs/api/examples) are named by their whole require name.
for _, entry in ipairs(assert(textutils.unserialiseJSON(EXAMPLES_JSON)).entries) do
  api.entries[#api.entries + 1] = entry
end
local faults = 0
local function fault(text)
  faults = faults + 1
  harness.put(("fault%03d"):format(faults), text)
end

local types = {}
for _, entry in ipairs(api.entries) do
  for _, cls in ipairs(entry.classes) do types[cls.name] = cls end
  for _, alias in ipairs(entry.aliases) do types[alias.name] = alias end
end

-- Cuts a type at its top level: "a|b<c|d>" at "|" gives "a" and "b<c|d>".
local function cut(text, separator)
  local parts, depth, start = {}, 0, 1
  for i = 1, #text do
    local c = text:sub(i, i)
    if c == "<" or c == "(" or c == "{" then depth = depth + 1
    elseif c == ">" or c == ")" or c == "}" then depth = depth - 1
    elseif c == separator and depth == 0 then
      parts[#parts + 1] = text:sub(start, i - 1)
      start = i + 1
    end
  end
  parts[#parts + 1] = text:sub(start)
  for i, part in ipairs(parts) do parts[i] = part:match("^%s*(.-)%s*$") end
  return parts
end

local function fieldsOf(cls, into)
  for _, parent in ipairs(cls.parents) do fieldsOf(types[parent], into) end
  for _, field in ipairs(cls.fields) do into[field.name] = field end
  return into
end

-- Why `value` is not of the type, or nil.
local function wrong(value, kind, at)
  if kind:sub(1, 4) == "fun(" then
    if type(value) == "function" then return nil end
    return at .. " is no function"
  end
  local optional = kind:sub(-1) == "?"
  if optional then
    if value == nil then return nil end
    kind = kind:sub(1, -2)
  end
  local choices = cut(kind, "|")
  if #choices > 1 then
    for _, choice in ipairs(choices) do
      if not wrong(value, choice, at) then return nil end
    end
    return at .. " is none of " .. kind
  end
  if kind:sub(-2) == "[]" then
    if type(value) ~= "table" then return at .. " is no list" end
    local count = 0
    for _ in pairs(value) do count = count + 1 end
    for i = 1, count do
      local why = wrong(value[i], kind:sub(1, -3), at .. "[" .. i .. "]")
      if why then return why end
    end
    return nil
  end
  if kind == "any" then return nil end
  if kind == "integer" then
    if type(value) == "number" and value % 1 == 0 then return nil end
    return at .. " is no integer"
  end
  if kind == "string" or kind == "number" or kind == "boolean" or kind == "table" or kind == "function"
      or kind == "nil" or kind == "thread" or kind == "userdata" then
    if type(value) == kind then return nil end
    return at .. " is " .. type(value) .. ", not " .. kind
  end
  if kind == "true" or kind == "false" then
    if value == (kind == "true") then return nil end
    return at .. " is not " .. kind
  end
  local literal = kind:match('^"(.*)"$')
  if literal then
    if value == literal then return nil end
    return at .. " is not " .. kind
  end
  if kind:sub(1, 6) == "table<" then
    if type(value) ~= "table" then return at .. " is no table" end
    local inner = cut(kind:sub(7, -2), ",")
    for key, one in pairs(value) do
      local why = wrong(key, inner[1], at .. " key") or wrong(one, inner[2], at .. "." .. tostring(key))
      if why then return why end
    end
    return nil
  end
  local declared = types[kind]
  if not declared then return at .. ": no type " .. kind end
  if declared.values then
    for _, one in ipairs(declared.values) do
      if value == one.value then return nil end
    end
    if #declared.values > 0 then return at .. " is not one of " .. kind end
    return wrong(value, declared.type, at)
  end
  if type(value) ~= "table" then return at .. " is no table" end
  local fields = fieldsOf(declared, {})
  for key in pairs(value) do
    if not fields[key] then return at .. "." .. tostring(key) .. " is not a field of " .. kind end
  end
  for name, field in pairs(fields) do
    local of = field.optional and field.type .. "?" or field.type
    local why = wrong(value[name], of, at .. "." .. name)
    if why then return why end
  end
  return nil
end

-- A table or object against the class which documents it, names and parameter counts, both ways.
local function compare(object, cls, label)
  if type(object) ~= "table" then return fault(label .. " is " .. type(object) .. ", not a table") end
  local functions, fields = {}, fieldsOf(cls, {})
  for _, f in ipairs(cls.functions) do functions[f.name] = f end
  local actual = {}
  local meta = getmetatable(object)
  if meta and type(meta.__index) == "table" then
    for key, value in pairs(meta.__index) do actual[key] = value end
  end
  for key, value in pairs(object) do actual[key] = value end
  for name, value in pairs(actual) do
    if type(name) ~= "string" or name:sub(1, 2) == "__" then -- not a name a program writes
    elseif functions[name] then
      local f = functions[name]
      local info = type(value) == "function" and debug.getinfo(value, "S")
      if not info then
        fault(label .. "." .. name .. " is documented as a function and is none")
      elseif info.what ~= "C" then
        local shape = debug.getinfo(value, "u")
        local count, vararg = f.method and 1 or 0, false
        for _, arg in ipairs(f.args) do
          if arg == "..." then vararg = true else count = count + 1 end
        end
        if shape.nparams ~= count or shape.isvararg ~= vararg then
          fault(("%s.%s takes %d parameters%s, documented %d%s"):format(label, name, shape.nparams,
            shape.isvararg and " and more" or "", count, vararg and " and more" or ""))
        end
      end
    elseif fields[name] then
      local why = wrong(value, fields[name].type, label .. "." .. name)
      if why then fault(why) end
    else
      fault(label .. "." .. name .. " exists and is not documented")
    end
  end
  for name in pairs(functions) do
    if actual[name] == nil then fault(label .. "." .. name .. " is documented and does not exist") end
  end
  for name, field in pairs(fields) do
    if actual[name] == nil and not field.optional then
      fault(label .. "." .. name .. " is documented and does not exist")
    end
  end
end

local checked = 0
for _, entry in ipairs(api.entries) do
  -- trunkline_sim exists only in game: ApiPeripheralTest compares it with its Java class.
  if (entry.kind == "module" or entry.kind == "global") and entry.name ~= "trunkline_sim" then
    local full = (entry.kind == "module" and not entry.example) and "trunkline." .. entry.name or entry.name
    local found, value = pcall(function()
      if entry.kind == "module" then return require(full) end
      return assert(load("return " .. full, "=global", "t", _ENV))()
    end)
    if not found then
      fault(full .. " does not load: " .. tostring(value))
    elseif not types[full] then
      fault(full .. " has no class of its own name")
    else
      compare(value, types[full], entry.name)
      checked = checked + 1
      for _, cls in ipairs(entry.classes) do
        if cls.probe ~= "" then
          local made, object = pcall(function()
            return assert(load("return " .. cls.probe, "=probe", "t", _ENV))()
          end)
          if made and object ~= nil then
            compare(object, cls, cls.name)
          else
            fault(cls.name .. ": the Probe line gives nothing: " .. tostring(object))
          end
        end
      end
    end
  end
  for _, cls in ipairs(entry.classes) do
    if cls.example ~= "" then
      local loaded, value = pcall(function() return assert(load("return " .. cls.example, "=example", "t", {}))() end)
      if not loaded then
        fault(cls.name .. ": the Example is not a Lua value: " .. tostring(value))
      else
        local why = wrong(value, cls.name, cls.name)
        if why then fault("Example of " .. why) end
      end
    end
  end
end
harness.put("checked", checked)
