---@meta _
---@diagnostic disable: redundant-parameter
-- What CC: Tweaked's Lua (Cobalt, Lua 5.2 with parts of 5.3) has beyond the language server's 5.2.

---@param fmt string
---@param ... any
---@return string binary
function string.pack(fmt, ...) end

---@param fmt string
---@param s string
---@param pos? integer
---@return any ... values  The values, then the position after the last one read.
function string.unpack(fmt, s, pos) end

---@param fmt string
---@return integer size
function string.packsize(fmt) end

---@param a1 table
---@param f integer
---@param e integer
---@param t integer
---@param a2? table
---@return table a2
function table.move(a1, f, e, t, a2) end

-- `colours` is `colors` with the British spellings.
colours = colors
colours.grey = colors.gray
colours.lightGrey = colors.lightGray

utf8 = {}
utf8.charpattern = "[\0-\x7F\xC2-\xF4][\x80-\xBF]*"

---@param code integer
---@param ... integer
---@return string text
function utf8.char(code, ...) end

---@param s string
---@return fun(s: string, i?: integer): integer, integer
---@return string s
---@return integer i
function utf8.codes(s) end

---@param s string
---@param i? integer
---@param j? integer
---@return integer ...
function utf8.codepoint(s, i, j) end

---@param s string
---@param i? integer
---@param j? integer
---@return integer? length
---@return integer? position  The first byte which is not UTF-8.
function utf8.len(s, i, j) end

---@param s string
---@param n integer
---@param i? integer
---@return integer? position
function utf8.offset(s, n, i) end

-- So that the event's name is completed inside the quotes. The language server takes this declaration
-- itself for a call with one argument too many.
---@param event? ccTweaked.os.event
function os.pullEvent(event) end

-- Any value can be written, not only a table.
---@param t any
---@param options? table
---@return string serialised
function textutils.serialise(t, options) end

---@param t any
---@param options? table
---@return string serialized
function textutils.serialize(t, options) end
