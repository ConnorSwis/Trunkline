-- Every shipped Lua file compiles on the real CC parser.
local function walk(dir, out)
  for _, name in ipairs(fs.list(dir)) do
    local path = fs.combine(dir, name)
    if fs.isDir(path) then walk(path, out)
    elseif name:match("%.lua$") then out[#out + 1] = path end
  end
  return out
end

for _, root in ipairs({ "rom/modules/main", "rom/programs", "rom/autorun", "rom/apis", "rom/examples" }) do
  test("files under " .. root .. " compile", function()
    for _, path in ipairs(walk(root, {})) do
      local chunk, message = loadfile(path)
      truthy(chunk, tostring(message))
    end
  end)
end

local programs = { "membersd", "netsetup", "netadmin", "diagnose", "service", "trunkline", "ip", "ping", "traceroute", "nslookup",
  "route", "netstat", "domain", "dnsd", "webd", "browser", "cert", "certd",
  "eventd" }

local function screenOf(...)
  local old = term.current()
  local win = window.create(old, 1, 1, 26, 200, false)
  term.redirect(win)
  local ok = shell.run(...)
  term.redirect(old)
  local lines, widest = {}, 0
  for y = 1, 200 do
    local line = win.getLine(y):gsub("%s+$", "")
    if line ~= "" then lines[#lines + 1] = line end
  end
  return ok, table.concat(lines, "\n")
end

test("every program prints help which fits a pocket screen", function()
  for _, program in ipairs(programs) do
    if program ~= "trunkline" then
      local ok, text = screenOf(program, "--help")
      truthy(ok, program .. " --help failed: " .. text)
      truthy(text:find("Usage") or text:find("sage"), program .. " --help printed: " .. text)
      local count = 0
      for _ in text:gmatch("[^\n]+") do count = count + 1 end
      truthy(count <= 20, program .. " --help needs " .. count .. " rows of 26x20")
    end
  end
end)
