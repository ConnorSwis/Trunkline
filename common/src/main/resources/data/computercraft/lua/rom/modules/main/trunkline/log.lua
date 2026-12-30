-- Trunkline: bounded rotating logs. A log takes at most about maxBytes * (keep + 1). Logs are disposable: on a
-- full disk the old generations go.
local log = {}

local Log = {}
Log.__index = Log

--- Options: maxBytes per file (16384), keep old files (2), echo to the screen (false).
function log.open(path, options)
  options = options or {}
  return setmetatable({
    path = path, maxBytes = options.maxBytes or 16384,
    keep = options.keep or 2, echo = options.echo or false, dropped = 0,
  }, Log)
end

function log.clean(text)
  return (tostring(text):gsub("[%z\1-\31\127]", "?"):sub(1, 512))
end

function Log:rotate()
  if self.keep == 0 then
    fs.delete(self.path)
    return
  end
  -- Also generations left from when more were kept.
  local stale = self.keep + 1
  while fs.exists(self.path .. "." .. stale) do
    fs.delete(self.path .. "." .. stale)
    stale = stale + 1
  end
  fs.delete(self.path .. "." .. self.keep)
  for i = self.keep - 1, 1, -1 do
    if fs.exists(self.path .. "." .. i) then fs.move(self.path .. "." .. i, self.path .. "." .. (i + 1)) end
  end
  if fs.exists(self.path) then
    -- CC refuses to move "x" straight to "x.1", so go by way of another name.
    local step = fs.combine(fs.getDir(self.path), ".rotate")
    fs.delete(step)
    fs.move(self.path, step)
    fs.move(step, self.path .. ".1")
  end
end

function Log:write(line)
  line = log.clean(line)
  if self.echo then print(line) end
  if not self.path then return true end
  local function append()
    local dir = fs.getDir(self.path)
    if dir ~= "" and not fs.exists(dir) then fs.makeDir(dir) end
    if fs.exists(self.path) and fs.getSize(self.path) + #line + 1 > self.maxBytes then self:rotate() end
    local handle = assert(fs.open(self.path, "a"))
    local written, problem = pcall(handle.write, line .. "\n")
    local closed = pcall(handle.close)
    assert(written and closed, problem)
  end
  local ok = pcall(append)
  if not ok then
    pcall(function()
      for i = 1, self.keep do fs.delete(self.path .. "." .. i) end
    end)
    ok = pcall(append)
  end
  if not ok then
    self.dropped = self.dropped + 1
    return nil, "limit", "cannot write the log"
  end
  return true
end

local function level(name)
  return function(self, message, ...)
    if select("#", ...) > 0 then message = message:format(...) end
    return self:write(("%d %s %s"):format(os.epoch("utc") / 1000, name, message))
  end
end

Log.info = level("INFO")
Log.warn = level("WARN")
Log.error = level("ERROR")

return log
