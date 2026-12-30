---@meta mailer.server
--- Not part of the mod: this module is in `examples/mail/`. With the folder in `/pkg/mail`, set
--- `package.path = "/pkg/mail/?.lua;" .. package.path` before `require("mailer.server")`.
---
--- On: computer
---
--- Mail server storage, protocol and outgoing queue (`maild` uses it). Every call reads the files again, so it runs
--- beside the running server. An address is `name@domain`; a folder is "inbox", "sent" or "trash".

--- Accounts, mailboxes, queue and server.
--- ```lua
--- local mailserver = require("mailer.server")
--- local config = mailserver.defaults()
--- config.domains, config.data = { "farm.mc" }, "/mail"
--- assert(mailserver.addUser(config, "ada@farm.mc", "hunter22"))
--- print(mailserver.users(config)[1])
--- print(mailserver.usage(config, "ada@farm.mc"))
--- ```
---@class mailer.server
local server = {}

--- The default settings.
---@return trunkline.cfg.Maild config
function server.defaults() end

--- The settings of a file over the defaults.
--- Fails: invalid, data_unreadable
---@param path string
---@return trunkline.cfg.Maild? config
---@return string? code
---@return string? message
function server.loadConfig(path) end

--- Whether a domain is one of this server's.
---@param config trunkline.cfg.Maild
---@param domain string  Small letters.
---@return boolean isLocal
function server.isLocal(config, domain) end

--- The account record of a local address, or nil.
---@param config trunkline.cfg.Maild
---@param address string
---@return trunkline.auth.Record? record
function server.account(config, address) end

--- Makes an account.
--- Fails: invalid, not_found, exists, storage_full
---@param config trunkline.cfg.Maild
---@param address string
---@param password string  4 to 256 characters.
---@return true? ok
---@return string? code
---@return string? message
function server.addUser(config, address, password) end

--- Changes a password. "denied" for a member of the domain.
--- Fails: not_found, denied, invalid, storage_full
---@param config trunkline.cfg.Maild
---@param address string
---@param password string  4 to 256 characters.
---@return true? ok
---@return string? code
---@return string? message
function server.setPassword(config, address, password) end

--- Deletes an account and all its mail.
--- Fails: not_found
---@param config trunkline.cfg.Maild
---@param address string
---@return true? ok
---@return string? code
---@return string? message
function server.removeUser(config, address) end

--- The mailbox of a member of the domain, made if needed. A local account of the same name wins: nil.
---@param config trunkline.cfg.Maild
---@param address string
---@param tag? string  The member's sign-in tag. Default none.
---@param off? boolean  Suspended. Default false.
---@return table? record
function server.memberBox(config, address, tag, off) end

--- Makes member mailboxes match a members client. Mail of a removed member is kept a week or deleted.
---@param config trunkline.cfg.Maild
---@param client accounts.members.Client
---@param removed? table[]  As `client:sync()` returns it. Default none.
function server.syncMembers(config, client, removed) end

--- The addresses of all accounts.
---@param config trunkline.cfg.Maild
---@return string[] addresses
function server.users(config) end

--- The local accounts an address delivers to; aliases are followed four deep.
---@param config trunkline.cfg.Maild
---@param address string
---@return string[] addresses
function server.expand(config, address) end

--- Bytes charged against the quota, and the number of messages.
---@param config trunkline.cfg.Maild
---@param address string
---@return integer bytes  At least 500 a message.
---@return integer count
function server.usage(config, address) end

--- The quota of an account in bytes.
---@param config trunkline.cfg.Maild
---@param address string
---@return integer bytes
function server.quota(config, address) end

--- Sets an account's own quota.
--- Fails: not_found, invalid, storage_full
---@param config trunkline.cfg.Maild
---@param address string
---@param bytes? integer  At least 1024. Without it the setting's `quota`.
---@return true? ok
---@return string? code
---@return string? message
function server.setQuota(config, address, bytes) end

--- Puts a message into a folder of a local account. Returns its uid, or 0 when the inbox already had it.
--- Fails: not_found, storage_full, limit
---@param config trunkline.cfg.Maild
---@param address string
---@param message mailer.server.Message
---@param options? mailer.server.PutOptions  Default: the inbox, unread.
---@return integer? uid
---@return string? code
---@return string? message
---@return boolean? permanent  True when trying again will not help.
function server.put(config, address, message, options) end

--- The folders with their counts.
---@param config trunkline.cfg.Maild
---@param address string
---@return mailer.server.Folder[] folders
function server.folders(config, address) end

--- Messages of a folder, newest first, and the number of message files.
--- Fails: invalid
---@param config trunkline.cfg.Maild
---@param address string
---@param folder "inbox"|"sent"|"trash"
---@param offset? integer  From the newest. Default 0.
---@param limit? integer  1 to 25. Default 25.
---@return table[]? messages  Summaries: `{uid, id, from, to, more, date, subject, read, attachments, size}`.
---@return integer|string totalOrCode
---@return string? message
function server.list(config, address, folder, offset, limit) end

--- A whole message. Reading it marks it read.
--- Fails: invalid, not_found
---@param config trunkline.cfg.Maild
---@param address string
---@param folder "inbox"|"sent"|"trash"
---@param uid integer
---@param peek? boolean  Leave it unread. Default false.
---@return trunkline.mail.Message? mail
---@return string? code
---@return string? message
function server.fetch(config, address, folder, uid, peek) end

--- Marks a message read or unread.
--- Fails: invalid, not_found, storage_full
---@param config trunkline.cfg.Maild
---@param address string
---@param folder "inbox"|"sent"|"trash"
---@param uid integer
---@param read boolean
---@return true? ok
---@return string? code
---@return string? message
function server.mark(config, address, folder, uid, read) end

--- Moves a message to another folder.
--- Fails: invalid, not_found
---@param config trunkline.cfg.Maild
---@param address string
---@param folder "inbox"|"sent"|"trash"
---@param uid integer
---@param to "inbox"|"sent"|"trash"
---@return true? ok
---@return string? code
---@return string? message
function server.move(config, address, folder, uid, to) end

--- Moves a message to the trash; one already there is deleted.
--- Fails: invalid, not_found
---@param config trunkline.cfg.Maild
---@param address string
---@param folder "inbox"|"sent"|"trash"
---@param uid integer
---@return true? ok
---@return string? code
---@return string? message
function server.delete(config, address, folder, uid) end

--- Waiting messages, oldest first. Only to be read.
---@param config trunkline.cfg.Maild
---@return mailer.server.Queued[] queue
function server.queue(config) end

--- Removes a message from the queue.
--- Fails: invalid, not_found
---@param config trunkline.cfg.Maild
---@param id string
---@return true? ok
---@return string? code
---@return string? message
function server.dequeue(config, id) end

--- Makes every waiting message due now.
---@param config trunkline.cfg.Maild
---@return integer count
function server.flush(config) end

--- One delivery attempt for a queued message.
---@async
---@param config trunkline.cfg.Maild
---@param id string
---@param log fun(line: string)
function server.process(config, id, log) end

--- Answers one request of the mail protocol.
---@async
---@param context mailer.server.Connection  State of one connection.
---@param request table  Decoded request with `op`.
---@return table reply  `{ok = true, ...}` or `{ok = false, code, message}`.
function server.handle(context, request) end

--- Listens and delivers on a net scheduler.
--- Fails: invalid, data_unreadable, storage_full, in_use
---@param options mailer.server.StartOptions
---@return mailer.server.Running? running
---@return string? code
---@return string? message
function server.start(options) end

--- A message for `put`.
--- No example: no value captured from a run.
---@class mailer.server.Message
---@field id string
---@field date integer  Seconds since 1970.
---@field from string  "" for a notice of failure.
---@field to string[]
---@field subject string
---@field body string
---@field headers table<string, string>
---@field attachments? trunkline.mail.Attachment[]  Default none.

--- For `put`.
---@class mailer.server.PutOptions
---@field folder? "inbox"|"sent"|"trash"  Default "inbox".
---@field read? boolean  Default false.
---@field bounce? boolean  May use the reserve above the quota. Default false.

--- A folder.
--- No example: no value captured from a run.
---@class mailer.server.Folder
---@field name "inbox"|"sent"|"trash"
---@field total integer
---@field unread integer

--- A waiting message of the queue.
--- No example: no value captured from a run.
---@class mailer.server.Queued
---@field id string
---@field from string
---@field to string[]
---@field created integer  Seconds.
---@field attempts integer
---@field next integer  When it is tried again, seconds.
---@field error? string  Missing before a failed attempt.

--- What `handle` knows of a connection.
--- No example: it holds a live connection.
---@class mailer.server.Connection
---@field config trunkline.cfg.Maild
---@field conn trunkline.net.Conn
---@field log fun(line: string)
---@field allow fun(key: string, limit: integer, window: number, record?: boolean): boolean  A rate limit.
---@field secret string
---@field wake fun()  Tells the queue there is new mail.
---@field members? accounts.members.Client  Missing without members.

--- For `start`.
---@class mailer.server.StartOptions
---@field scheduler trunkline.net.Scheduler
---@field config fun(): trunkline.cfg.Maild?, string?, string?  The settings now, or nil, code, message.
---@field log? fun(line: string)  Default: nothing is logged.
---@field members? accounts.members.Client  Default: no members.

--- A started server.
--- No example: it is a live server.
---@class mailer.server.Running
---@field close fun()  Stops it.

return server
