---@meta trunkline.db
--- On: computer, turtle
---
--- Small tables on disk. Each table is one file replaced as a whole, so a crash leaves the old rows or the new ones.

--- The db module.
--- ```lua
--- local db = require("trunkline.db")
--- local crops = db.open("/farm"):table("crops", { index = { "kind" } })
--- crops:insert({ kind = "wheat", ripe = true })
--- print(#crops:find({ kind = "wheat" }) .. " wheat field")
--- ```
---@class trunkline.db
---@field MAX_ROWS integer  Default rows of a table, 500.
---@field MAX_BYTES integer  Default bytes of a table, 131072.
---@field MAX_ROW_BYTES integer  Default bytes of a row, 8192.
---@field NONE table  In `update`: take this field away.
local db = {}

--- The tables kept in a folder, which is made if missing.
---@param dir string
---@return trunkline.db.Database database
function db.open(dir) end

--- A folder of tables.
--- Probe: require("trunkline.db").open("/probe-db")
---@class trunkline.db.Database
---@field private dir string
---@field private tables table
local Database = {}

--- A table of the database. The same name gives the same object. A bad name raises an error.
---@param name string  1 to 32 letters, digits, `_` or `-`.
---@param options? trunkline.db.TableOptions  Default: every field's own default.
---@return trunkline.db.Table table
function Database:table(name, options) end

--- Settings of `Database:table`.
---@class trunkline.db.TableOptions
---@field index? string[]  Fields found fast. Default: none.
---@field max? integer  Rows. Default 500.
---@field maxBytes? integer  Bytes of the file. Default 131072.
---@field maxRow? integer  Bytes of one row. Default 8192.

--- One table. A row has text field names; `id` and `created` are added. A damaged file is left as it is and every
--- call fails with `invalid`.
--- Probe: require("trunkline.db").open("/probe-db"):table("t")
---@class trunkline.db.Table
---@field private name string
---@field private path string
---@field private indexed table
---@field private max integer
---@field private maxBytes integer
---@field private maxRow integer
local Table = {}

---@private
function Table:_stamp() end
---@private
function Table:_load() end
---@private
function Table:_index(id, row, add) end
---@private
function Table:_matching(query) end
---@private
function Table:_save(cap) end

--- Adds a row and returns its id.
--- Fails: invalid, limit
---@param row table  Field names are strings.
---@return integer? id
---@return string? code
---@return string? message
function Table:insert(row) end

--- A copy of a row.
--- Fails: invalid, not_found
---@param id integer|string  A text is read as a number.
---@return table? row
---@return string? code
---@return string? message
function Table:get(id) end

--- Copies of the rows which match.
--- Fails: invalid
---@param query? table|function  Field values, or `function(row)`. Without it all rows.
---@param options? trunkline.db.FindOptions  Default: sorted by id.
---@return table[]? rows
---@return string? code
---@return string? message
function Table:find(query, options) end

--- Changes some fields of a row. A row may grow to a quarter over `maxBytes`, or further with `must`.
--- Fails: invalid, not_found, limit
---@param id integer|string  A text is read as a number.
---@param changes table  `db.NONE` as a value removes the field.
---@param must? boolean  Must not be refused for size. Default false.
---@return table? row
---@return string? code
---@return string? message
function Table:update(id, changes, must) end

--- Removes a row.
--- Fails: invalid, not_found, limit
---@param id integer|string  A text is read as a number.
---@return true? ok
---@return string? code
---@return string? message
function Table:delete(id) end

--- Bytes of the file.
---@return integer bytes
function Table:bytes() end

--- How many rows there are, or match.
--- Fails: invalid
---@param query? table|function  Without it, all.
---@return integer? count
---@return string? code
---@return string? message
function Table:count(query) end

--- Options of `find`.
---@class trunkline.db.FindOptions
---@field sort? string  Field. Default `id`.
---@field desc? boolean  Default false.
---@field limit? integer  Default: all.
---@field offset? integer  Rows skipped. Default 0.

return db
