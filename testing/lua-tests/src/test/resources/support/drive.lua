-- Drives an interactive program: it runs in a window while a script reads that window and sends input.
function drive(args, script, size)
  local net = require("trunkline.net")
  local old = term.current()
  local width, height = term.getSize()
  if size then width, height = size[1], size[2] end
  local win = window.create(old, 1, 1, width, height, true)
  local screen = { win = win }

  function screen.text()
    local lines = {}
    local target = screen.target or win
    for y = 1, select(2, target.getSize()) do lines[y] = (target.getLine(y):gsub("%s+$", "")) end
    return table.concat(lines, "\n")
  end

  function screen.waitFor(needle, seconds)
    local deadline = os.clock() + (seconds or 30)
    while not screen.text():find(needle, 1, true) do
      if os.clock() > deadline then
        error("never showed '" .. needle .. "':\n" .. screen.text(), 2)
      end
      sleep(0.1)
    end
  end

  -- Column and row of a piece of text.
  function screen.find(needle)
    local y = 0
    for line in (screen.text() .. "\n"):gmatch("([^\n]*)\n") do
      y = y + 1
      local x = line:find(needle, 1, true)
      if x then return x, y end
    end
    error("not on screen: " .. needle .. "\n" .. screen.text(), 2)
  end

  function screen.char(c)
    os.queueEvent("char", c)
    sleep(0.3)
  end

  function screen.paste(text)
    os.queueEvent("paste", text)
    sleep(0.2)
  end

  function screen.key(name, times)
    for _ = 1, times or 1 do
      os.queueEvent("key", keys[name], false)
      sleep(0.2)
    end
  end

  -- Answer a read() prompt.
  function screen.answer(prompt, text)
    screen.waitFor(prompt)
    if text and text ~= "" then screen.paste(text) end
    screen.key("enter")
  end

  local ok, err = true, nil
  parallel.waitForAny(
    function()
      term.redirect(win)
      shell.run(table.unpack(args))
      screen.exited = true
      if not screen.expectExit then sleep(1) end
    end,
    function()
      ok, err = pcall(script, screen)
    end)
  term.redirect(old)
  if not ok then error(err, 0) end
  return screen.text()
end

--- What a program prints, on a tall narrow window so that nothing scrolls away.
function output(...)
  local old = term.current()
  local win = window.create(old, 1, 1, (term.getSize()), 200, false)
  term.redirect(win)
  local ran, ok = pcall(shell.run, ...)
  term.redirect(old)
  local lines = {}
  for y = 1, 200 do
    local line = win.getLine(y):gsub("%s+$", "")
    if line ~= "" then lines[#lines + 1] = line end
  end
  assert(ran, ok)
  return table.concat(lines, "\n")
end

function contains(text, needle)
  if not text:find(needle, 1, true) then error("missing '" .. needle .. "' in:\n" .. text, 2) end
end

function waitUntil(what, check, seconds)
  local deadline = os.clock() + (seconds or 30)
  while not check() do
    if os.clock() > deadline then error("gave up waiting for " .. what, 2) end
    sleep(0.2)
  end
end
