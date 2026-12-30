---@meta trunkline.lhtml
--- On: computer, turtle
---
--- Pages with Lua which runs on the server (`*.lhtml`).
--- `<?lua code ?>` runs code, `<?= value ?>` writes a value escaped, `<?raw value ?>` writes it as it is. A page
--- is made only from a file of the site: a visitor's input is a value, never code. A template can do everything
--- its server computer can.
---
--- Inside a page: `include(name, locals)`, `layout(name, locals)` (wraps this page; the layout writes
--- `<?raw content ?>`), `write(value)` (escaped), `e(value)` (escape), the variables given to `render`, and the
--- usual Lua. The web server gives `request`, `response`, `query`, `form`, `c` and `require`, and `title` to a
--- layout `_layout.lhtml`.

--- Translate, check and render templates.
---@class trunkline.lhtml
---@field MAX_OUTPUT integer  Bytes of one page, 262144.
---@field MAX_TEMPLATE integer  Bytes of one file, 131072.
---@field MAX_DEPTH integer  Includes and layouts, 8.
local lhtml = {}

--- The Lua source of a template; line numbers are those of the template.
--- ```lua
--- print(require("trunkline.lhtml").translate("Stock: <?= n ?>", "stock"))
--- ```
---@param source string
---@param name string  For messages.
---@return string? lua
---@return string? problem  "name:line: why".
function lhtml.translate(source, name) end

--- A template as a function.
---@param source string
---@param name string
---@return function? page
---@return string? problem
function lhtml.compile(source, name) end

--- The templates of the site in `root`.
--- ```lua
--- local h = fs.open("/site/sign.lhtml", "w")
--- h.write("<h1><?= place ?></h1>")
--- h.close()
--- print(require("trunkline.lhtml").new("/site"):render("sign.lhtml", { place = "North gate" }))
--- ```
---@param root string  Folder of the site.
---@param globals? table  What pages see besides the usual Lua. Default none.
---@return trunkline.lhtml.Engine engine
function lhtml.new(root, globals) end

--- Every template and application file of a site which does not compile, and how many were looked at.
--- ```lua
--- local problems, count = require("trunkline.lhtml").check("/site")
--- print(#problems, count)
--- ```
---@param root string
---@return string[] problems
---@return integer count
function lhtml.check(root) end

--- The templates of one site.
--- Probe: require("trunkline.lhtml").new("/site")
---@class trunkline.lhtml.Engine
---@field root string
---@field globals table
---@field private cache table
local Engine = {}

--- The file of a template name; nil when there is none or it would leave the site or `app/`.
---@param name string
---@return string? path
---@return string? relative
function Engine:path(name) end

--- Whether there is such a template.
---@param name string
---@return boolean exists
function Engine:exists(name) end

--- The compiled template, or for `.html` its text. Read again when the file changed. Raises on a mistake.
---@param name string
---@return function|string template
function Engine:load(name) end

--- The text of a page. Raises on a mistake, naming file and line.
---@param name string
---@param vars? table  Variables of the page. Default none.
---@return string html
function Engine:render(name, vars) end

--- `body` inside a layout template.
---@param template string
---@param body string
---@param vars? table  Default none.
---@return string html
function Engine:wrap(template, body, vars) end

return lhtml
