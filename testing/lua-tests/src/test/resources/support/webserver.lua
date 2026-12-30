-- Sets up and runs the web server computer: registers its domains, writes its sites, starts webd.
assert(trunkline.configure("eth0", { mode = "static", address = WEB .. "/24", gateway = GW_EAST,
  dns = { RESOLVER } }))

local registry = require("trunkline.registry")

shell.run("domain", "register", "acme.craft")
shell.run("domain", "set", "acme.craft", "@", "A", WEB)
shell.run("domain", "set", "acme.craft", "www", "CNAME", "@")
shell.run("domain", "set", "acme.craft", "gone", "A", "10.200.0.9")
shell.run("domain", "register", "corp.net")
shell.run("domain", "ns", "corp.net", "ns.corp.net", NAMES)
local info = assert(registry.info("acme.craft"))
assert(#info.records == 3, "records were not published: " .. textutils.serialise(info))
assert(#assert(registry.info("corp.net")).ns == 1, "delegation was not set")

local function put(path, text)
  local handle = assert(fs.open(path, "wb"))
  handle.write(text)
  handle.close()
end

put("/www/acme/index.html", [[<html><head><title>Acme Home</title></head><body>
<h1>Welcome to Acme</h1><p><a href="/about.html">About us</a></p>
<p><a href="/guestbook">Guestbook</a></p></body></html>]])
put("/www/acme/about.html", "<title>About</title><p>We make anvils.</p>")
put("/www/acme/call.html", '<title>Call us</title><p><a href="tel:1000">Ring the works</a></p>')
put("/www/acme/app/guestbook.lua", [[
local http = require("trunkline.http")
local store = require("trunkline.store")
local data = store.open("/srv/guestbook")
return function(request, response)
  local names = data:load("names", {})
  if request.method == "POST" and request.form.name then
    names[#names + 1] = request.form.name
    assert(data:save("names", names))
    return response:redirect("/guestbook")
  end
  response:write("<title>Guestbook</title><h1>Guestbook</h1><ul>")
  for _, name in ipairs(names) do response:write("<li>", http.escapeHtml(name), "</li>") end
  response:write('</ul><form method="post" action="/guestbook">Name <input name="name">',
    '<input type="submit" value="Sign"></form>')
end
]])
put("/www/acme/app/upload.lua", [[
return function(request, response)
  local crypto = trunkline.crypto
  response:setHeader("Content-Type", "text/plain")
  response:write(#request.body, " ", crypto.toHex(crypto.sha256(request.body)))
end
]])

-- 200 KiB of every byte value, so that nothing is lost or reordered unnoticed.
local block = {}
for i = 0, 1023 do block[#block + 1] = string.char(i % 256) end
put("/www/acme/big.bin", table.concat(block):rep(200))

put("/www/shop/index.html", "<title>Shop</title><p>The corp shop.</p>")
put("/www/index.html", "<title>Default</title><p>default site</p>")
put("/secret.txt", "TOPSECRET")

put("/etc/webd.cfg", textutils.serialise({
  port = 80,
  sites = {
    ["acme.craft"] = { root = "/www/acme" },
    ["www.acme.craft"] = { root = "/www/acme" },
    ["shop.corp.net"] = { root = "/www/shop" },
  },
  default = { root = "/www" },
}))
shell.run("webd")
