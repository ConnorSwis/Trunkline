---@meta accounts.members
--- Not part of the mod: this module is in `examples/members/`. With the folder in `/pkg/members`, set
--- `package.path = "/pkg/members/?.lua;" .. package.path` before `require("accounts.members")`.
---
--- On: computer
---
--- One account for a whole domain.
--- `membersd` keeps the people. Mail, phone, chat, print and web sites ask it over a secure stream, signed with a
--- key of their own, to check a sign-in. Passwords and verifiers never leave it. Every person has a `uid` which is
--- never given out again; a name may be, so keep what you know about a person under the uid. Nothing is cached:
--- every call reads the files again.
---
--- A program on the computer which keeps them uses `members.open`; a web site uses `members.site`; a service on
--- another computer joins with a code (`members.join`) and uses the `Client`.

--- Accounts, sites and services.
--- ```lua
--- local members = require("accounts.members")
--- local config = members.defaults()
--- config.domain, config.data = "club.mc", "/people"
--- local db = members.open(config)
--- db:add({ name = "ada", password = "hunter22" })
--- local person = assert(db:check("ada", "hunter22", "10.0.0.5"))
--- print(person.name, person.roles[1], members.hasRole(person, "owner"))
--- print(select(2, db:check("ada", "wrong", "10.0.0.5")))
--- ```
---@class accounts.members
---@field PORT integer  4433.
---@field CONFIG string  "/etc/membersd.cfg".
---@field DIR string  "/.trunkline/members".
---@field MAX_PEOPLE integer  500.
---@field CODE_SECONDS integer  Life of a join code: 600.
---@field INVITE_SECONDS integer  Life of an invitation: 7 days.
---@field TRIES integer  5.
---@field KEEP_MAIL_SECONDS integer  A removed name's mail is kept: 7 days.
---@field SYNC_SECONDS integer  How often services ask: 15.
---@field STALE_SECONDS integer  Older news is no news: 60.
---@field MAX_GONE integer  Removed names a service remembers: 200.
---@field PREFIX string  "trunkline-members-v1".
---@field SERVICES string[]  mail, phone, chat, print, web.
local members = {}

--- A code as a person typed it: capitals, without spaces or dashes.
---@param text any
---@return string code
function members.cleanCode(text) end

--- Whether a name can be an account: 1 to 16 small letters, digits, _ or -, starting with a letter.
---@param name any
---@return boolean valid
function members.validName(name) end

--- Whether a person holds a role.
---@param person? table  Default none: false.
---@param role string
---@return boolean has
function members.hasRole(person, role) end

--- Where a code for this member goes: `name@domain` or `number@domain`.
---@param person accounts.members.Person
---@param domain string
---@param by "mail"|"phone"
---@return string? target
function members.target(person, domain, by) end

--- Whether the member has answered a code sent to the address or number they have now.
---@param person accounts.members.Person
---@param domain string
---@param by "mail"|"phone"
---@return boolean confirmed
function members.confirmed(person, domain, by) end

--- A fresh settings table of `membersd`.
---@return trunkline.cfg.Membersd config
function members.defaults() end

--- The settings of the members server on this computer.
--- Fails: invalid, not_found
--- ```lua
--- print(select(2, require("accounts.members").loadConfig("/none")))
--- ```
---@param path? string  Default `CONFIG`.
---@return trunkline.cfg.Membersd? config
---@return string? code
---@return string? message
function members.loadConfig(path) end

--- The people kept under `config.data`.
---@param config trunkline.cfg.Membersd
---@return accounts.members.Db db
function members.open(config) end

--- Serves the members port on a scheduler with the site's certificate.
--- Fails: in_use, limit, invalid
---@param db accounts.members.Db
---@param scheduler trunkline.net.Scheduler
---@param log? fun(text: string)  Default none.
---@return trunkline.net.Server? server
---@return string? code
---@return string? message
function members.serve(db, scheduler, log) end

--- This computer's membership for one kind of service, or nil when it has not joined.
---@param service string  "mail", "phone", "chat", "print" or "web".
---@return accounts.members.Client? client
function members.client(service) end

--- Joins the members of a domain with a code from `membersd code <service>`.
--- Fails: invalid, unreachable, denied, rate_limited, expired, code
---@async
---@param service string
---@param domain string  Such as `acme.mc`.
---@param joinCode string
---@return accounts.members.Client? client
---@return string? code
---@return string? message
function members.join(service, domain, joinCode) end

--- Joins on the computer which keeps the members; no code is needed there.
--- Fails: invalid, limit
---@param service string
---@param config trunkline.cfg.Membersd
---@return accounts.members.Client? client
---@return string? code
---@return string? message
function members.joinLocal(service, config) end

--- Forgets the membership of a service.
---@param service string
---@return true ok
function members.leave(service) end

--- The `<program> members join|leave` command of a service.
---@private
function members.command(service, program, argv) end

--- How a web application signs members in: from the store when `membersd` keeps them on this computer, else with
--- the key `webd members join` got.
---@param options? accounts.members.SiteOptions  Default: none set.
---@return accounts.members.Site site
function members.site(options) end

--- A path on this site which "Sign in with" may return to.
---@param path any
---@return boolean valid
function members.validBack(path) end

--- Local accounts and members behind the interface of `web.users`. A local account wins.
---@param dir string
---@param options? trunkline.web.UserOptions  Default: every field's own default.
---@return trunkline.web.Users users
function members.users(dir, options) end

--- One page of the members application: "signin", "join" or "account". In a secure site `app/signin.lua` holds
--- `return require("accounts.members").page("signin")`.
---@param name "signin"|"join"|"account"
---@return fun(request: trunkline.web.Request, response: trunkline.web.Response)? handler
function members.page(name) end

--- Whether a site's folder is a trunkline.app site, which signs members in at its own `/signin`.
--- ```lua
--- local members = require("accounts.members")
--- print(members.ownSignIn("/www"))
--- ```
---@param root string
---@return boolean own
function members.ownSignIn(root) end

--- The address where an invitation code is typed; nil when this computer's webd serves no join page for it.
--- ```lua
--- local members = require("accounts.members")
--- print(members.joinLink({ host = "members.a.craft" }, "1234"))
--- ```
---@param config trunkline.cfg.Membersd
---@param code string
---@return string? url
function members.joinLink(config, code) end

--- Writes the three page files into a site's folder. Returns the files made. A trunkline.app site is refused
--- (`exists`): it signs members in itself.
--- Fails: exists, limit
--- ```lua
--- local members = require("accounts.members")
--- print(#members.mount("/clubsite"))
--- ```
---@param root string
---@return string[]? made
---@return string? code
---@return string? message
function members.mount(root) end

--- For `members.site`.
---@class accounts.members.SiteOptions
---@field host? string  This site's name; needed for "Sign in with". Default none.

--- For `Db:add`.
--- Example: { name = "ada", password = "hunter22" }
---@class accounts.members.NewPerson
---@field name? string  Without it the call fails.
---@field password? string  6 to 128 characters. Default: the member is "invited".
---@field display? string  At most 40. Default: the name.
---@field roles? string[]  At most 8 small words. Default `{"member"}`; the first member is "owner".
---@field services? table<string, boolean>  Default: all.
---@field number? string|boolean  "" or missing picks the lowest free one, false gives none. Default picks.

--- For `Db:invite`.
---@class accounts.members.InviteOptions
---@field name? string  Reserved for them. Default none.
---@field roles? string[]  Default `{"member"}`.
---@field services? table<string, boolean>  Default: all.
---@field number? string|boolean  As in `NewPerson`. Default picks.

--- A member as the server keeps them.
--- Example: { name = "ada", uid = "u1", display = "Ada", roles = { "owner" }, services = { web = true }, state = "active", created = 1735000000, seq = 3 }
---@class accounts.members.Person
---@field name string
---@field uid string
---@field display string
---@field roles string[]
---@field services table<string, boolean>
---@field state "invited"|"active"|"suspended"
---@field number? string  Missing without phone service.
---@field created integer  Seconds since 1970.
---@field seq integer  Number of the last change.
---@field salt? string  Missing while invited.
---@field iterations? integer  Missing while invited.
---@field verifier? string  Missing while invited. Treat it like a password.
---@field tag? string  Changes with the password. Missing while invited.
---@field confirmed? table<string, string>  What a code was answered for. Missing before.
---@field devices? table[]  Passwords of phones set up. Missing without one.

--- A member as a web site sees them.
--- Example: { name = "ada", uid = "u1", display = "Ada", roles = { "owner" }, tag = "ab12", since = 1735000000 }
---@class accounts.members.WebPerson
---@field name string
---@field uid? string  Missing from an older server.
---@field display string
---@field roles? string[]  Missing when the server gives none.
---@field tag? string  Missing when the server gives none.
---@field since? integer  When added, seconds. Missing when unknown.
---@field foreign? boolean  Missing unless signed in with another domain.
---@field domain? string  Missing unless foreign.
---@field number? string  Missing unless the server gives one.

--- A waiting invitation.
--- Example: { key = "ab", roles = { "member" }, expires = 1735600000 }
---@class accounts.members.Invite
---@field key string  To take it back with.
---@field name? string  Missing when not reserved.
---@field roles string[]
---@field expires integer  Seconds since 1970.

--- The people, on the computer which keeps them.
--- Probe: (function() local m = require("accounts.members"); local c = m.defaults(); c.domain, c.data = "probe.mc", "/probe-people"; return m.open(c) end)()
---@class accounts.members.Db
---@field config trunkline.cfg.Membersd
---@field private people table
---@field private data table
---@field private attempts table
---@field private failures table
---@field private guesses table
---@field private allGuesses table
---@field private signups table
---@field private requests table
local Db = {}

--- Adds a line to the journal.
---@param who? string  Default "console".
---@param what string
function Db:journal(who, what) end

--- The last lines of the journal: who did what, and when (seconds).
---@param count? integer  Default 20.
---@return string[] lines
function Db:history(count) end

--- One member by name.
---@param name string
---@return accounts.members.Person? person
---@return string? code
---@return string? message
function Db:get(name) end

--- Everybody, by name.
---@return accounts.members.Person[] people
function Db:list() end

--- Whether an account of this name was removed, as far as the records go back.
---@param name string
---@return boolean removed
function Db:wasRemoved(name) end

--- Whether a name can be given out: true and the invited record, if any.
--- Fails: invalid, exists
---@param name string
---@return true? ok
---@return accounts.members.Person|string? personOrCode
---@return string? message
function Db:free(name) end

--- Adds a member.
--- Fails: invalid, exists, limit
---@param fields accounts.members.NewPerson
---@param who? string  Written to the journal. Default "console".
---@return accounts.members.Person? person
---@return string? code
---@return string? message
function Db:add(fields, who) end

--- Sets a new password; signed-in sessions end.
--- Fails: invalid, not_found, limit
---@param name string
---@param password string  6 to 128 characters.
---@param who? string  Default: the member.
---@return accounts.members.Person? person
---@return string? code
---@return string? message
function Db:setPassword(name, password, who) end

--- Notes that the member answered a code sent to their address or number.
--- Fails: conflict, not_found, limit
---@param name string
---@param by "mail"|"phone"
---@param target string
---@return accounts.members.Person? person
---@return string? code
---@return string? message
function Db:confirm(name, by, target) end

--- Suspends a member.
--- Fails: not_found, denied, limit
---@param name string
---@param actor? string  A member doing it: owner, or staff over a member. Default: the console.
---@return accounts.members.Person? person
---@return string? code
---@return string? message
function Db:suspend(name, actor) end

--- Lifts a suspension.
--- Fails: not_found, denied, limit
---@param name string
---@param actor? string  Default: the console.
---@return accounts.members.Person? person
---@return string? code
---@return string? message
function Db:resume(name, actor) end

--- Only an owner changes roles, and there is always one owner.
--- Fails: not_found, denied, invalid, limit
---@param name string
---@param roles string[]
---@param actor? string  Default: the console.
---@return accounts.members.Person? person
---@return string? code
---@return string? message
function Db:setRoles(name, roles, actor) end

--- Removes a member. `mail` "keep" (7 days) or "delete".
--- Fails: not_found, denied, limit
---@param name string
---@param mail? "keep"|"delete"  Default "keep".
---@param actor? string  Default: the console.
---@return true? ok
---@return string? code
---@return string? message
function Db:remove(name, mail, actor) end

--- The member when the password is right.
--- Fails: denied, rate_limited
---@param name string
---@param password string
---@param address? string  Of the visitor, for the limit of tries. Default "".
---@return accounts.members.Person? person
---@return string? code
---@return string? message
function Db:check(name, password, address) end

--- A single-use invitation code, good for 7 days; at most 100 wait.
--- Fails: limit, exists, invalid, denied
---@param options? accounts.members.InviteOptions  Default: every field's own default.
---@param who? string  Default: the console.
---@return string? code
---@return string? why
---@return string? message
function Db:invite(options, who) end

--- The waiting invitations.
---@return accounts.members.Invite[] invites
function Db:invites() end

--- Takes an invitation back.
--- Fails: not_found, limit
---@param key string
---@param who? string  Default: the console.
---@return true? ok
---@return string? code
---@return string? message
function Db:revoke(key, who) end

--- The invitation behind a code. A wrong code counts against the address.
--- Fails: denied, rate_limited
---@param text string
---@param address string
---@return table? invitation
---@return string? code
---@return string? message
function Db:invitation(text, address) end

--- Uses an invitation: the person picks a name (unless reserved) and a password.
--- Fails: denied, rate_limited, invalid, exists, limit
---@param text string
---@param name? string  Default: the reserved name.
---@param password string
---@param address string
---@param display? string  Default: the name.
---@return accounts.members.Person? person
---@return string? code
---@return string? message
function Db:accept(text, name, password, address, display) end

--- Signs up without an invitation, where the owner switched that on.
--- Fails: denied, rate_limited, exists, invalid, limit
---@param name string
---@param password string
---@param address string
---@param display? string  Default: the name.
---@return accounts.members.Person? person
---@return string? code
---@return string? message
function Db:signup(name, password, address, display) end

--- A code a service types in to join: single use, 10 minutes.
--- Fails: invalid, limit
---@param service string
---@param who? string  Default: the console.
---@param preset? string  Use this code (at least 8 characters). Default: a new one.
---@param seconds_? integer  Default 600.
---@return string? code
---@return string? why
---@return string? message
function Db:joinCode(service, who, preset, seconds_) end

--- The service keys by id: `{service, key, from, added}`.
---@return table<string, table> keys
function Db:keys() end

--- Keeps the public key of a service.
--- Fails: limit
---@param service string
---@param key string
---@param from string
---@return string? id
---@return string? code
---@return string? message
function Db:addKey(service, key, from) end

--- Removes a service key.
--- Fails: not_found, limit
---@param id string
---@param who? string  Default: the console.
---@return true? ok
---@return string? code
---@return string? message
function Db:dropKey(id, who) end

--- Answers one request of a service.
---@private
function Db:handle(request, address) end

---@private
function Db:_meta() end

---@private
function Db:_giveUid(person) end

---@private
function Db:_giveUids() end

---@private
function Db:_save(person, who, what) end

---@private
function Db:_number(wanted, except) end

---@private
function Db:_otherOwner(name) end

---@private
function Db:_secret() end

--- A service's side of the membership.
--- No probe: it needs a members server.
---@class accounts.members.Client
---@field service string
---@field domain string
---@field host string
---@field people table<string, table>  What it heard of each member.
local Client = {}

--- The salt and iterations to prove a password with.
---@async
---@param name string
---@return table? reply
---@return string? code
---@return string? message
function Client:challenge(name) end

--- The member when the proof is right.
--- Fails: denied, rate_limited, invalid, unreachable
---@async
---@param name string
---@param serverName string
---@param nonce string
---@param proof string
---@return accounts.members.WebPerson? person
---@return string? code
---@return string? message
function Client:verify(name, serverName, nonce, proof) end

--- For a service which was given the password itself, such as a web form over https.
--- Fails: denied, rate_limited, unreachable
---@async
---@param name string
---@param password string
---@return accounts.members.WebPerson? person
---@return string? code
---@return string? message
function Client:check(name, password) end

--- Asks what changed; returns the removed people `{name, mail?}`.
--- Fails: unreachable, denied
---@async
---@return table[]? removed
---@return string? code
---@return string? message
function Client:sync() end

--- The kept entry of a member, or nil.
---@param name string
---@return table? person
function Client:person(name) end

--- Keeps in step for ever, calling `changed(removed)` after each answer.
---@async
---@param changed? fun(removed: table[])  Default none.
function Client:watch(changed) end

--- Whether an account of this name was seen to leave.
---@param name string
---@return boolean removed
function Client:wasRemoved(name) end

--- Writes the membership to disk.
---@return true? ok
---@return string? code
---@return string? message
function Client:save() end

---@private
function Client:_call(op, body) end

--- A web site's members.
--- Probe: require("accounts.members").site({ host = "probe.mc" })
---@class accounts.members.Site
---@field host? string  Missing unless given.
---@field domain? string  Missing without members.
---@field db? accounts.members.Db  Missing unless they are kept here.
---@field client? accounts.members.Client  Missing unless joined.
local Site = {}

--- The member when the password is right.
--- Fails: denied, rate_limited, not_found, unreachable
---@async
---@param name string
---@param password string
---@param address? string  For the limit of tries. Default "".
---@return accounts.members.WebPerson? person
---@return string? code
---@return string? message
function Site:check(name, password, address) end

--- The member as they are now, or nil when suspended, removed, or nothing is known for a minute.
---@async
---@param name string
---@return accounts.members.WebPerson? person
function Site:active(name) end

--- The uid of the member who has this name now, or nil.
---@async
---@param name string
---@return string? uid
function Site:uid(name) end

--- Whether an account of this name is on record as removed.
---@param name string
---@return boolean removed
function Site:wasRemoved(name) end

--- Signs a member in on this visitor's session, after `check` or `accept`.
---@param request trunkline.web.Request
---@param response trunkline.web.Response
---@param person accounts.members.WebPerson|accounts.members.Person
---@return trunkline.web.Session session
function Site:signIn(request, response, person) end

--- Ends the visitor's member session.
---@param request trunkline.web.Request
---@param response trunkline.web.Response
function Site:signOut(request, response) end

--- The signed-in member of this visit, or nil; checked every time.
---@async
---@param request trunkline.web.Request
---@param response trunkline.web.Response
---@return accounts.members.WebPerson? person
---@return trunkline.web.Session session
function Site:user(request, response) end

--- Whether a name is a member's, suspended ones too; true while nothing has been heard from the members server.
---@async
---@param name string
---@return boolean taken
function Site:taken(name) end

--- Where to send a visitor to sign in with another domain's members.
---@param request trunkline.web.Request
---@param response trunkline.web.Response
---@param options table  `{host = their members host, back = the path to return to}`.
---@return string url
function Site:signInUrl(request, response, options) end

--- On the page named by `back`: checks the signed token in `?signin=` and signs the visitor in. The token works
--- once, here, for this visitor.
--- Fails: invalid, untrusted, expired
---@async
---@param request trunkline.web.Request
---@param response trunkline.web.Response
---@return accounts.members.WebPerson? person
---@return string? code
---@return string? message
function Site:accept(request, response) end

return members
