---@meta ownerdesk.deskpages
--- Not part of the mod: this module is in `examples/desk/`. With the folder in `/pkg/desk`, set
--- `package.path = "/pkg/desk/?.lua;" .. package.path` before `require("ownerdesk.deskpages")`.
---
--- On: computer
---
--- The owner's desk as https pages: the files of a secure site call it.

--- Page handlers of the desk.
--- ```lua
--- local pages = require("ownerdesk.deskpages")
--- print(#assert(pages.mount("/deskwww")))
--- ```
---@class ownerdesk.deskpages
local pages = {}

--- The desk pages under `/desk`, and `/desk/agent` for joined computers. For `app/desk.lua`.
---@async
---@param request trunkline.web.Request
---@param response trunkline.web.Response
function pages.handle(request, response) end

--- The calls of the phone which confirms actions. For `app/confirm.lua`.
---@async
---@param request trunkline.web.Request
---@param response trunkline.web.Response
function pages.confirm(request, response) end

--- Answers 404, for `app/approve.lua` of an older site.
---@param request trunkline.web.Request
---@param response trunkline.web.Response
function pages.approve(request, response) end

--- Writes the desk's files into a site folder. Returns the paths it wrote.
--- Fails: exists, storage_full
---@param root string  Folder of the site.
---@return string[]? made
---@return string? code
---@return string? message
function pages.mount(root) end

return pages
