---@meta trunkline.store
--- On: computer, turtle
---
--- Files which survive a crash, and versioned folders with a quota.

--- Whole files, textutils tables and record folders.
--- ```lua
--- local store = require("trunkline.store")
--- store.writeTable("/pond/state", { fish = 3 })
--- store.update("/pond/state", function(s)
---   s.fish = s.fish + 1
---   return s
--- end)
--- print(store.readTable("/pond/state").fish)
--- ```
---@class trunkline.store
local store = {}

--- Replaces a file so that a crash leaves either the old or the new contents. The folder is made if missing.
--- Fails: limit
--- ```lua
--- local store = require("trunkline.store")
--- print(store.writeAtomic("/sign/text", "Open 9 to 5"))
--- ```
---@param path string
---@param data string
---@return true? ok
---@return string? code
---@return string? message
function store.writeAtomic(path, data) end

--- A file's contents, recovering from an interrupted replace.
--- Fails: not_found, denied
--- ```lua
--- print(select(2, require("trunkline.store").read("/nothing")))
--- ```
---@param path string
---@return string? data
---@return string? code
---@return string? message
function store.read(path) end

--- A table from a textutils file, or the default when there is no file.
--- Fails: invalid
---@param path string
---@param default? any  Default nil.
---@return any? value
---@return string? code
---@return string? message
function store.readTable(path, default) end

--- Writes a table as `textutils.serialise` does.
--- Fails: limit
---@param path string
---@param value table
---@return true? ok
---@return string? code
---@return string? message
function store.writeTable(path, value) end

--- Changes a table file in one step: `change` gets the table in the file (the default without a file) and returns
--- the table to write. It may not wait, so nothing else can write in between. Returns what was written; when
--- `change` returns nil the code is "unchanged".
--- Fails: invalid, unchanged, limit, denied
--- ```lua
--- local store = require("trunkline.store")
--- local t = store.update("/count", function(c)
---   c.visits = (c.visits or 0) + 1
---   return c
--- end, {})
--- print(t.visits)
--- ```
---@param path string
---@param change fun(value: any): table?
---@param default? any  Used when there is no file. Default nil.
---@return table? value
---@return string? code
---@return string? message
function store.update(path, change, default) end

--- A folder of named records.
--- ```lua
--- local store = require("trunkline.store")
--- local shelf = store.open("/shelf", { version = 1, quota = 4096 })
--- shelf:save("ada", { books = 2 })
--- print(shelf:load("ada").books, shelf:usage() > 0)
--- ```
---@param dir string  Made if missing.
---@param options? trunkline.store.Options  Default: every field's own default.
---@return trunkline.store.Folder folder
function store.open(dir, options) end

--- For `store.open`.
---@class trunkline.store.Options
---@field quota? integer  Bytes. Default 65536.
---@field version? integer  Of the data written. Default 1.
---@field migrate? table<integer, function>  `migrate[from](data)` returns the next version's data. Default none.

--- Named records, each in a file with its version.
--- Probe: require("trunkline.store").open("/probe-folder")
---@class trunkline.store.Folder
---@field dir string
---@field quota integer
---@field version integer
---@field migrate table<integer, function>
local Folder = {}

--- The file of a record. A name is at most 128 characters of letters, digits, `_ - .`, not starting with a dot.
--- Fails: invalid
---@param name string
---@return string? path
---@return string? code
---@return string? message
function Folder:path(name) end

--- The record's value, migrated to the current version; the default when there is none.
--- Fails: invalid
---@param name string
---@param default? any  Default nil.
---@return any? value
---@return string? code
---@return string? message
function Folder:load(name, default) end

--- Saves a record.
--- Fails: invalid, limit
---@param name string
---@param value any
---@return true? ok
---@return string? code
---@return string? message
function Folder:save(name, value) end

--- Deletes a record.
--- Fails: invalid
---@param name string
---@return true? ok
---@return string? code
---@return string? message
function Folder:delete(name) end

--- Bytes of the files in the folder.
---@return integer bytes
function Folder:usage() end

--- The names of the records.
---@return string[] names
function Folder:list() end

---@private
function Folder:_read(name) end

return store
