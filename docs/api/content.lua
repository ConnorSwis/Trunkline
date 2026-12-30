---@meta trunkline.content
--- On: computer, turtle
---
--- The files of a site, their releases and limited access to edit them. Only pages, text and pictures: nothing
--- here can write a program. A draft is edited, then published as a numbered release; visitors see the live one.
--- The web server serves a site with content, with an editor at `/.trunkline/content` (https only).

--- Open a site's content, or ask another site's content API.
--- ```lua
--- local content = require("trunkline.content")
--- local site = assert(content.open("/srv/station-site"))
--- assert(site:put("index.html", "<h1>Departures</h1>"))
--- print("release " .. assert(site:publish("first timetable")))
--- ```
---@class trunkline.content
---@field EDIT string  "/.trunkline/content".
---@field PREVIEW string  "/.trunkline/preview".
---@field TYPES table<string, string>  Content type by file ending: html, txt, json, nfp, bimg.
---@field ROLES table<string, integer>  viewer 1, editor 2, publisher 3, owner 4.
---@field MAX_FILE integer  Bytes, 65536.
---@field MAX_FILES integer  64.
---@field RELEASES integer  Releases kept, 5.
---@field QUOTA integer  Bytes of draft and releases together, 262144.
---@field MAX_GRANTS integer  16.
---@field MAX_CODES integer  Unused codes, 8.
---@field MAX_PREVIEWS integer  8.
---@field CODE_SECONDS integer  600.
---@field PREVIEW_SECONDS integer  600.
---@field VIEW_SECONDS integer  1800.
---@field RESERVE integer  Disk bytes kept free, 40000.
local content = {}

--- Whether a name may be a file of a site: at most one folder (not `app`), small letters, digits, - and _, a
--- known ending, at most 64 characters.
---@param path any
---@return boolean valid
function content.validPath(path) end

--- The content kept in a folder.
--- Fails: invalid, storage_full
---@param dir string  Not under `rom`.
---@param options? trunkline.content.OpenOptions  Default: every field's own default.
---@return trunkline.content.Site? site
---@return string? code
---@return string? message
function content.open(dir, options) end

--- Asks the content API of a site over https. `fields`: `action` (redeem, list, get, releases, preview, put, rm,
--- publish, rollback, grant, grants, revoke, handoff), `token` or `code`, and the action's own (`path`, `data`,
--- `note`, `release`, `role`, `label`, `id`, `keep`). Returns the answer's text.
--- Fails: denied, invalid, not_found, limit, quota, storage_full, rate_limited, timeout, refused, unreachable
---@async
---@param host string
---@param fields table<string, string>
---@return string? body
---@return string? code
---@return string? message
function content.call(host, fields) end

--- For `open`.
---@class trunkline.content.OpenOptions
---@field releases? integer  Releases kept. Default 5.
---@field quota? integer  Bytes. Default 262144.
---@field host? string  The site's name, for links and events. Default: none.

--- One site's content.
--- Probe: require("trunkline.content").open("/probe-content")
---@class trunkline.content.Site
---@field dir string
---@field host? string  Missing until given or served.
---@field keep integer  Releases kept.
---@field quota integer
---@field private tries any
---@field private cached? any
local Site = {}

---@private
function Site:_path(name) end
---@private
function Site:_load() end
---@private
function Site:_save(state) end
---@private
function Site:_manifest(number) end
---@private
function Site:_refs(state) end
---@private
function Site:_gc(state) end
---@private
function Site:_files(state, release) end
---@private
function Site:_look(grant) end
---@private
function Site:_do(action, form, who) end
---@private
function Site:_api(request, response) end
---@private
function Site:_page(request, response) end

--- Writes a file of the draft.
--- Fails: invalid, limit, quota, storage_full
---@param path string
---@param data string
---@return true? ok
---@return string? code
---@return string? message
function Site:put(path, data) end

--- Removes a file of the draft.
--- Fails: invalid, not_found, storage_full
---@param path string
---@return true? ok
---@return string? code
---@return string? message
function Site:delete(path) end

--- The files of the draft, or of a release.
--- Fails: invalid, not_found
---@param release? integer  Default: the draft.
---@return trunkline.content.File[]? files
---@return string? code
---@return string? message
function Site:files(release) end

--- One file of the draft, or of a release.
--- Fails: invalid, not_found, denied
---@param path string
---@param release? integer  Default: the draft.
---@return string? data
---@return string? code
---@return string? message
function Site:read(path, release) end

--- Makes the draft the live release and returns its number. Emits `content.published`.
--- Fails: invalid, storage_full
---@param note? string  Cut at 80 characters. Default "".
---@param by? string  A grant id. Default "console".
---@return integer? number
---@return string? code
---@return string? message
function Site:publish(note, by) end

--- Makes a kept release live again; the draft stays. Emits `content.published`.
--- Fails: invalid, not_found, storage_full
---@param number integer
---@param by? string  Default "console".
---@return true? ok
---@return string? code
---@return string? message
function Site:rollback(number, by) end

--- The releases kept, oldest first.
--- Fails: invalid
---@return trunkline.content.Release[]? releases
---@return string? code
---@return string? message
function Site:releases() end

--- A new one-time code, good for 10 minutes, and its grant id.
--- Fails: invalid, limit, storage_full
---@param role "viewer"|"editor"|"publisher"|"owner"
---@param label? string  Who it is for, cut at 32. Default "".
---@return string? secret
---@return string? id  Or the code on failure.
---@return string? message
function Site:grant(role, label) end

--- Exchanges a code for a token, once. Returns the token, the grant id and the role.
--- Fails: denied, invalid, storage_full
---@param secret string  Spaces, hyphens and case are ignored.
---@return string? token
---@return string? id  Or the code on failure.
---@return string? role  Or the message on failure.
function Site:redeem(secret) end

--- The role of a token and its grant id.
--- Fails: denied, invalid
---@param token string
---@return string? role
---@return string? id  Or the code on failure.
---@return string? message
function Site:role(token) end

--- Who has access.
--- Fails: invalid
---@return trunkline.content.Grant[]? grants
---@return string? code
---@return string? message
function Site:grants() end

--- Ends somebody's access at once.
--- Fails: invalid, not_found, storage_full
---@param id string
---@return true? ok
---@return string? code
---@return string? message
function Site:revoke(id) end

--- Makes a grant the owner and ends every other one.
--- Fails: invalid, not_found, storage_full
---@param id string  A grant whose code was used.
---@param keepOthers? boolean  Default false.
---@return true? ok
---@return string? code
---@return string? message
function Site:handoff(id, keepOthers) end

--- A key which shows the draft once, within 10 minutes, and with a host name the link.
--- Fails: invalid, storage_full
---@param grant? string  Ends with this grant. Default: none.
---@return string? key
---@return string? link  Missing without a host; the code on failure.
---@return string? message
function Site:preview(grant) end

--- The answer to a GET of a file, or nil to leave it to the site's folder.
---@param path string  Without the leading "/".
---@param slash? boolean  The request ended in "/". Default false.
---@param cookies? string  The Cookie header, which may hold a preview. Default none.
---@param requestPath? string  For the redirect to a folder. Omitted: none.
---@return trunkline.content.Answer? answer
function Site:serve(path, slash, cookies, requestPath) end

--- The web handler for the preview link, the content API and the editor.
---@async
---@param request trunkline.web.Request
---@param response trunkline.web.Response
---@return true handled
function Site:handle(request, response) end

--- One file in a list.
--- Example: { path = "index.html", size = 9 }
---@class trunkline.content.File
---@field path string
---@field size integer  Bytes.

--- One release.
--- Example: { n = 1, at = 1798346419142, by = "console", note = "first", live = true }
---@class trunkline.content.Release
---@field n integer
---@field at integer  Milliseconds since 1970.
---@field by string  A grant id or "console".
---@field note string
---@field live? boolean  Missing unless it is the live one.

--- One grant.
--- Example: { id = "f6cd8417", role = "editor", label = "Ann", at = 1798346419148, waiting = true }
---@class trunkline.content.Grant
---@field id string
---@field role string
---@field label string
---@field at integer
---@field waiting? boolean  The code is not used yet. Missing after.

--- What `serve` answers with.
--- Example: { status = 200, body = "<p>Hi</p>", headers = { ["Content-Type"] = "text/html; charset=utf-8" } }
---@class trunkline.content.Answer
---@field status integer  200, or 301 to a folder.
---@field headers table<string, string>
---@field body string

return content
