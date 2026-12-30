---@meta searching.index
--- Not part of the mod: this module is in `examples/search/`. With the folder in `/pkg/search`, set
--- `package.path = "/pkg/search/?.lua;" .. package.path` before `require("searching.index")`.
---
--- On: computer, turtle
---
--- A small search index with a polite crawler which obeys robots.txt. Pages are kept as one file a site, written
--- only when that site's pages change. It is not a search engine by itself: `searching.searchd` adds the pages.

--- The index functions.
--- ```lua
--- local index = require("searching.index")
--- local mine = assert(index.open("/museum-index"))
--- local page = index.page("https://museum.mc/", "<title>Old tools</title><p>A stone hoe</p>")
--- assert(mine:put(page))
--- print(mine:search("hoe")[1].page.title)
--- ```
---@class searching.index
---@field AGENT string  The name the crawler gives and looks for in robots.txt, "trunkline-search".
---@field DEFAULTS searching.index.Options  perSite 30, maxPages 200, maxSites 40, maxBytes 320000, delay 1.
---@field MAX_PAGE integer  Bytes read of one page, 65536.
---@field MAX_DEPTH integer  Links followed from the front page, 5.
---@field MAX_WORDS integer  Bytes of words kept for a page, 900.
local index = {}

--- A site name from what somebody typed (scheme and path removed, lower case), or nil.
---@param name any
---@return string? host
function index.host(name) end

--- The rules of a robots.txt which concern the crawler. The first 16384 bytes and 40 rules are read.
---@param text? string  Without it, no rules.
---@return searching.index.Robots robots
function index.robots(text) end

--- Whether the rules let a path be read: the longest matching rule decides, allow wins a tie.
---@param robots searching.index.Robots
---@param path string  Starts with "/".
---@return boolean allowed
function index.allowed(robots, path) end

--- What the index keeps of one page, and its links. A page which says noindex gives nil and the links.
---@param url string
---@param body string
---@param kind? string  Default "text/html".
---@return searching.index.Page? page
---@return string[] links
function index.page(url, body, kind) end

--- Reads one site, over https or else http, and returns its pages.
--- Fails: refused, timeout, closed, unreachable, not_found, invalid, insecure, untrusted, too_large
---@async
---@param host string  A site name.
---@param options searching.index.CrawlOptions
---@return searching.index.Page[]? pages
---@return string? code
---@return string? message
function index.crawlPages(host, options) end

--- The first of `pages` which fit beside the other sites.
---@param sites table<string, searching.index.Site>
---@param host string  Its old pages are not counted.
---@param pages searching.index.Page[]
---@param maxPages integer
---@param maxBytes integer
---@return searching.index.Page[] kept
function index.fit(sites, host, pages, maxPages, maxBytes) end

--- The sites kept in a folder. A file which cannot be read is left out.
---@param dir string
---@return table<string, searching.index.Site> sites
function index.load(dir) end

--- Writes one site's file, unless it already says the same.
--- Fails: invalid, limit
---@param dir string
---@param host string
---@param pages searching.index.Page[]
---@return true? ok
---@return string? code
---@return string? message
function index.writeSite(dir, host, pages) end

--- Deletes one site's file.
--- Fails: invalid
---@param dir string
---@param host string
---@return true? ok
---@return string? code
---@return string? message
function index.removeSite(dir, host) end

--- Pages holding all the words (the first 5 of at least 2 characters), best first.
---@param sites table<string, searching.index.Site>
---@param query any
---@return searching.index.Hit[] hits
function index.searchSites(sites, query) end

--- An index of one's own, kept in a folder.
--- Fails: invalid, storage_full
---@param dir string
---@param options? searching.index.Options  Default: `DEFAULTS`.
---@return searching.index.Index? index
---@return string? code
---@return string? message
function index.open(dir, options) end

--- An open index.
--- Probe: require("searching.index").open("/probe-index")
---@class searching.index.Index
---@field dir string
---@field options searching.index.Options
---@field held table<string, searching.index.Site>  By site name.
local Index = {}

--- The sites held, by name.
---@return searching.index.SiteCount[] sites
function Index:sites() end

--- Replaces the pages of one site and returns how many fit.
--- Fails: invalid, limit
---@param host string
---@param pages searching.index.Page[]
---@return integer? kept
---@return string? code
---@return string? message
function Index:putSite(host, pages) end

--- Takes a site out.
--- Fails: not_found
---@param host string
---@return true? ok
---@return string? code
---@return string? message
function Index:remove(host) end

--- Reads a site and keeps what was found. Returns how many pages are kept.
--- Fails: invalid, limit, refused, timeout, closed, unreachable, not_found, insecure, untrusted, too_large
---@async
---@param url string  A site name or its address.
---@param options? searching.index.CrawlOptions  Default: the index's own.
---@return integer? kept
---@return string? code
---@return string? message
function Index:crawl(url, options) end

--- Adds or replaces one page: a finished one, or `{ url, body, kind }` to have it read.
--- Fails: invalid, denied, limit, full
---@param page searching.index.Page|searching.index.RawOptions
---@return true? ok
---@return string? code
---@return string? message
function Index:put(page) end

--- Matches, best first.
---@param query string
---@param options? searching.index.SearchOptions  Default: all matches.
---@return searching.index.Hit[] hits
function Index:search(query, options) end

--- Settings of an index.
---@class searching.index.Options
---@field perSite? integer  Pages of one site. Default 30.
---@field maxPages? integer  Pages in all. Default 200.
---@field maxSites? integer  Default 40.
---@field maxBytes? integer  Default 320000.
---@field delay? number  Seconds between two requests to a site; a larger Crawl-delay counts, up to 30. Default 1.
---@field fetch? function  `fetch(url)` returns a response, or nil, code, message. Default: an HTTP GET.
---@field sleep? function  `sleep(seconds)`. Default `sleep`.

--- For crawling.
---@class searching.index.CrawlOptions : searching.index.Options

--- For `search`.
---@class searching.index.SearchOptions
---@field limit? integer  Most matches. Default: all.

--- A page to be read by `put`.
---@class searching.index.RawOptions
---@field url string  A full address, at most 200 characters.
---@field body string
---@field kind? string  Default "text/html".

--- One kept page.
--- Example: { url = "https://farm.mc/", title = "Farm", snippet = "Wheat and pumpkins a", words = " farm mc wheat and pumpkins " }
---@class searching.index.Page
---@field url string
---@field title string  At most 60 characters.
---@field snippet string  At most 120.
---@field words string  Its words, each once, with spaces around.

--- The rules which concern the crawler.
--- Example: { used = true, delay = 2, rules = { { allow = false, path = "/private" } } }
---@class searching.index.Robots
---@field rules searching.index.Rule[]
---@field delay? number  Crawl-delay in seconds. Missing when the file gives none.
---@field used? boolean  A rule line was read. Missing when the file has none.

--- One rule.
--- Example: { allow = false, path = "/private" }
---@class searching.index.Rule
---@field allow boolean
---@field path string  May hold `*` and end in `$`.

--- What is held of one site.
--- No example: it is a page list and a time, both shown elsewhere.
---@class searching.index.Site
---@field pages searching.index.Page[]
---@field at? number  When it was written, milliseconds since 1970. Missing for a file without that time.

--- One line of `sites`.
--- Example: { host = "farm.mc", pages = 1, at = 1798346419133 }
---@class searching.index.SiteCount
---@field host string
---@field pages integer  How many.
---@field at number

--- One match.
--- Example: { score = 3, page = { url = "https://farm.mc/", title = "Farm", snippet = "Wheat and pumpkins a", words = " farm mc wheat and pumpkins " } }
---@class searching.index.Hit
---@field page searching.index.Page
---@field score integer  Higher is better; a word in the title counts 10 more.

return index
