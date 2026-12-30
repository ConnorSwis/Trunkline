-- Lists the examples, or fetches the named ones (with what they need) and installs them.
-- BASE, CATALOG and install() are written around this by scripts/pastebin.py.
local byName = {}
for _, each in ipairs(CATALOG) do byName[each.name] = each end

local names = { ... }
if #names == 0 then
  local lines = { "Trunkline examples:" }
  for _, each in ipairs(CATALOG) do lines[#lines + 1] = each.name .. " - " .. each.line end
  lines[#lines + 1] = "Install: the same command, then names."
  textutils.pagedPrint(table.concat(lines, "\n"))
  return
end

local wanted, seen = {}, {}
local function want(name)
  if seen[name] then return true end
  local each = byName[name]
  if not each then
    printError("There is no example '" .. name .. "'. Run the command with no name for the list.")
    return false
  end
  seen[name] = true
  for _, need in ipairs(each.needs) do want(need) end
  wanted[#wanted + 1] = each
  return true
end
for _, name in ipairs(names) do
  if not want(name) then return end
end

if not trunkline then
  printError("Trunkline is not installed here. These examples need the Trunkline mod.")
  return
end
if not http then
  printError("The http API is off. Set http.enabled to true in CC: Tweaked's server config.")
  return
end

local got = {}
local function fetch(each)
  if got[each.code] then return got[each.code] end
  if not each.code then return nil, "it is not published yet." end
  local url = BASE .. textutils.urlEncode(each.code) .. "?cb=" .. ("%x"):format(math.random(0, 2 ^ 30))
  local response, why, refused = http.get(url)
  if not response then
    if refused then refused.close() end
    if tostring(why):find("not permitted", 1, true) then
      return nil, "this server's HTTP rules block pastebin.com."
    end
    return nil, tostring(why) .. ". The paste " .. each.code .. " may be gone, or pastebin.com is down."
  end
  local headers = response.getResponseHeaders()
  local kind = headers["Content-Type"] or headers["content-type"]
  local text = response.readAll()
  response.close()
  if not kind or not kind:find("^text/plain") then
    return nil, "Pastebin wants a captcha. Open https://pastebin.com/" .. each.code .. " in a web browser."
  end
  text = (text or ""):gsub("\r\n", "\n")
  if not text:find("^%-%- Trunkline example") then
    return nil, "paste " .. each.code .. " is not this example."
  end
  local run = load(text, "=" .. each.name, "t", _ENV)
  local ok, data = pcall(run or error, "--data")
  if not ok or type(data) ~= "table" then return nil, "paste " .. each.code .. " is damaged. Try again." end
  got[each.code] = data
  return data
end

local packs = {}
for _, each in ipairs(wanted) do
  print("Getting " .. each.name .. "...")
  local pack, why = fetch(each)
  if pack and each.shared then
    pack, why = pack[each.name], "paste " .. each.code .. " does not have it."
  end
  if not pack then
    printError("Could not get " .. each.name .. ": " .. why)
    printError("Nothing was written.")
    return
  end
  packs[#packs + 1] = pack
end
install(packs)
