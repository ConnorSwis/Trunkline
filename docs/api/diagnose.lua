---@meta trunkline.diagnose
--- On: computer, turtle
---
--- Checks the network step by step and says in plain words what is wrong. Changes nothing.

--- Run the checks, or explain a code.
---@class trunkline.diagnose
local diagnose = {}

--- What a code means and what to do.
--- ```lua
--- print(require("trunkline.diagnose").explain("refused"))
--- ```
---@param code string|nil
---@return string meaning
---@return string advice
function diagnose.explain(code) end

--- The checks, stopping at the first which makes the rest useless.
--- ```lua
--- for _, step in ipairs(require("trunkline.diagnose").run("peer.mc", 7)) do
---   print(step.ok and "ok " or "NO ", step.title, step.detail)
--- end
--- ```
---@async
---@param target? string  Host name, address or `https://` URL. Without it only this computer's network is checked.
---@param port? integer  Also tries a connection. Without it, none, or the URL's.
---@return trunkline.diagnose.Step[] steps
function diagnose.run(target, port) end

--- One check.
--- Example: { ok = true, title = "Gateway", detail = "10.0.1.1 answers in 100ms" }
---@class trunkline.diagnose.Step
---@field ok boolean
---@field title string
---@field detail? string  Missing when there is nothing to add.
---@field fix? string  What to do. Missing on a passed step.

return diagnose
