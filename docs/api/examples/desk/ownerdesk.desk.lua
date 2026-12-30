---@meta ownerdesk.desk
--- Not part of the mod: this module is in `examples/desk/`. With the folder in `/pkg/desk`, set
--- `package.path = "/pkg/desk/?.lua;" .. package.path` before `require("ownerdesk.desk")`.
---
--- On: computer
---
--- The owner's desk: every service describes a section (figures, lists, actions) and the desk shows it on https
--- pages and full screen at the computer.
--- Sections come from the desk's own, from installed packages, from `/etc/desk/*.lua`, and from running programs
--- which call `desk.publish`. A file returns a section, a list of sections, or a `function(env)` returning either.
--- Settings: `trunkline.cfg.Desk`.

--- Sections and a desk to show them.
--- ```lua
--- local desk = require("ownerdesk.desk")
--- local fish = desk.section({ id = "pond", title = "Pond",
---   view = function() return { figures = { desk.figure("Fish", 3) },
---     lists = { { rows = { { id = "carp", actions = { "net" } } } } } } end,
---   actions = { net = { label = "Catch", run = function(_, ctx) return "Caught " .. ctx.row end } } })
--- local mine = desk.open({ builtin = false, remote = false })
--- mine:add(fish)
--- print(mine:view("pond", { role = "staff" }).figures[1].value)
--- print(mine:perform("pond", "net", {}, { role = "staff", row = "carp" }))
--- ```
---@class ownerdesk.desk
---@field CONFIG string  "/etc/desk.cfg".
---@field DATA string  "/srv/desk".
---@field EXTRA string  "/etc/desk".
---@field BUILTIN string[]  Names of the sections of the mod.
---@field MAX_SECTIONS integer  Sections published by running programs: 24.
---@field PAGE integer  Rows of one page of a list: 50.
local desk = {}

--- Whether a text will do as the id of a section or action.
---@param id any
---@return boolean valid  1 to 32 of letters, digits, _ and -.
function desk.validId(id) end

--- A text on one line, cut.
---@param value any
---@param max? integer  Default 200.
---@return string? text  nil for nil.
function desk.text(value, max) end

--- A figure of a view.
---@param label string
---@param value any
---@return table figure
function desk.figure(label, value) end

--- A password to hand to somebody, without letters which are read wrongly.
---@return string password  10 characters.
function desk.password() end

--- Checks a section and fills in its defaults. An error for a bad one.
---@param section ownerdesk.desk.Section
---@return ownerdesk.desk.Section section
function desk.section(section) end

--- Shows a section of a running program in this computer's desk until `unpublish` or a restart.
--- Fails: invalid, limit
--- ```lua
--- local desk = require("ownerdesk.desk")
--- print(desk.publish({ id = "oven", view = function() return {} end }))
--- desk.unpublish("oven")
--- ```
---@param section ownerdesk.desk.Section
---@return true? ok
---@return string? code
---@return string? message
function desk.publish(section) end

--- Takes a published section away.
---@param id string
function desk.unpublish(id) end

--- The settings.
---@param path? string  Default `CONFIG`.
---@return trunkline.cfg.Desk? config
---@return string? code
---@return string? message
function desk.config(path) end

--- Changes settings.
---@param changes table
---@param path? string  Default `CONFIG`.
---@return true? ok
---@return string? code
---@return string? message
function desk.saveConfig(changes, path) end

--- Writes a line to the desk's journal.
---@param config trunkline.cfg.Desk
---@param who? string  Default "console".
---@param what string
function desk.journal(config, who, what) end

--- The newest journal entries first.
---@param config trunkline.cfg.Desk
---@param count? integer  Default 30.
---@return table[] entries  `{at, line}`.
function desk.history(config, count) end

--- The sections of this computer and of the computers which joined it.
---@param options? ownerdesk.desk.OpenOptions  Default: every field's own default.
---@return ownerdesk.desk.Desk desk
function desk.open(options) end

--- Whether a role may use something which needs `needed`.
---@param needed string  "staff" or "owner".
---@param role? string  Default none: false.
---@return boolean allowed
function desk.allowed(needed, role) end

--- A view made safe and bounded, with only actions which exist and which this role may use.
---@param view table
---@param actions table
---@param role string
---@param maxRows? integer  Default 200.
---@return ownerdesk.desk.View view
function desk.clean(view, actions, role, maxRows) end

--- The values of an action's fields from a form, or nil and why.
---@param action table
---@param form table<string, any>
---@return table? values
---@return string? why
function desk.values(action, form) end

--- A section of the desk.
--- Example: { id = "pond", view = function() return {} end }
---@class ownerdesk.desk.Section
---@field id string  Letters, digits, _ or -.
---@field title? string  At most 24. Default: the id.
---@field role? "staff"|"owner"  Who sees it. Default "staff".
---@field view fun(ctx: ownerdesk.desk.Context): table  Returns `{figures?, notes?, lists?}`; a list is `{title?, empty?, actions?, rows}` and a row `{id, text?, note?, actions?}`.
---@field actions? table<string, ownerdesk.desk.Action>  Default none.

--- What a button does.
--- Example: { run = function() return "Done." end }
---@class ownerdesk.desk.Action
---@field label? string  Default: the name.
---@field role? "staff"|"owner"  Default: the section's.
---@field confirm? string  Asked before. Default none.
---@field fields? table[]  `{name, label?, type? ("text", "password", "select"), options?, value?, required?, max?}`. Default none.
---@field quiet? boolean  Not written to the journal. Default false.
---@field run fun(values: table, ctx: ownerdesk.desk.Context): any, string?  Return a message, or nil and why not.

--- Who is looking.
--- Example: { role = "staff", row = "carp" }
---@class ownerdesk.desk.Context
---@field role? string  "staff" or "owner". Missing: nothing is shown.
---@field who? string  Missing at the computer.
---@field row? string  The row an action was pressed on. Missing otherwise.
---@field member? table  The signed-in member. Missing otherwise.

--- A cleaned view.
--- Example: { figures = { { label = "Fish", value = "3" } }, notes = {}, lists = {} }
---@class ownerdesk.desk.View
---@field figures table[]  `{label, value}`, at most 12.
---@field notes string[]  At most 8.
---@field lists table[]  `{title?, empty?, rows, actions}`, at most 12, rows `{id?, text, note?, actions}`.

--- For `desk.open`.
---@class ownerdesk.desk.OpenOptions
---@field config? trunkline.cfg.Desk  Default `desk.config()`.
---@field builtin? boolean  false leaves out the mod's sections and installed packages'. Default true.
---@field remote? boolean  false leaves out joined computers. Default true.
---@field extra? string  Folder of section files. Default `/etc/desk`.

--- The sections of one desk.
--- Probe: require("ownerdesk.desk").open({ builtin = false, remote = false })
---@class ownerdesk.desk.Desk
---@field config trunkline.cfg.Desk
---@field sections ownerdesk.desk.Section[]
---@field byId table<string, ownerdesk.desk.Section>
---@field problems string[]  Sections which did not load.
local Desk = {}

--- Adds a section.
--- Fails: invalid, exists
---@param section ownerdesk.desk.Section
---@return true? ok
---@return string? code
---@return string? message
function Desk:add(section) end

--- The section, if this role may see it.
---@param id string
---@param role? string  Default none.
---@return ownerdesk.desk.Section? section
function Desk:get(id, role) end

--- The sections a role may see: `{id, title}`.
---@param role? string  Default none.
---@return table[] sections
function Desk:list(role) end

--- The cleaned view of a section.
--- Fails: not_found, invalid
---@async
---@param id string
---@param ctx ownerdesk.desk.Context
---@param all? boolean  Every row, not one page. Default false.
---@return ownerdesk.desk.View? view
---@return string? code
---@return string? message
function Desk:view(id, ctx, all) end

--- Whether this action may be used on this row now: the section and action.
--- Fails: denied, not_found, invalid
---@async
---@param id string
---@param name string
---@param ctx ownerdesk.desk.Context
---@return ownerdesk.desk.Section? section
---@return ownerdesk.desk.Action|string? actionOrCode
---@return string? message
function Desk:find(id, name, ctx) end

--- Does an action and writes it down. Returns the message.
--- Fails: denied, not_found, invalid
---@async
---@param id string
---@param name string
---@param form? table<string, any>  Default none.
---@param ctx ownerdesk.desk.Context
---@return string? done
---@return string? code
---@return string? message
function Desk:perform(id, name, form, ctx) end

---@private
function Desk:_take(made, env, from) end

return desk
