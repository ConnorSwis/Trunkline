---@meta hosting.tenants
--- Not part of the mod: this module is in `examples/hosting/`. With the folder in `/pkg/hosting`, set
--- `package.path = "/pkg/hosting/?.lua;" .. package.path` before `require("hosting.tenants")`.
---
--- On: computer, turtle
---
--- Several customers' sites on one computer: accounts, space, their files, serving them with a few ready parts,
--- and their own domains. No customer code is run. `hosting.hostd` builds a storefront on it.
--- A page of a customer may hold `{{counter}}`, `{{guestbook}}` and `{{contact}}`.

--- Open a host and check names.
--- ```lua
--- local tenants = require("hosting.tenants")
--- local host = tenants.open({ domain = "plots.mc", members = false, open = true,
---   maxCustomers = 8, price = 0, quota = 40000 }, "/srv/plots")
--- assert(host:signup("ann", "hunter22"))
--- assert(host:put("ann", "index.html", "<h1>Ann's allotment</h1>"))
--- print(#host:customers(), host:read("ann", "index.html"))
--- ```
---@class hosting.tenants
---@field MAX_FILE integer  Bytes of one file, 12288.
---@field MAX_FILES integer  20.
---@field FILE_COST integer  Bytes each file counts beside its size, 256.
---@field MAX_ENTRIES integer  Guestbook entries or messages kept, 30.
---@field MAX_TEXT integer  200.
---@field RESERVE integer  Disk bytes kept free, 40000.
---@field MAX_DOMAINS integer  Own domains of a customer, 4.
---@field MAX_PENDING integer  Domain requests waiting on the host, 8.
---@field MAX_SERVED integer  Domains served, 31.
---@field PENDING_HOURS integer  24.
---@field COUNTER_SECONDS integer  60.
---@field CHECK_SECONDS integer  3600.
---@field TYPES table<string, string>  Content type by ending: html, txt, nfp, bimg.
---@field Host table  The methods of a host.
local tenants = {}

--- Whether a name may be a customer: 2 to 20 small letters, digits or -, not ending in -, and not a kept one
--- such as `www` or `admin`.
---@param name any
---@return boolean valid
function tenants.validName(name) end

--- Whether a customer's file may have this name: at most one folder and 48 characters, a known ending.
---@param path any
---@return boolean valid
function tenants.validPath(path) end

--- A customer's own domain in the form it is kept in, or nil.
---@param domain any
---@return string? name
function tenants.domainName(domain) end

--- A host in a folder.
---@param config hosting.tenants.Config
---@param dir? string  Default "/srv/hostd".
---@return hosting.tenants.Host host
function tenants.open(config, dir) end

--- Whether a site belongs to a signed-in person.
---@param info table  The site's record, as `info` gives it.
---@param identity? string  "ada", or "ada@their.craft" for a visitor of another domain. Without it, a password sign-in: the site must have no owner and, if it has an id, this `uid`.
---@param since? number  When the person was added, seconds. Default: not checked.
---@param uid? string  The account id. Default: none.
---@return boolean theirs
function tenants.theirs(info, identity, since, uid) end

--- Answers with a small page: a title and a line of text.
---@param response trunkline.web.Response
---@param status integer
---@param title string
---@param text string
function tenants.say(response, status, title, text) end

--- The settings of a host (`/etc/hostd.cfg` for `hostd`).
--- No example: it is a settings file.
---@class hosting.tenants.Config
---@field domain string
---@field quota integer  Bytes for a customer.
---@field maxCustomers integer
---@field price number  0: every site is served; otherwise only until `paidUntil`.
---@field days? number  Used by `hostd`. Default: not used here.
---@field open boolean  Anyone may sign up.
---@field members? boolean  False: no members of the domain. Default true.
---@field signInWith? string  Another domain whose people may sign in. Default: none.

--- One host.
--- Probe: require("hosting.tenants").open({ domain = "probe.mc", members = false, open = true, quota = 40000, maxCustomers = 1, price = 0 }, "/probe-host")
---@class hosting.tenants.Host
---@field config hosting.tenants.Config
---@field dir string
---@field users trunkline.web.Users  Accounts with a password here.
---@field accounts table  Members and visitors (`accounts.portal`).
---@field signups trunkline.limit.Limit  3 an hour for each key.
---@field posts trunkline.limit.Limit  3 a minute for each key.
---@field private counts table
---@field private checked? number
local Host = {}

---@private
function Host:_room() end
---@private
function Host:_count(name, info) end
---@private
function Host:_parts(name, info, page, path) end
---@private
function Host:_domains() end
---@private
function Host:_saveDomains(value) end

--- The folder of a customer.
---@param name string
---@return string path
function Host:folder(name) end

--- A customer's record, or nil.
---@param name string
---@return hosting.tenants.Info? info
function Host:info(name) end

--- Writes a customer's record.
--- Fails: limit
---@param name string
---@param info hosting.tenants.Info
---@return true? ok
---@return string? code
---@return string? message
function Host:saveInfo(name, info) end

--- The names of the customers, in order.
---@return string[] names
function Host:customers() end

--- A customer's files, and the bytes they cost against the quota.
---@param name string
---@return hosting.tenants.File[] files
---@return integer used
function Host:files(name) end

--- One file of a customer.
--- Fails: not_found, denied
---@param name string
---@param path string
---@return string? data
---@return string? code
---@return string? message
function Host:read(name, path) end

--- Writes a customer's file.
--- Fails: not_found, denied, invalid, limit
---@param name string
---@param path string
---@param content string
---@return true? ok
---@return string? code
---@return string? message
function Host:put(name, path, content) end

--- Deletes a customer's file.
--- Fails: not_found
---@param name string
---@param path string
---@return true? ok
---@return string? code
---@return string? message
function Host:delete(name, path) end

--- Deletes a customer: site, domains and password account.
--- Fails: invalid
---@param name string
---@return true? ok
---@return string? code
---@return string? message
function Host:remove(name) end

--- The account id of a password account, or nil.
---@param name string
---@return string? uid
function Host:uid(name) end

--- The site which belongs to a signed-in person.
---@param identity string
---@param since? number  Default: not checked.
---@param uid? string  Default: none.
---@return string? name
function Host:owned(identity, since, uid) end

--- A site without a password, for someone signed in with their domain's account.
--- Fails: invalid, denied, exists, limit
---@param name string
---@param identity string
---@param uid? string  Default: none.
---@return true? ok
---@return string? code
---@return string? message
function Host:claimName(name, identity, uid) end

--- A new account and site.
--- Fails: invalid, denied, exists, limit, rate_limited
---@param name string
---@param password string  6 to 128 characters.
---@return true? ok
---@return string? code
---@return string? message
function Host:signup(name, password) end

--- Whether a site is served now.
---@param info hosting.tenants.Info
---@return boolean live
function Host:live(info) end

--- Moves `paidUntil` on by so many days. It moves no money.
--- Fails: not_found, limit
---@param name string
---@param days number
---@return true? ok
---@return string? code
---@return string? message
function Host:extend(name, days) end

--- Writes the visits counted but not yet saved.
---@param force? boolean  All of them now. Default: those a minute old.
function Host:flush(force) end

--- Answers a request for a customer's site: files, ready parts and their forms.
---@async
---@param name string
---@param request trunkline.web.Request
---@param response trunkline.web.Response
function Host:site(name, request, response) end

--- A customer's own domains.
---@param name string
---@return hosting.tenants.Domain[] domains
function Host:domains(name) end

--- The customers waiting for a domain to be signed, and the one using it.
---@param domain string
---@return hosting.tenants.Request[] requests
function Host:domainRequests(domain) end

--- A customer asks to use a domain of their own: makes a key and returns its public half, which the domain's
--- owner signs (`cert sign <domain> <host>`).
--- Fails: not_found, denied, invalid, exists, limit, busy
---@async
---@param name string
---@param domain string
---@return string? pub
---@return string? code
---@return string? message
function Host:domainRequest(name, domain) end

--- Takes the signed certificate and serves the domain for the customer.
--- Fails: not_found, full, invalid, limit, untrusted, expired
---@async
---@param name string
---@param domain string
---@param certHex string
---@return true? ok
---@return string? code
---@return string? message
function Host:domainInstall(name, domain, certHex) end

--- Stops serving a domain for a customer and forgets its key.
--- Fails: not_found, invalid, limit
---@param name string
---@param domain string
---@return true? ok
---@return string? code
---@return string? message
function Host:domainRemove(name, domain) end

--- The customer of a served domain, or nil.
---@param domain string
---@return string? name
function Host:tenantFor(domain) end

--- What is served under customers' own domains, with their certificates and keys.
--- Fails: invalid
---@return hosting.tenants.Certificate[]? list
---@return string? code
---@return string? message
function Host:certificates() end

--- Drops lapsed requests and domains which changed hands or ran out; writes counters. Call it now and then; the
--- registry is asked at most once an hour.
---@async
function Host:maintain() end

--- A customer's record.
--- Example: { v = 1, created = 1798346419181, paidUntil = 0, uid = "ae035e64c72d14d0b" }
---@class hosting.tenants.Info
---@field v? integer  Format, set by `saveInfo`. Missing before it is written.
---@field created integer  Milliseconds since 1970.
---@field paidUntil integer  Milliseconds since 1970; 0: never.
---@field uid? string  Account id. Missing for some older sites.
---@field owner? string  Who signed in with their domain. Missing with a password account.
---@field suspended? boolean  Missing unless suspended.
---@field quota? integer  Missing: the host's.
---@field count? integer  Visits. Missing until counted.
---@field guestbook? hosting.tenants.Entry[]  Missing until signed.
---@field messages? hosting.tenants.Entry[]  Sent with the contact form. Missing until one comes.

--- A guestbook entry or a message.
--- No example: written by the forms.
---@class hosting.tenants.Entry
---@field who string
---@field text string
---@field at integer  Milliseconds since 1970.

--- One file.
--- Example: { path = "index.html", size = 48 }
---@class hosting.tenants.File
---@field path string
---@field size integer  Bytes.

--- A domain of a customer.
--- Example: { domain = "ann.mc", state = "waiting", pub = "d746536079c500918aac8774c58b82fb07e8f629b004d7bae59ac3586a4506b5" }
---@class hosting.tenants.Domain
---@field domain string
---@field state "on"|"waiting"
---@field expires? integer  When the certificate runs out. Missing while waiting.
---@field pub string  The key to be signed.

--- A customer and their key for a domain.
--- Example: { tenant = "ann", pub = "d746536079c500918aac8774c58b82fb07e8f629b004d7bae59ac3586a4506b5" }
---@class hosting.tenants.Request
---@field tenant string
---@field pub string

--- A served certificate. It holds the private key: do not send it anywhere.
--- No example: it holds a key.
---@class hosting.tenants.Certificate
---@field host string
---@field tenant string
---@field expires integer
---@field certificate string
---@field key string

return tenants
