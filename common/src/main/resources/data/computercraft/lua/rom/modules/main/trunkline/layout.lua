-- Trunkline: the one look of the shipped sites (docs/WEB_DEVELOPMENT.md): a title, messages, and at the foot the
-- links to the related sites and who is signed in. The links are in /etc/links.cfg:
--   { { "Bank", "https://bank.craft/" }, { "Shop", "https://shop.craft/" } }
local http = require("trunkline.http")
local store = require("trunkline.store")

local layout = {}

layout.LINKS = "/etc/links.cfg"
local MAX_LINKS = 8

local e = http.escapeHtml

--- The page's start. site is the name of the whole site, shown above the title as the way home.
function layout.top(title, site)
  local home = site and site ~= title and '<p><a href="/">' .. e(site) .. "</a></p>" or ""
  return "<title>" .. e(title) .. "</title>" .. home .. "<h1>" .. e(title) .. "</h1>"
end

--- A message to the visitor: yellow, or red when something is wrong. "" for nil.
function layout.note(text, bad)
  if not text then return "" end
  return '<p><font color="' .. (bad and "red" or "yellow") .. '">' .. e(tostring(text)) .. "</font></p>"
end

--- The related sites as {text, url}: extra first, then /etc/links.cfg, never the site being looked at.
function layout.links(host, extra)
  local out, seen = {}, { [host or ""] = true }
  local function add(list)
    for _, link in ipairs(type(list) == "table" and list or {}) do
      local url = type(link) == "table" and type(link[2]) == "string" and link[2]
      local there = url and url:match("^https?://([%w%.%-]+)")
      if there and #out < MAX_LINKS and not seen[there] then
        seen[there] = true
        out[#out + 1] = { tostring(link[1]):sub(1, 24), url }
      end
    end
  end
  add(extra)
  add(store.readTable(layout.LINKS, {}))
  return out
end

--- The page's end. who is the signed-in name, if any.
function layout.bottom(host, extra, who)
  local out = {}
  for _, link in ipairs(layout.links(host, extra)) do
    out[#out + 1] = '<a href="' .. e(link[2]) .. '">' .. e(link[1]) .. "</a>"
  end
  local html = #out > 0 and ("<p>" .. table.concat(out, " | ") .. "</p>") or ""
  if who then html = html .. "<p>Signed in as " .. e(who) .. "</p>" end
  return html == "" and "" or "<hr>" .. html
end

return layout
