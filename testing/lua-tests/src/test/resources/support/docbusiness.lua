-- Runs the bank and the toll bridge printed in docs/BUSINESS.md: pretend certificate, web server and scheduler,
-- the real books, payment module and passes. What a test wants to see is put under <name>.<key>.
function business(name, source, lines, after)
  local handlers, spawned, said = nil, {}, {}
  local fakes = {
    ["trunkline.secure"] = { loadCert = function() return {} end },
    ["trunkline.http"] = setmetatable({ server = function(options)
      handlers = options.default.handlers
      return { start = function() return true end }
    end }, { __index = require("trunkline.http") }),
    ["trunkline.net"] = { scheduler = function()
      return { spawn = function(_, run) spawned[#spawned + 1] = run end, run = function() end }
    end },
  }
  local env = setmetatable({
    package = { path = "" },
    require = function(module) return fakes[module] or require(module) end,
    read = function() return table.remove(lines, 1) or error("end of typing", 0) end,
    write = function() end,
    print = function(text) said[#said + 1] = tostring(text) end,
    redstone = { setOutput = function() end },
  }, { __index = _ENV })
  local ok, problem = pcall(assert(load(source, "@" .. name, "t", env)))
  if ok then
    -- The console is the last thing the program starts; it runs until the typing ends.
    local _, stopped = pcall(spawned[#spawned])
    if not tostring(stopped):find("end of typing", 1, true) then ok, problem = false, stopped end
  end
  harness.put(name .. ".ran", ok and "ok" or tostring(problem))
  harness.put(name .. ".said", table.concat(said, "|"))
  if ok and after then
    local did, why = pcall(after, handlers)
    if not did then harness.put(name .. ".ran", tostring(why)) end
  end
end
