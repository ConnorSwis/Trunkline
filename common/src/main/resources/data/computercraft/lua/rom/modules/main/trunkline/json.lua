-- Trunkline: bounded JSON for wire messages (docs/protocols/basics.md). Strings are UTF-8.
local json = {}

json.MAX_DEPTH = 16
json.emptyArray = textutils.empty_json_array
--- An array value which stays an array when empty.
function json.array(list)
  if list == nil or next(list) == nil then return textutils.empty_json_array end
  return list
end

function json.encode(value)
  local ok, result = pcall(textutils.serialiseJSON, value, { unicode_strings = true })
  if not ok then return nil, "invalid", "value cannot be encoded as JSON" end
  return result
end

local function depthWithin(text, max)
  local depth, position = 0, 1
  while true do
    local at = text:find('["%[%]{}]', position)
    if not at then return true end
    local char = text:sub(at, at)
    position = at + 1
    if char == '"' then
      while true do
        local q = text:find('["\\]', position)
        if not q then return false end
        if text:sub(q, q) == '"' then
          position = q + 1
          break
        end
        position = q + 2
      end
    elseif char == "{" or char == "[" then
      depth = depth + 1
      if depth > max then return false end
    else
      depth = depth - 1
    end
  end
end

--- Decode an object or array of at most maxBytes and MAX_DEPTH levels.
function json.decode(text, maxBytes)
  if type(text) ~= "string" then return nil, "invalid", "not a string" end
  if #text > (maxBytes or 65536) then return nil, "too_large", "message too large" end
  if not text:match("^%s*[%[{]") or not depthWithin(text, json.MAX_DEPTH) then
    return nil, "invalid", "malformed JSON"
  end
  -- Without this option every [] decodes to the one shared textutils.empty_json_array table.
  local ok, value = pcall(textutils.unserialiseJSON, text, { parse_empty_array = false })
  if not ok or type(value) ~= "table" then return nil, "invalid", "malformed JSON" end
  return value
end

return json
