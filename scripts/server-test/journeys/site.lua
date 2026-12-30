-- Journeys 1 and 4: a site over https, with content releases and phone notices where the journey asks for them.
local journey = dofile("/journey.lua")
local domain = journey.read("/site.domain")
journey.secureName(domain)
local http = require("trunkline.http")
local site = { root = "/www", secure = true }
if journey.read("/site.apps") then
  -- Visitors see the published release; the journey's steps change drafts and send notices from the same files.
  site.content = "/content"
  local content = journey.ok(require("trunkline.content").open("/content", {}))
  local notify = journey.ok(require("trunkline.notify").new("/notify", { host = domain, name = "Club" }))
  local handlers = {}
  handlers["/.trunkline/content"] = function(request, response) content:handle(request, response) end
  for _, path in ipairs({ "/.well-known/trunkline-app.json", "/.trunkline/notify/subscribe",
      "/.trunkline/notify/pending", "/.trunkline/notify/unsubscribe" }) do
    handlers[path] = function(request, response) notify:handle(request, response) end
  end
  site.handlers = handlers
end
local server = http.server({ sites = { [domain] = site } })
journey.write("/site.ready", domain)
server:run()
