-- show: draws a page of /www on the monitor at the computer's right, with the browser's address line and no
-- status line. For the website's picture: trunkline.html draws it, as the browser does.
local html = require("trunkline.html")
local image = require("trunkline.image")
local function read(path)
  local file = fs.open(path, "r")
  local text = file.readAll()
  file.close()
  return text
end
local screen = peripheral.wrap("right")
screen.setTextScale(1)
local old = term.redirect(screen)
local width, height = term.getSize()
local page = html.layout(read("/www/monitor.html"), width, { ["farm.nfp"] = image.parse("nfp", read("/www/farm.nfp")) })
html.render(page, 2, height - 1, 0, {})
term.setCursorPos(1, 1)
term.setBackgroundColour(colours.blue)
term.setTextColour(colours.white)
term.clearLine()
term.write("< >  https://acme.craft")
term.redirect(old)
