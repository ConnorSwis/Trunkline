---@meta searching.searchd
--- Not part of the mod: this module is in `examples/search/`. With the folder in `/pkg/search`, set
--- `package.path = "/pkg/search/?.lua;" .. package.path` before `require("searching.searchd")`.
---
--- On: computer, turtle
---
--- A small search engine on `searching.index`: a list of sites, the loop which reads them and the pages which
--- answer searches. It reads only the sites on its list and obeys their robots.txt. A `searchd` program runs it.

--- The search engine's parts.
--- ```lua
--- local searchd = require("searching.searchd")
--- local config = assert(searchd.config())
--- print(searchd.add(config, "https://museum.mc/about"))
--- print(#config.sites, searchd.removeSite(config, "museum.mc"))
--- ```
---@class searching.searchd
---@field CONFIG string  "/etc/searchd.cfg".
---@field SITES string  Folder of the index, "/srv/searchd/sites".
---@field AGENT string  "trunkline-search".
---@field DEFAULTS searching.searchd.Config  Values used for what the settings file leaves out.
---@field MAX_PAGE integer  Bytes read of one page, 65536.
---@field MAX_DEPTH integer  5.
---@field MAX_WORDS integer  900.
---@field MAX_BYTES integer  Bytes of the whole index, 320000.
---@field PER_PAGE integer  Results on one page, 8.
local searchd = {}

--- The same as `searching.index.host`.
---@param name any
---@return string? host
function searchd.host(name) end

--- The settings of `/etc/searchd.cfg`, with defaults.
--- Fails: invalid
---@return searching.searchd.Config? config
---@return string? code
---@return string? message
function searchd.config() end

--- Writes the settings file.
--- Fails: limit
---@param config searching.searchd.Config
---@return true? ok
---@return string? code
---@return string? message
function searchd.saveConfig(config) end

--- Puts a site on a list of `config` (not written until `saveConfig`). Adding to `sites` takes it off `pending`.
--- Fails: invalid, exists, limit
---@param config searching.searchd.Config
---@param host string
---@param list? "sites"|"pending"  Default "sites".
---@return string? host  The name as listed.
---@return string? code
---@return string? message
function searchd.add(config, host, list) end

--- Takes a site off both lists.
---@param config searching.searchd.Config
---@param host string
---@return boolean found
function searchd.removeSite(config, host) end

--- The same as `searching.index.robots`.
---@param text? string  Without it, no rules.
---@return searching.index.Robots robots
function searchd.robots(text) end

--- The same as `searching.index.allowed`.
---@param robots searching.index.Robots
---@param path string
---@return boolean allowed
function searchd.allowed(robots, path) end

--- The same as `searching.index.page`.
---@param url string
---@param body string
---@param kind? string  Default "text/html".
---@return searching.index.Page? page
---@return string[] links
function searchd.page(url, body, kind) end

--- The same as `searching.index.crawlPages`.
--- Fails: refused, timeout, closed, unreachable, not_found, invalid, insecure, untrusted, too_large
---@async
---@param host string
---@param options searching.index.CrawlOptions
---@return searching.index.Page[]? pages
---@return string? code
---@return string? message
function searchd.crawl(host, options) end

--- The index as it is on disk.
---@return searching.searchd.State state
function searchd.index() end

--- Replaces one site's pages within the limits, in memory, and returns how many are kept.
---@param state searching.searchd.State
---@param config searching.searchd.Config
---@param host string
---@param pages searching.index.Page[]
---@return integer kept
function searchd.put(state, config, host, pages) end

--- Writes the sites which changed and deletes those which left.
--- Fails: invalid, limit
---@param state searching.searchd.State
---@return true? ok
---@return string? code
---@return string? message
function searchd.save(state) end

--- Like `searching.index.searchSites` on the state.
---@param state searching.searchd.State
---@param query any
---@return searching.index.Hit[] hits
function searchd.search(state, query) end

--- The handlers for a web server: `/`, `/search`, `/add` and `/robots.txt`. `/add` takes 3 requests a minute
--- from one address.
---@param state searching.searchd.Server
---@return table<string, function> handlers  By path.
function searchd.handlers(state) end

--- The crawl loop: a round over every listed site, then 20 seconds of rest. Never returns.
---@async
---@param state searching.searchd.Server
---@param say fun(line: string)  Told what was read or left out.
function searchd.work(state, say) end

--- The settings file.
--- Example: { port = 80, perSite = 30, maxPages = 200, maxSites = 40, delay = 1, every = 3600, open = false, sites = {}, pending = {} }
---@class searching.searchd.Config
---@field port integer
---@field perSite integer
---@field maxPages integer
---@field maxSites integer
---@field delay number  Seconds between two requests.
---@field every number  Seconds before a site is read again.
---@field open boolean  Anyone may add a site; otherwise additions wait in `pending`.
---@field sites? string[]  Read. Missing in `DEFAULTS`.
---@field pending? string[]  Waiting for the owner. Missing in `DEFAULTS`.
---@field host? string  The engine's own name. Missing until `searchd init`.
---@field title? string  Missing: "Search".

--- The index in memory.
--- Example: { sites = {} }
---@class searching.searchd.State
---@field sites table<string, searching.index.Site>

--- What `handlers` and `work` take.
--- No example: it holds the two objects above.
---@class searching.searchd.Server
---@field index searching.searchd.State
---@field config searching.searchd.Config

return searchd
