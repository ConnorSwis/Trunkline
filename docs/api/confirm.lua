---@meta trunkline.confirm
--- On: computer
---
--- A person confirms an exact text on their phone.
--- The site makes a request and shows the link on a page of its installed app. The phone fetches the text from the
--- site, shows it on its own sheet and, after the person's tap, signs exactly that text with the key it made for this
--- app. A program cannot answer for them. Under `trunkline.app`, `app:confirm()` is ready to use.
---
--- A phone whose PIN was reset, or a new phone, has a new key. Only a visitor who has signed in another way should
--- get it stored in place of the old one. Right-to-left letters are allowed, but Minecraft may draw a number beside
--- them in another order, so keep amounts and names on lines of their own.
---
--- The phone's calls are `GET` and `POST /.trunkline/confirm/<id>` over https. `GET` answers
--- `{ok, v = 1, id, text, expires}`; `POST` takes `{v = 1, id, answer = "yes"|"no", key, sig}` and answers
--- `{ok, next?}`. A refusal is `{ok = false, code}`: `insecure` (403), `invalid` (400, 404, 405), `rate_limited`
--- (429: 30 a minute for one address), `expired` (410), `answered` (409), `wrong_key` and `bad_signature` (403),
--- `limit` (503: it could not be saved).

--- Requests, proofs and their checks.
--- The whole way round. The part marked "the phone" is played here with a key of the program's own:
--- ```lua
--- local confirm = require("trunkline.confirm")
--- local door = assert(confirm.new("/door", { host = "door.mc" }))
--- local id, link = door:ask("Open the vault door?")
--- print('<a href="' .. link .. '">Confirm on your phone</a>')
--- local c = trunkline.crypto -- the phone:
--- local seed, pub = c.ed25519KeyPair()
--- local exp = door:_load(id).expires
--- local msg = confirm.message("door.mc", id, "yes", exp, "Open the vault door?")
--- local body = textutils.serialiseJSON({ v = 1, id = id, answer = "yes", key = c.toHex(pub), sig = c.toHex(c.ed25519Sign(seed, msg)) })
--- door:handle({ path = confirm.PATH .. id, method = "POST", body = body, secure = true, remoteAddress = "10.0.0.7" }, { setHeader = function() end, send = print })
--- -- the site again. take() gives a "yes" only once:
--- if door:take(id) then print("opening") end
--- ```
---@class trunkline.confirm
---@field PREFIX string  First line of the signed bytes: "trunkline-confirm-v1".
---@field PATH string  "/.trunkline/confirm/".
---@field MAX_CHARS integer  Characters of a text: 500.
---@field MAX_LINES integer  Lines of a text: 12.
---@field MAX_PENDING integer  Requests waiting at once: 256.
---@field PER_KEY integer  Requests waiting for one key: 8.
---@field MAX_ANSWERED integer  Answers remembered: 256.
---@field KEEP_SECONDS integer  How long an answer is kept: 3600.
local confirm = {}

--- The bytes a phone signs, for code which plays the phone or checks a proof by hand.
--- The parts are joined with line breaks; the text is last.
--- ```lua
--- local confirm = require("trunkline.confirm")
--- print(confirm.message("farm.mc", ("0"):rep(32), "no", 0, "Flood the field?"))
--- ```
---@param host string  The site's name.
---@param id string  32 hex digits.
---@param answer "yes"|"no"
---@param expires number  Milliseconds since 1970 (UTC).
---@param text string
---@return string bytes
function confirm.message(host, id, answer, expires, text) end

--- Whether a phone will show this text. Nothing is cleaned: a text is refused.
--- Refused: more than 500 characters or 12 lines, control characters but the line break, the section sign, and
--- invisible and direction characters.
--- Fails: invalid
--- ```lua
--- local confirm = require("trunkline.confirm")
--- print(confirm.checkText("Sell 32 wheat?"))
--- print(select(3, confirm.checkText("")))
--- ```
---@param text string  UTF-8.
---@return true? ok
---@return string? code
---@return string? why
function confirm.checkText(text) end

--- Whether a proof is a real signature over what it says. Needs no secret and no network.
--- Look at `proof.answer` and `proof.text` for what was agreed; a "no" is signed too.
--- Fails: invalid, wrong_key, bad_signature
--- ```lua
--- local confirm = require("trunkline.confirm")
--- print(confirm.verify({}))
--- ```
---@param proof trunkline.confirm.Proof
---@param key? string  64 hex digits it must be signed with. Default: any key.
---@return true? ok
---@return string? code
---@return string? message
function confirm.verify(proof, key) end

--- The requests of one site, one file each in `dir`, which is made if missing.
--- Fails: invalid
--- ```lua
--- local confirm = require("trunkline.confirm")
--- local arcade = assert(confirm.new("/arcade", { host = "arcade.mc" }))
--- local id, link = arcade:ask("Start the game for ada?", { seconds = 60 })
--- print(link, arcade:result(id))
--- ```
---@param dir string
---@param options? trunkline.confirm.SiteOptions  Without it `host` is missing and the call fails: give a host, or false.
---@return trunkline.confirm.Store? confirms
---@return string? code
---@return string? message
function confirm.new(dir, options) end

--- For `confirm.new`.
---@class trunkline.confirm.SiteOptions
---@field host? string|boolean  The host name the app was installed from, or false to take the name each request came to (only for a server whose certificates cover its names). Without it the call fails.

--- For `Store:ask`.
---@class trunkline.confirm.AskOptions
---@field key? string  The person's stored public key, 64 hex digits. Default: any phone of this app may answer; then keep `proof.key` only for a visitor who has signed in another way.
---@field seconds? number  Time to answer, 10 to 600. Default 300.
---@field next? string  A path of this site the phone opens afterwards, at most 128 characters. Default none.

--- A signed answer.
--- Example: { host = "door.mc", id = "0123456789abcdef0123456789abcdef", answer = "yes", expires = 1735000000000, text = "Open the vault door?", key = "00", sig = "00" }
---@class trunkline.confirm.Proof
---@field host string  The site's name.
---@field id string  32 hex digits.
---@field answer "yes"|"no"
---@field expires number  Milliseconds since 1970: until when it could be answered.
---@field text string  Exactly what was shown.
---@field key string  The phone's public key, 64 hex digits.
---@field sig string  Ed25519 signature, 128 hex digits.

--- A site's requests. Every call reads the files, so two objects or programs see each other's changes.
--- Probe: require("trunkline.confirm").new("/probe-confirm", { host = "probe.mc" })
---@class trunkline.confirm.Store
---@field dir string
---@field host string|boolean
---@field private tries table
local Store = {}

---@private
function Store:_load(id) end

---@private
function Store:_sweep(key) end

--- Makes a request and returns its id and the link to show: `<a href=link>`.
--- At most 256 requests wait, 8 for one key.
--- Fails: invalid, limit
--- ```lua
--- local confirms = assert(require("trunkline.confirm").new("/shop", { host = "shop.mc" }))
--- local id, link = confirms:ask("Order 1 minecart?", { next = "/thanks" })
--- print(link)
--- ```
---@param text string  See `confirm.checkText`.
---@param options? trunkline.confirm.AskOptions  Default: every field's own default.
---@return string? id
---@return string linkOrCode
---@return string? message
function Store:ask(text, options) end

--- Where a request stands, and for an answer its proof. An unknown id is "expired".
--- An answer is kept for an hour; of more than 256 the oldest go first, but not a "yes" of the last hour which
--- nothing has taken.
--- ```lua
--- local confirms = assert(require("trunkline.confirm").new("/farm", { host = "farm.mc" }))
--- print(confirms:result(("0"):rep(32)))
--- ```
---@param id string
---@return "pending"|"yes"|"no"|"expired" state
---@return trunkline.confirm.Proof? proof  Only for "yes" and "no".
function Store:result(id) end

--- The proof of a "yes", only once: that it was taken is written down before it is returned. Act on this, not
--- on `result`. Else nil and why: "pending", "no", "expired" or "used_up" (it was taken before).
--- Fails: expired, used_up, limit
--- ```lua
--- local confirms = assert(require("trunkline.confirm").new("/gate", { host = "gate.mc" }))
--- local id = confirms:ask("Raise the bridge?")
--- print(confirms:take(id)) -- nobody has answered yet
--- ```
---@param id string
---@return trunkline.confirm.Proof? proof
---@return string? why
---@return string? message
function Store:take(id) end

--- Answers the phone at `/.trunkline/confirm/<id>`; false for any other path.
--- `webd` sends the phone's calls to `app/confirm.lua`, else to `app/_site.lua`.
--- ```lua norun: it is called by the web server
--- return function(request, response)
---   if not confirms:handle(request, response) then response.status = 404 end
--- end
--- ```
---@param request trunkline.web.Request
---@param response trunkline.web.Response
---@return boolean handled
function Store:handle(request, response) end

--- Adds the phone's calls to the handlers of your own https `http.server`.
--- ```lua
--- local confirms = assert(require("trunkline.confirm").new("/rail", { host = "rail.mc" }))
--- local handlers = confirms:mount({})
--- print(next(handlers))
--- ```
---@param handlers table<string, function>  As `http.server` takes them.
---@return table<string, function> handlers
function Store:mount(handlers) end

return confirm
