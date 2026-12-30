-- Writes packs of files ({name, root, files = {{path, text}}, next}) to this computer. A file which is
-- there and differs is the player's: it is kept unless they say otherwise. Nothing is started.
local function install(packs)
  local function fail(text) printError(text) return false end
  if not trunkline then
    return fail("Trunkline is not installed here. These examples need the Trunkline mod.")
  end

  local function contents(path)
    local file, why = fs.open(path, "rb")
    if not file then return nil, why end
    local text = file.readAll() or ""
    file.close()
    return text
  end
  local function cost(length) return math.max(500, length) end

  local writes, kept, replaceAll = {}, 0, false
  for _, pack in ipairs(packs) do
    for _, each in ipairs(pack.files) do
      local path = "/" .. fs.combine(pack.root, each[1])
      local item = { path = path, text = each[2] }
      if fs.isDir(path) then
        return fail(path .. " is a folder, a file goes there. Nothing was changed.")
      elseif fs.exists(path) then
        local old, why = contents(path)
        if not old then return fail("Cannot read " .. path .. ": " .. tostring(why) .. ". Nothing was changed.") end
        if old == item.text then
          item = nil
        else
          item.old = #old
          if not replaceAll then
            print(path .. " differs from the example.")
            write("Keep yours? Enter=keep, r=replace, a=replace all: ")
            local answer = (read() or ""):lower():match("^%s*(%a?)")
            if answer == "a" then replaceAll = true
            elseif answer ~= "r" then item, kept = nil, kept + 1 end
          end
        end
      end
      if item then writes[#writes + 1] = item end
    end
  end

  -- Room, per drive, before anything is written. A replaced file is there twice for a moment.
  local drives, folders = {}, {}
  for _, item in ipairs(writes) do
    local dir, new = fs.getDir(item.path), 0
    while dir ~= "" and not fs.exists(dir) do
      if not folders[dir] then folders[dir], new = true, new + 500 end
      dir = fs.getDir(dir)
    end
    if dir ~= "" and not fs.isDir(dir) then
      return fail("/" .. dir .. " is a file, a folder goes there. Nothing was changed.")
    end
    if fs.isReadOnly(item.path) then return fail(item.path .. " is read only. Nothing was changed.") end
    local drive = fs.getDrive(dir)
    local d = drives[drive] or { dir = dir, need = 0, spare = 0 }
    drives[drive] = d
    d.need = d.need + new + cost(#item.text) - (item.old and cost(item.old) or 0)
    if item.old then d.spare = math.max(d.spare, cost(item.old)) end
  end
  for _, d in pairs(drives) do
    local need, free = d.need + d.spare, fs.getFreeSpace(d.dir)
    if type(free) == "number" and need > free then
      return fail(("Not enough disk space: needs %d KB, %d KB free. Nothing was written.")
        :format(math.ceil(need / 1000), math.floor(free / 1000)))
    end
  end

  for i, item in ipairs(writes) do
    local part = item.path .. ".tkpart"
    local done, why = pcall(function()
      fs.makeDir(fs.getDir(item.path))
      local file = assert(fs.open(part, "wb"))
      file.write(item.text)
      file.close()
      if fs.exists(item.path) then fs.delete(item.path) end
      fs.move(part, item.path)
    end)
    if not done then
      pcall(fs.delete, part)
      printError("Could not write " .. item.path .. ": " .. tostring(why))
      return fail((i - 1) .. " of " .. #writes .. " files written. Fix it and run the same command again.")
    end
  end

  for _, pack in ipairs(packs) do print(pack.name .. " is in " .. pack.root) end
  print(("%d files written, %d of yours kept."):format(#writes, kept))
  print("Nothing was started. Next:")
  for _, pack in ipairs(packs) do
    for _, line in ipairs(pack.next) do print(" " .. line) end
  end
  return true
end
