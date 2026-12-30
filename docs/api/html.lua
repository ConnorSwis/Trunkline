---@meta trunkline.html
--- On: computer, turtle
---
--- Parses, lays out and draws the small HTML subset the browser knows. Pages are data: nothing in a page runs.
--- The tags are listed on the page tags page.

--- Parse a page, lay it out to a width, draw it.
---@class trunkline.html
---@field MAX_BYTES integer  Page source kept, 262144.
---@field MAX_NODES integer  6000.
---@field MAX_DEPTH integer  Open elements, 48.
---@field MAX_LINES integer  4000.
---@field MIN_REFRESH integer  Seconds, 5.
---@field MAX_REFRESH integer  Seconds, 3600.
local html = {}

--- Turns `&amp;`, `&#65;` and the like into UTF-8.
--- ```lua
--- print(require("trunkline.html").decodeEntities("fish &amp; chips"))
--- ```
---@param text string
---@return string text
function html.decodeEntities(text) end

--- A tree of elements and text.
--- ```lua
--- local tree = require("trunkline.html").parse("<p>Hello <b>miners</b></p>")
--- print(tree.children[1].tag, #tree.children[1].children)
--- ```
---@param source string  Cut at `MAX_BYTES`.
---@return trunkline.html.Node root
function html.parse(source) end

--- A terminal colour for a colour name or `#rgb` / `#rrggbb`.
--- ```lua
--- print(require("trunkline.html").colour("#f00") == colours.red)
--- ```
---@param value any
---@return integer? colour
function html.colour(value) end

--- The first refresh a page asks for: seconds and address ("" for the same page).
--- ```lua
--- local html = require("trunkline.html")
--- print(html.refresh(html.parse('<meta http-equiv="refresh" content="9; url=/next">')))
--- ```
---@param document trunkline.html.Node
---@return integer? seconds
---@return string? url
function html.refresh(document) end

--- Lays a page out to a width.
--- ```lua
--- local page = require("trunkline.html").layout("<title>Gate</title><p><a href='/open'>Open</a></p>", 26)
--- print(page.title, page.links[1].href, #page.lines)
--- ```
---@param document trunkline.html.Node|string
---@param width integer  Columns.
---@param images? table<string, trunkline.image.Image>  Pictures by `src`. Without one, the alt text is shown.
---@return trunkline.html.Page page
function html.layout(document, width, images) end

--- Lays out plain text without reading tags.
--- ```lua
--- print(#require("trunkline.html").layoutText("<b>not a tag</b>", 10).lines)
--- ```
---@param source string
---@param width integer
---@return trunkline.html.Page page
function html.layoutText(source, width) end

--- The picture addresses of a page, each once.
---@param document trunkline.html.Node
---@return string[] sources
function html.imageSources(document) end

--- The text a form widget shows.
---@param field trunkline.html.Widget
---@param width integer  Columns of the widget.
---@param row? integer  Row of a text area. Default 1.
---@return string text
function html.widgetText(field, width, row) end

--- Draws rows of a laid out page on the current terminal.
--- ```lua
--- local html = require("trunkline.html")
--- local page = html.layout("<h1>Lift</h1><p>Floor 3</p>", (term.getSize()))
--- html.render(page, 1, 5, 0)
--- ```
---@param page trunkline.html.Page
---@param top integer  First terminal row.
---@param height integer  Rows to draw.
---@param scroll integer  Page lines above the first.
---@param focus? trunkline.html.FocusOptions  Default: nothing highlighted.
function html.render(page, top, height, scroll, focus) end

--- What a form sends, as `{name, value}` pairs.
--- ```lua
--- local html = require("trunkline.html")
--- local page = html.layout('<form><input name="who" value="Ann"><input type="submit"></form>', 26)
--- print(html.formData(page, 1, 2)[1][2])
--- ```
---@param page trunkline.html.Page
---@param formIndex integer
---@param submitter? integer  Index in `page.fields` of the pressed button. Without it, no button is sent.
---@return string[][] pairs
function html.formData(page, formIndex, submitter) end

--- For `render`.
---@class trunkline.html.FocusOptions
---@field link? integer  Index in `page.links`. Missing: none.
---@field field? integer  Index in `page.fields`. Missing: none.

--- An element or a piece of text.
--- Example: { tag = "a", attr = { href = "/open" }, children = { { text = "open", tag = "#text" } } }
---@class trunkline.html.Node
---@field tag string  Element name in lower case, `#text` or `#root`.
---@field attr? table<string, string>  Missing on text.
---@field children? trunkline.html.Node[]  Missing on text.
---@field text? string  Missing unless text.

--- A laid out page.
--- Example: { title = "Hi", width = 26, background = 32768, lines = {}, links = {}, fields = {}, forms = {}, anchors = {} }
---@class trunkline.html.Page
---@field title string
---@field width integer
---@field background integer  Colour.
---@field lines table[]  Each a list of `trunkline.html.Segment`, with `centred`.
---@field links trunkline.html.Link[]
---@field fields trunkline.html.Widget[]
---@field forms trunkline.html.Form[]
---@field anchors table<string, integer>  Line of each `id` or `<a name>`.

--- A piece of one line.
--- Example: { x = 5, width = 4, fg = 8, bg = 32768, text = "open", link = 1 }
---@class trunkline.html.Segment
---@field x integer  Column.
---@field width integer
---@field fg integer  Colour.
---@field bg integer  Colour.
---@field text? string  Missing on a widget or picture row.
---@field link? integer  Index in `links`. Missing outside links.
---@field field? integer  Index in `fields`. Missing on text.
---@field row? integer  Row of a text area. Missing otherwise.
---@field blit? trunkline.image.Row  A picture row. Missing otherwise.

--- A link.
--- Example: { line = 3, text = "open", href = "/open", x = 5 }
---@class trunkline.html.Link
---@field href string
---@field text string
---@field line? integer  Missing when nothing of it was placed.
---@field x? integer  Missing when nothing of it was placed.

--- A form widget.
--- Example: { kind = "text", name = "who", value = "", form = 1, line = 5, x = 1, width = 10 }
---@class trunkline.html.Widget
---@field kind string  `text`, `password`, `textarea`, `select`, `checkbox`, `radio`, `submit`, `button` or `hidden`.
---@field name? string  Missing when the tag has none.
---@field value string
---@field form? integer  Index in `forms`. Missing outside a form.
---@field line? integer  Missing when hidden.
---@field x? integer  Missing when hidden.
---@field width? integer  Missing when hidden.
---@field checked? boolean  Checkbox and radio. Missing otherwise.
---@field maxLength? integer  Missing without `maxlength`.
---@field rows? integer  Text area. Missing otherwise.
---@field label? string  Button text. Missing otherwise.
---@field options? trunkline.html.Choice[]  Select. Missing otherwise.
---@field selected? integer  Select. Missing otherwise.

--- One choice of a select.
--- Example: { value = "a", label = "a" }
---@class trunkline.html.Choice
---@field label string
---@field value string

--- A form.
--- Example: { fields = { 1, 2, 3 }, action = "/x", method = "POST" }
---@class trunkline.html.Form
---@field action string  "" means the same page.
---@field method "GET"|"POST"
---@field fields integer[]  Indexes in `page.fields`.

return html
