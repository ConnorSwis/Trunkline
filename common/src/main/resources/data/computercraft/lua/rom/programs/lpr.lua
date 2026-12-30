-- lpr: print a file on a computer which runs printd.
local ui = require("trunkline.ui")

local argv, flags = ui.args({ ... }, { copies = true, title = true, account = true, ref = true })
if flags.help or #argv == 0 then
  print("Usage:")
  print(" lpr <printer> <file>")
  print("  --copies <1-4>")
  print("  --title <words>")
  print("  --account <name>")
  print("  --hold")
  print("  --ref <word>")
  print(" lpr status <printer>")
  print(" lpr quote <printer>")
  print("  <file>")
  print(" lpr job <printer> <id>")
  print(" lpr cancel <printer> <id>")
  print(" lpr release <printer> <id>")
  return
end
if not ui.requireNetwork() then return end
local printing = require("trunkline.print")

local function options()
  if not flags.account then return {} end
  write("Password: ")
  return { account = flags.account, password = read("*") }
end

local function failed(code, message)
  ui.fail(tostring(message), code, "lpr status <printer>")
end

local function readFile(name, usage)
  local path = name and shell.resolve(name)
  if not path or not fs.exists(path) or fs.isDir(path) then
    ui.fail("no such file", "not_found", usage)
    return nil
  end
  local handle = fs.open(path, "r")
  local text = handle.readAll() or ""
  handle.close()
  return text, fs.getName(path)
end

local command, printer, id = argv[1], argv[2], argv[3]
if command == "status" then
  local status, code, message = printing.status(printer)
  if not status then return failed(code, message) end
  print(ui.toDisplay(status.name))
  print("Printers " .. status.printers .. ", queue " .. status.queue)
  print("Paper " .. status.paper .. ", ink " .. status.ink)
  if status.price then
    print("Price " .. status.price .. " a page, paid to the owner")
  end
elseif command == "quote" then
  local text = readFile(argv[3], "lpr quote <printer> <file>")
  if not text then return end
  local quote, code, message = printing.quote(printer, { text = text, copies = tonumber(flags.copies) })
  if not quote then return failed(code, message) end
  print("Sheets " .. quote.sheets)
  print(quote.total == 0 and "Free" or ("Costs " .. quote.total))
elseif command == "release" then
  local state, code, message = printing.release(printer, id, options())
  if not state then return failed(code, message) end
  print("Released: " .. state)
elseif command == "job" then
  local job, code, message = printing.job(printer, id, options())
  if not job then return failed(code, message) end
  print(job.state .. (job.reason and (": " .. ui.toDisplay(job.reason)) or ""))
  print("Printed " .. job.printed .. " of " .. job.pages)
  if job.total and job.total > 0 then print("Charged " .. job.charged .. " of " .. job.total) end
  if job.unsure then print("One page may not have come out; it was not charged.") end
elseif command == "cancel" then
  local ok, code, message = printing.cancel(printer, id, options())
  if not ok then return failed(code, message) end
  print("Cancelled.")
else
  local text, name = readFile(argv[2], "lpr <printer> <file>")
  if not text then return end
  local job, state, message = printing.submit(command, { title = flags.title or name, text = text,
    copies = tonumber(flags.copies), ref = flags.ref, hold = flags.hold and true or nil }, options())
  if not job then return failed(state, message) end
  print("Queued as " .. job)
  if state == "held" then print("lpr release " .. command .. " " .. job) end
  print("lpr job " .. command .. " " .. job)
end
