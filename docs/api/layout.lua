---@meta trunkline.layout
--- On: computer, turtle
---
--- A title, messages and related links, as HTML text for a site's pages.
--- The links are in `/etc/links.cfg`: a list of `{ text, url }`.

--- Page start, message and page end.
---@class trunkline.layout
---@field LINKS string  "/etc/links.cfg".
local layout = {}

--- The start of a page.
--- ```lua
--- print(require("trunkline.layout").top("Opening hours", "Museum"))
--- ```
---@param title string
---@param site? string  Name of the site, linked above the title. Omitted: none.
---@return string html
function layout.top(title, site) end

--- A message line: yellow, or red.
--- ```lua
--- print(require("trunkline.layout").note("Gate closed", true))
--- ```
---@param text any  nil gives "".
---@param bad? boolean  Red. Default false.
---@return string html
function layout.note(text, bad) end

--- Related sites: `extra` first, then `/etc/links.cfg`, never the current host; at most 8.
--- ```lua
--- local links = require("trunkline.layout").links("shop.craft", { { "Map", "http://map.craft/" } })
--- print(links[1][1])
--- ```
---@param host? string  Left out of the list. Omitted: nothing is left out.
---@param extra? table[]  `{ text, url }` pairs. Default none.
---@return table[] links
function layout.links(host, extra) end

--- The end of a page: links and who is signed in; "" when there is nothing.
--- ```lua
--- print(require("trunkline.layout").bottom("shop.craft", nil, "Ann"))
--- ```
---@param host? string  Omitted: no link is left out.
---@param extra? table[]  Default none.
---@param who? string  Omitted: no name line.
---@return string html
function layout.bottom(host, extra, who) end

return layout
