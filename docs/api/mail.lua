---@meta trunkline.mail
--- On: computer, turtle
---
--- Mail: the client, and the rules it shares with the mail server.
--- The wire format is one JSON object per line over port 25. A failure is `{ok = false, code, message}`; the server
--- may answer with any of its codes, which the calls below pass on. A message is at most 32 KiB, attachments
--- 16 KiB of that (8 of them), 16 recipients.

--- Send, read and answer mail.
--- ```lua
--- local mail = require("trunkline.mail")
--- local ada = assert(mail.open("ada@peer.mc"))
--- assert(ada:login("hunter22"))
--- print(ada:submit({ to = "bob@peer.mc", subject = "Eggs", body = "12 today" }).id)
--- ada:close()
--- local bob = assert(mail.open("bob@peer.mc"))
--- assert(bob:login("hunter22"))
--- local newest = bob:list("inbox").messages[1]
--- local message = bob:fetch("inbox", newest.uid)
--- print(message.from, message.subject, message.body)
--- bob:move("inbox", newest.uid, "trash")
--- bob:close()
--- ```
---@class trunkline.mail
---@field PORT integer  25.
---@field SERVICE string  "mail".
---@field ACCOUNT_FILE string  "/.trunkline/mail.cfg".
---@field FOLDERS string[]  inbox, sent, trash.
---@field MAX_MESSAGE integer  Bytes of subject, body, headers and decoded attachments: 32768.
---@field MAX_ATTACHMENTS integer  Decoded bytes of all attachments: 16384.
---@field MAX_ATTACHMENT_COUNT integer  8.
---@field MAX_RECIPIENTS integer  16.
---@field MAX_SUBJECT integer  Bytes: 200.
---@field MAX_NAME integer  Bytes of an attachment name: 64.
---@field MAX_ENCODED integer  One message as JSON: 60000.
---@field MAX_LINE integer  65536.
---@field POLL_SECONDS integer  How often `receive` looks: 10.
---@field TRIES integer  How often `receive` hands over a failing message: 3.
local mail = {}

--- Whether a text is UTF-8 without control characters.
---@param text any
---@param multiline? boolean  Also allow tab and line breaks. Default false.
---@return boolean valid
function mail.validText(text, multiline) end

--- At most `max` bytes, never cutting a character in half.
---@param text string
---@param max integer
---@return string cut
function mail.truncate(text, max) end

--- "local@domain" in lower case, then the two parts.
--- Fails: invalid
--- ```lua
--- print(require("trunkline.mail").parseAddress("Ada@Farm.mc"))
--- ```
---@param text string
---@return string? address
---@return string nameOrCode
---@return string domainOrMessage
function mail.parseAddress(text) end

--- Distinct addresses from "a@x.mc, b@y.mc" or a list.
--- Fails: invalid, too_large
---@param text string|string[]
---@return string[]? addresses
---@return string? code
---@return string? message
function mail.parseRecipients(text) end

--- Whether a name is a plain file name.
---@param name string
---@return boolean valid
function mail.validName(name) end

--- A harmless local file name for a received attachment.
---@param name? string  Default "attachment".
---@return string name
function mail.safeName(name) end

--- Padded base64.
---@param data string
---@return string text
function mail.base64Encode(data) end

--- Strict padded base64, or nil.
---@param text string
---@return string? data
function mail.base64Decode(text) end

--- One JSON value on one line, with UTF-8 left as it is.
---@param value any
---@return string json
function mail.encode(value) end

--- A checked copy of a message and its size in bytes.
--- Fails: invalid, too_large
--- ```lua
--- local mail = require("trunkline.mail")
--- local copy, size = mail.checkMessage({ subject = "Hi", body = "x" })
--- print(copy.subject, size)
--- ```
---@param message trunkline.mail.Draft
---@return trunkline.mail.Content? message
---@return integer|string sizeOrCode
---@return string? why
function mail.checkMessage(message) end

--- An attachment from a file name and its bytes.
--- ```lua
--- local mail = require("trunkline.mail")
--- print(mail.attachment("map.txt", "north").data)
--- ```
---@param name string
---@param data string
---@return trunkline.mail.Attachment attachment
function mail.attachment(name, data) end

--- A draft answering a fetched message.
--- ```lua
--- local mail = require("trunkline.mail")
--- local draft = mail.reply({ from = "a@x.mc", to = { "me@x.mc" }, subject = "Tools", body = "Back?" }, "me@x.mc")
--- print(draft.to, draft.subject)
--- ```
---@param message trunkline.mail.Source
---@param own string  Your address.
---@param all? boolean  Include the other recipients. Default false.
---@return trunkline.mail.Draft draft
function mail.reply(message, own, all) end

--- A draft passing a message on, with its attachments; `to` is empty.
---@param message trunkline.mail.Source
---@return trunkline.mail.Draft draft
function mail.forward(message) end

--- The mail hosts of a domain (its MX records), best first.
--- Fails: not_found, unreachable, timeout, refused, invalid
---@async
---@param domain string
---@return string[]? hosts
---@return string? code
---@return string? message
function mail.servers(domain) end

--- Connects to the server of an address.
--- Fails: invalid, not_found, unreachable, timeout, refused, reset, closed
---@async
---@param address string  `name@domain`.
---@param options? trunkline.mail.OpenOptions  Default: the domain's MX, port 25, 10 s.
---@return trunkline.mail.Session? session
---@return string? code
---@return string? message
function mail.open(address, options) end

--- Hands every unread message of the inbox to `onMessage`, oldest first, and keeps looking until `stopped()`.
--- A message is marked read once the function returns (other than false); one which fails 3 times is left unread
--- until the next start. Returns true, or the login's failure.
--- Fails: denied, invalid
--- ```lua
--- local mail = require("trunkline.mail")
--- local got
--- mail.receive({ address = "bob@peer.mc", password = "hunter22" }, function(message)
---   got = message.subject
--- end, function() return os.clock() > 3 end)
--- print(got or "nothing new")
--- ```
---@async
---@param account trunkline.mail.Account
---@param onMessage fun(message: trunkline.mail.Message): boolean?
---@param stopped? fun(): boolean  Default: never stops.
---@return true? ok
---@return string? code
---@return string? message
function mail.receive(account, onMessage, stopped) end

--- The saved account, or nil.
---@param path? string  Default `ACCOUNT_FILE`.
---@return trunkline.mail.Account? account
function mail.loadAccount(path) end

--- Writes the account file.
---@param account trunkline.mail.Account
---@param path? string  Default `ACCOUNT_FILE`.
---@return true? ok
---@return string? code
---@return string? message
function mail.saveAccount(account, path) end

--- Deletes the account file.
---@param path? string  Default `ACCOUNT_FILE`.
function mail.forgetAccount(path) end

--- For `mail.open`.
---@class trunkline.mail.OpenOptions
---@field server? string  Host or address. Default: the domain's MX.
---@field port? integer  Default 25.
---@field timeout? number  Seconds for each step. Default 10.

--- An account kept in `/.trunkline/mail.cfg`.
--- Example: { address = "ada@farm.mc", login = { salt = "0a", iterations = 4000, verifier = "0b" } }
---@class trunkline.mail.Account
---@field address string
---@field password? string  Missing when `login` is kept.
---@field login? trunkline.mail.Login  Missing when `password` is given.
---@field server? string  Missing: the domain's MX.

--- What `Session:login` returns, to log in again without the password.
--- Example: { salt = "0a", iterations = 4000, verifier = "0b" }
---@class trunkline.mail.Login
---@field salt string  Hex.
---@field iterations integer
---@field verifier string  Hex. Treat it like the password.

--- One attachment.
--- Example: { name = "map.txt", type = "text/plain", data = "bm9ydGg=" }
---@class trunkline.mail.Attachment
---@field name string  A plain file name of at most 64 bytes.
---@field type string  Default "application/octet-stream".
---@field data string  Base64.

--- What to send.
--- Example: { to = "bob@farm.mc", subject = "Eggs", body = "12", headers = {}, attachments = {} }
---@class trunkline.mail.Draft
---@field to? string|string[]  Missing only in a draft not ready to submit.
---@field bcc? string|string[]  They get it; no copy names them. `to` is still needed. Default none.
---@field subject? string  Default "".
---@field body? string  Default "".
---@field headers? table<string, string>  At most 16. Default none.
---@field attachments? trunkline.mail.Attachment[]  Default none.

--- A checked message.
--- Example: { subject = "Eggs", body = "12", headers = {}, attachments = {} }
---@class trunkline.mail.Content
---@field subject string
---@field body string
---@field headers table<string, string>
---@field attachments trunkline.mail.Attachment[]

--- What `reply` and `forward` read of a message; a fetched `Message` has it all.
--- No example: any part of a `Message`.
---@class trunkline.mail.Source
---@field from string  Who wrote it.
---@field to? string[]  Missing: nobody else to reply to.
---@field id? string  Missing: the reply names no earlier message.
---@field subject? string  Missing: none.
---@field body? string  Missing: nothing is quoted.
---@field attachments? trunkline.mail.Attachment[]  Missing: none.

--- A fetched message.
--- Example: { uid = 1, id = "9a@farm.mc", from = "ada@farm.mc", to = { "bob@farm.mc" }, date = 1735000000, read = false, subject = "Eggs", body = "12", headers = {}, attachments = {} }
---@class trunkline.mail.Message : trunkline.mail.Source
---@field uid integer  In its folder.
---@field id string  The accepting server's.
---@field from string
---@field to string[]
---@field date number  The server's.
---@field read boolean  As it was before this fetch.
---@field subject string
---@field body string
---@field headers table<string, string>
---@field attachments trunkline.mail.Attachment[]

--- A row of `Session:list`.
--- Example: { uid = 1, id = "9a@farm.mc", from = "ada@farm.mc", to = { "bob@farm.mc" }, more = 0, date = 1735000000, subject = "Eggs", read = false, attachments = 0, size = 40 }
---@class trunkline.mail.Summary
---@field uid integer
---@field id string
---@field from string
---@field to string[]  The first 4.
---@field more integer  Recipients not listed.
---@field date number
---@field subject string
---@field read boolean
---@field attachments integer
---@field size integer

--- What `Session:list` returns.
--- Example: { ok = true, total = 0, offset = 0, messages = {} }
---@class trunkline.mail.Page
---@field ok boolean
---@field total integer
---@field offset integer
---@field messages trunkline.mail.Summary[]  Newest first, at most 25.

--- One folder.
--- Example: { name = "inbox", total = 2, unread = 1 }
---@class trunkline.mail.Folder
---@field name "inbox"|"sent"|"trash"
---@field total integer
---@field unread integer

--- What `Session:folders` returns.
--- Example: { ok = true, folders = {}, used = 0, quota = 131072, messages = 0, maxMessages = 200 }
---@class trunkline.mail.Folders
---@field ok boolean
---@field folders trunkline.mail.Folder[]
---@field used integer  Bytes.
---@field quota integer  Bytes.
---@field messages integer
---@field maxMessages integer

--- What `Session:submit` returns.
--- Example: { ok = true, id = "9a@farm.mc", uid = 1 }
---@class trunkline.mail.Submitted
---@field ok boolean
---@field id string
---@field uid? integer  Of the copy in `sent`. Missing when no copy was kept.

--- A connection to a mail server.
--- No probe: it needs a server.
---@class trunkline.mail.Session
---@field address string
---@field domain string
---@field timeout number
---@field conn trunkline.net.Conn
local Session = {}

--- One request and its reply, for operations this module has no function for.
--- Fails: invalid, too_large, closed, timeout, reset, denied
---@async
---@param message table  Such as `{op = "folders"}`.
---@return table? reply
---@return string? code
---@return string? why
function Session:request(message) end

--- Logs in with the password, or with the table an earlier login returned.
--- Fails: denied, invalid, rate_limited, closed, timeout
---@async
---@param secret string|trunkline.mail.Login
---@return trunkline.mail.Login? login
---@return string? code
---@return string? message
function Session:login(secret) end

--- The folders, their counts and the space used.
--- Fails: denied, closed, timeout, reset, invalid
---@async
---@return trunkline.mail.Folders? folders
---@return string? code
---@return string? message
function Session:folders() end

--- Newest first.
--- Fails: denied, invalid, closed, timeout, reset
---@async
---@param folder "inbox"|"sent"|"trash"
---@param offset? integer  Counted from the newest. Default 0.
---@param limit? integer  1 to 25. Default 25.
---@return trunkline.mail.Page? page
---@return string? code
---@return string? message
function Session:list(folder, offset, limit) end

--- The whole message; reading it marks it read unless `peek`.
--- Fails: invalid, not_found, closed, timeout
---@async
---@param folder "inbox"|"sent"|"trash"
---@param uid integer
---@param peek? boolean  Default false.
---@return trunkline.mail.Message? message
---@return string? code
---@return string? why
function Session:fetch(folder, uid, peek) end

--- Moves a message to another folder.
--- Fails: denied, invalid, not_found, limit, storage_full, closed, timeout, reset
---@async
---@param folder "inbox"|"sent"|"trash"
---@param uid integer
---@param to "inbox"|"sent"|"trash"
---@return table? reply
---@return string? code
---@return string? message
function Session:move(folder, uid, to) end

--- To the trash; in the trash, for good.
--- Fails: denied, invalid, not_found, limit, storage_full, closed, timeout, reset
---@async
---@param folder "inbox"|"sent"|"trash"
---@param uid integer
---@return table? reply
---@return string? code
---@return string? message
function Session:delete(folder, uid) end

--- Marks a message read or unread.
--- Fails: denied, invalid, not_found, limit, storage_full, closed, timeout, reset
---@async
---@param folder "inbox"|"sent"|"trash"
---@param uid integer
---@param read boolean
---@return table? reply
---@return string? code
---@return string? message
function Session:mark(folder, uid, read) end

--- Sends a message. `to` needs at least one address (your own, for a newsletter).
--- Fails: invalid, too_large, rate_limited, limit, storage_full, not_found, closed, timeout
---@async
---@param draft trunkline.mail.Draft
---@return trunkline.mail.Submitted? sent
---@return string? code
---@return string? message
function Session:submit(draft) end

--- Says goodbye and closes.
---@async
function Session:close() end

return mail
