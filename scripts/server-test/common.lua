-- Helpers shared by the two test computers.
-- The caller sets common.shell: a file loaded with dofile has no `shell` of its own.
local common = {}

function common.read(path)
  if not fs.exists(path) then return nil end
  local file = fs.open(path, "r")
  local text = file.readAll()
  file.close()
  return text
end

function common.write(path, text)
  local file = fs.open(path, "w")
  file.write(text)
  file.close()
end

function common.screen(win)
  local _, height = win.getSize()
  local lines = {}
  for y = 1, height do lines[y] = (win.getLine(y):gsub("%s+$", "")) end
  return (table.concat(lines, "\n"):gsub("%s+$", ""))
end

-- Run a shipped program in a window and return what is left on its screen.
function common.run(...)
  local old = term.current()
  local width, height = term.getSize()
  local win = window.create(old, 1, 1, width, height, true)
  term.redirect(win)
  local ok, err = pcall(common.shell.run, ...)
  term.redirect(old)
  assert(ok, err)
  return common.screen(win)
end

-- The ports and routes of the router this computer stands on, without counters or anything time dependent.
function common.router()
  local router = peripheral.find("trunkline_router")
  if not router then return nil end
  local ports, routes = {}, {}
  for _, port in ipairs(router.ports()) do
    if port.linked then ports[#ports + 1] = port.side .. " " .. tostring(port.address) end
  end
  for _, route in ipairs(router.routes()) do
    routes[#routes + 1] = route.source .. " " .. route.prefix
  end
  table.sort(ports)
  table.sort(routes)
  return { id = router.info().deviceId, ports = ports, routes = routes }
end

return common
