---@meta trunkline.ui
--- On: computer, turtle, pocket
---
--- A small terminal toolkit for 26x20 and 51x19 screens, with or without colour.

--- Text on the screen, questions and arguments.
--- ```lua
--- local ui = require("trunkline.ui")
--- local names, flags = ui.args({ "harvest", "--rows", "4", "-h" }, { rows = true })
--- print(names[1], flags.rows, flags.help)
--- ui.row(10, "Mine shaft 2: lights on", colours.yellow)
--- ```
---@class trunkline.ui
local ui = {}

--- Width and height of the terminal.
---@return integer width
---@return integer height
function ui.size() end

--- `colour` on a colour terminal; black or white on a grey one.
---@param colour integer
---@param background? boolean  True when it is for a background. Default false.
---@return integer colour
function ui.colour(colour, background) end

--- UTF-8 to the terminal's one byte characters. Control characters are removed; others above 255 become "?".
---@param text string
---@return string shown
function ui.toDisplay(text) end

--- Typed bytes (Latin-1) back to UTF-8.
---@param text string
---@return string utf8
function ui.fromDisplay(text) end

--- At most `width` characters; a cut text ends in "..".
---@param text string
---@param width integer
---@return string clipped
function ui.clip(text, width) end

--- Writes a whole row, padded and clipped.
---@param y integer
---@param text string
---@param fg? integer|false  Default white.
---@param bg? integer  Default black.
function ui.row(y, text, fg, bg) end

--- White on black again.
function ui.reset() end

--- Resets the colours, clears the screen and puts the cursor at the top.
function ui.clear() end

--- Prints a line, in a colour if given.
---@param text string
---@param colour? integer  Without it the current colour is kept.
function ui.print(text, colour) end

--- Splits program arguments into words and flags (`--name` or `-n`; `-h` is `help`).
---@param argv string[]
---@param valued? table<string, boolean>  Flags which take the next word as value. Default none.
---@return string[] positional
---@return table<string, any> flags  A text for a valued flag, true for any other.
function ui.args(argv, valued) end

--- Why this computer's line or its router keeps it out: a sentence and the state word, or nil when nothing is
--- known to.
--- ```lua
--- local ui = require("trunkline.ui")
--- print(ui.why())
--- ```
---@return string? sentence
---@return "blocked"|"waiting"|"ended"|"used_up"|"closed"|nil state
function ui.why() end

--- A short next step for an error code.
---@param code? string  Without one, or an unknown one, advice to check the network.
---@return string hint
function ui.hint(code) end

--- Prints "Error: <message> [<code>]" and "Next: <hint>".
---@param message string
---@param code? string  Omitted: no code is shown.
---@param hint? string  Default: `ui.hint(code)`.
function ui.fail(message, code, hint) end

--- Asks for a line and trims it.
---@async
---@param question string
---@param default? string  Returned for an empty answer. Default "".
---@return string answer  UTF-8.
function ui.ask(question, default) end

--- Asks yes or no until one is typed.
---@async
---@param question string
---@param default? boolean  For an empty answer. Default false.
---@return boolean yes
function ui.confirm(question, default) end

--- A numbered choice.
---@async
---@param question string
---@param options string[]  Labels.
---@param default? integer  Default 1.
---@return integer index
function ui.choose(question, options, default) end

--- True when the computer has the `trunkline` global; otherwise prints what to do.
---@return boolean present
function ui.requireNetwork() end

return ui
