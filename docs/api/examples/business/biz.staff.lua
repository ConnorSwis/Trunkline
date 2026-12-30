---@meta biz.staff
--- Not part of the mod: this module is in `examples/business/`. With the folder in `/pkg/business`, set
--- `package.path = "/pkg/business/?.lua;" .. package.path` before `require("biz.staff")`.
---
--- On: computer
---
--- What the business programs share: simple pages, the journal of what staff did, the owner's desk with its own
--- sign-in, and a short guided setup. The desk functions also need `/pkg/desk` on `package.path`.

--- Pages, forms and the staff desk.
--- ```lua
--- local staff = require("biz.staff")
--- print(staff.input("Seed", "seed"))
--- print(staff.whole("12", 1, 64), staff.ago(os.epoch("utc")))
--- staff.log("/barn.log", "ada", "opened the barn")
--- print(staff.actions("/barn.log", 1)[1].what)
--- ```
---@class biz.staff
---@field e fun(text: any): string  Escapes text for HTML.
---@field site? string  Set by `frame`. Missing before.
local staff = {}

--- Writes a page's top with its title, then the rest. A framed handler gets the foot added.
---@param response trunkline.web.Response
---@param title string
---@param ... string  HTML.
function staff.page(response, title, ...) end

--- Wraps handlers so that their pages end in the shared foot: related sites and who is signed in.
---@param handlers table<string, function>
---@param site string
---@param extra? table  As `layout.bottom` takes it. Default none.
---@param who? fun(request: trunkline.web.Request, response: trunkline.web.Response): string?  Default: nobody named.
---@return table<string, function> handlers
function staff.frame(handlers, site, extra, who) end

--- The host of the owner's desk this computer has joined (`desk join`).
---@return string? host
function staff.deskHost() end

--- When there is a desk, writes a page which points there.
---@param response trunkline.web.Response
---@return boolean elsewhere  True when it did.
function staff.elsewhere(response) end

--- Offers a section to the desk on this computer while the program runs.
---@param name string
---@param section? ownerdesk.desk.Section  Without it the section is taken back.
function staff.publish(name, section) end

--- What `trunkline/desk/<name>.lua` returns: the running program's section, one saying it is not running, or nil
--- when this computer has no such program.
---@param env table  The desk's environment.
---@param name string
---@param title string
---@param settings string  The program's settings file.
---@return ownerdesk.desk.Section? section
function staff.section(env, name, title, settings) end

--- Runs a program's scheduler; its section is taken back when it stops.
---@async
---@param name string
---@param scheduler trunkline.net.Scheduler
function staff.run(name, scheduler) end

--- A hidden form field.
---@param name string
---@param value any
---@return string html
function staff.hidden(name, value) end

--- A POST form with the session's token.
---@param action string
---@param token string
---@param button string
---@param ... string  Fields, as HTML.
---@return string html
function staff.form(action, token, button, ...) end

--- A labelled input.
---@param label string
---@param name string
---@param kind? string  Input type. Default "text".
---@param value? any  Default none.
---@return string html
function staff.input(label, name, kind, value) end

--- A link on its own line.
---@param href string
---@param text string
---@return string html
function staff.link(href, text) end

--- A note, as `layout.note`.
---@param text? string  Without it "".
---@return string html
function staff.note(text) end

--- A whole number from a form field, or nil.
---@param text any
---@param least? integer  Default 1.
---@param most? integer  Default 1000000.
---@return integer? n
function staff.whole(text, least, most) end

--- "5 min ago", "2 h ago", "3 days ago".
---@param at integer  Milliseconds since 1970.
---@return string text
function staff.ago(at) end

--- Writes one line to a journal of actions; no passwords. The file is rotated at 64 KiB.
---@param path string
---@param who string
---@param what string  Cut to 200.
function staff.log(path, who, what) end

--- The newest actions, newest first.
---@param path string
---@param count integer
---@return biz.staff.Action[] actions
function staff.actions(path, count) end

--- The newest actions as HTML.
---@param path string
---@param count? integer  Default 10.
---@return string html
function staff.actionList(path, count) end

--- Asks the questions at the computer and saves the answers. An error without a keyboard.
---@async
---@param path string  Where the settings are saved.
---@param title string
---@param questions string[][]  Each `{ key, prompt, default }`.
---@return table<string, any> config
function staff.setup(path, title, questions) end

--- At the computer: gives a name an account with a password, if it has none yet.
---@async
---@param users trunkline.web.Users
---@param name? string  Without it nothing happens.
function staff.firstPassword(users, name) end

--- The owner's desk on a web server.
---@param options biz.staff.Options
---@return biz.staff.Desk desk
function staff.desk(options) end

--- For `staff.desk`.
---@class biz.staff.Options
---@field dir string  Data folder.
---@field title? string  Default none.
---@field owner? string  Account name. Without it the desk is off.
---@field accounts? accounts.portal.Accounts  Members with the owner or staff role may sign in too. Default none.

--- One line of the journal of actions.
--- Example: { at = 1735000000000, by = "ada", what = "opened the barn" }
---@class biz.staff.Action
---@field at integer
---@field by string
---@field what string

--- Who is signed in at the desk.
--- Example: { name = "ada", owner = true }
---@class biz.staff.Who
---@field name string
---@field uid? string  Missing when unknown.
---@field owner boolean

--- The desk pages.
--- Probe: require("biz.staff").desk({ dir = "/probe-staff" })
---@class biz.staff.Desk
---@field dir string
---@field title? string  Missing unless given.
---@field owner? string  Missing when the desk is off.
---@field accounts? accounts.portal.Accounts  Missing unless given.
---@field users trunkline.web.Users
---@field sessions trunkline.web.Sessions
---@field journal string  The journal file.
---@field tries trunkline.limit.Limit
local Desk = {}

--- Writes to the desk's journal.
---@param who string
---@param what string
function Desk:log(who, what) end

---@private
function Desk:_who(session) end

--- A desk page: only signed-in staff, only over https, forms only with their token.
---@param work fun(request: trunkline.web.Request, response: trunkline.web.Response, session: trunkline.web.Session, who: biz.staff.Who): any
---@param ownerOnly? boolean  Default false.
---@return fun(request: trunkline.web.Request, response: trunkline.web.Response): any handler
function Desk:guard(work, ownerOnly) end

--- Adds `/desk` (sign-in, then `home`), `/desk/out` and `/desk/staff` to the handlers.
---@param handlers table<string, function>
---@param home fun(response: trunkline.web.Response, session: trunkline.web.Session, who: biz.staff.Who): any
function Desk:mount(handlers, home) end

--- The bottom of a desk home page.
---@param session trunkline.web.Session
---@param who biz.staff.Who
---@return string html
function Desk:footer(session, who) end

return staff
