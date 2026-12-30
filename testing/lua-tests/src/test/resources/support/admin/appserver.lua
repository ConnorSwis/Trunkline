-- webd with pictures, forms and error pages, beside the shipped examples.
assert(trunkline.configure("eth0", { mode = "static", address = SELF .. "/24", gateway = GW_EAST,
  dns = { RESOLVER } }))
shell.run("domain", "register", "srv.craft")
shell.run("domain", "set", "srv.craft", "@", "A", SELF)

local function put(path, text)
  local h = assert(fs.open(path, "wb"))
  h.write(text)
  h.close()
end

put("/www/index.html", [[<title>Gallery</title><h1>Gallery</h1><img src="flag.nfp" alt="flag">
<img src="/logo.bimg" alt="logo"><img src="bad.bimg" alt="broken"><p><a href="/form">The form</a></p>]])
put("/www/flag.nfp", "eeeebbbb\neeeebbbb\n")
put("/www/logo.bimg", textutils.serialise({ { { "LOGO", "0000", "dddd" } }, version = "1.0.0", animated = false }))
put("/www/bad.bimg", "(function() while true do end end)()")
put("/www/errors/404.html", "<title>Lost</title><h1>CUSTOM-404</h1>")
put("/www/app/form.lua", [[
local http = require("trunkline.http")
return function(request, response)
  local seen = request.cookies.visitor and "yes" or "no"
  response:setCookie("visitor", "1", { maxAge = 600 })
  response:write("<title>Form</title><p>cookie=", seen, "</p>")
  if request.method == "POST" then
    local f = request.form
    response:write("<p>text=", http.escapeHtml((f.text or ""):gsub("\n", "/")), "</p><p>size=",
      tostring(f.size), " colour=", tostring(f.colour), " agree=", tostring(f.agree), "</p>")
    return
  end
  response:write('<form method="post"><textarea name="text" rows="3" cols="18"></textarea>',
    '<p><input type="radio" name="size" value="small" checked> small ',
    '<input type="radio" name="size" value="big"> big</p>',
    '<p><select name="colour"><option>red</option><option>green</option></select></p>',
    '<p><input type="checkbox" name="agree"> agree</p><input type="submit" value="Send"></form>')
end
]])

put("/www/app/search.lua", [[
local http = require("trunkline.http")
return function(request, response)
  response:write("<title>Search</title><p>asked=", http.escapeHtml(request.query.q or "nothing"), "</p><p>lang=",
    http.escapeHtml(request.query.lang or "none"), " stale=", tostring(request.query.stale), "</p>",
    '<form method="get" action="/search?stale=1#top"><input type="hidden" name="lang" value="en">',
    '<p><input name="q"></p><input type="submit" value="Find"></form>')
end
]])

put("/etc/webd.cfg", textutils.serialise({ port = 80, default = { root = "/www" },
  rate = { requests = 40, per = 300 } }))

local examples = "/rom/examples/snippets/"
parallel.waitForAll(
  function() shell.run("webd") end,
  function() shell.run(examples .. "members.lua") end,
  function() shell.run(examples .. "serve_page.lua") end,
  function() shell.run(examples .. "chat_bot.lua") end,
  function() shell.run(examples .. "send_message.lua", "listen") end)
