---@meta trunkline.image
--- On: computer, turtle
---
--- Reads `nfp` and `bimg` pictures as data. Nothing is loaded as Lua.

--- Parse a picture and draw its rows.
---@class trunkline.image
---@field MAX_BYTES integer  65536.
---@field MAX_WIDTH integer  Cells, 164.
---@field MAX_HEIGHT integer  Cells, 81.
---@field MAX_PIXELS integer  13284.
---@field MAX_DEPTH integer  Table nesting of a bimg, 6.
local image = {}

--- "nfp", "bimg" or nil from a content type or a path.
--- ```lua
--- print(require("trunkline.image").kind(nil, "logo.nfp"))
--- ```
---@param contentType? string  `image/nfp` or `image/bimg`. Omitted: the path decides.
---@param path? string  Omitted: only the content type decides.
---@return string? kind
function image.kind(contentType, path) end

--- A paint program picture.
--- Fails: invalid, too_large
--- ```lua
--- local art = require("trunkline.image").parseNfp("e e\n eee")
--- print(art.width, art.height)
--- ```
---@param source string
---@return trunkline.image.Image? picture
---@return string? code
---@return string? message
function image.parseNfp(source) end

--- The first frame of a bimg file.
--- Fails: invalid, too_large
---@param source string
---@return trunkline.image.Image? picture
---@return string? code
---@return string? message
function image.parseBimg(source) end

--- Parses by kind.
--- Fails: invalid, too_large
---@param kind string  "nfp" or "bimg".
---@param source string
---@return trunkline.image.Image? picture
---@return string? code
---@return string? message
function image.parse(kind, source) end

--- One row as the three arguments of `term.blit`.
--- ```lua
--- local image = require("trunkline.image")
--- local row = image.parseNfp("eee").rows[1]
--- term.blit(image.blitRow(row, 3, "f", term.isColour()))
--- ```
---@param row trunkline.image.Row
---@param width integer  Columns.
---@param page string  Hex colour digit behind see-through cells.
---@param colour boolean  False gives greys.
---@return string text
---@return string fg
---@return string bg
function image.blitRow(row, width, page, colour) end

--- A picture.
--- Example: { width = 2, height = 1, rows = { { text = "ab", fg = "00", bg = "ff" } } }
---@class trunkline.image.Image
---@field width integer
---@field height integer
---@field rows trunkline.image.Row[]

--- One row; a space in `fg` or `bg` is see-through.
--- Example: { text = "ab", fg = "00", bg = "ff" }
---@class trunkline.image.Row
---@field text string
---@field fg string  A colour digit per cell.
---@field bg string  A colour digit per cell.

return image
